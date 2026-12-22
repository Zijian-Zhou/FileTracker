package com.filelocker.core

import android.content.Context
import com.filelocker.data.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import java.util.UUID

/** Scans folders, diffs against the stored snapshot, backs up changed files and records events. */
class Tracker(context: Context) {
    private val ctx = context.applicationContext
    private val dao = Db.get(ctx).dao()

    companion object {
        private val lock = Mutex() // one scan at a time across service / worker / UI
        fun join(root: String, rel: String) = if (root.endsWith("/")) root + rel else "$root/$rel"
    }

    suspend fun accessFor(folder: Folder): FileAccess? =
        if (folder.privileged) ShizukuBridge.service()?.let { ShizukuAccess(it) } else LocalAccess

    suspend fun scanAll(): Int = dao.enabledFolders().sumOf { scanFolder(it.id) }

    /** @return number of change events recorded. */
    suspend fun scanFolder(folderId: Long): Int = lock.withLock {
        withContext(Dispatchers.IO) {
            val folder = dao.folder(folderId) ?: return@withContext 0
            val now = System.currentTimeMillis()
            val access = accessFor(folder)
            if (access == null) {
                dao.updateFolder(folder.copy(lastError = "Shizuku 未运行或未授权"))
                return@withContext 0
            }
            val entries = try {
                access.scan(folder.path)
            } catch (e: Exception) {
                dao.updateFolder(folder.copy(lastError = e.message ?: e.toString()))
                return@withContext 0
            }

            val old = dao.states(folder.id).associateBy { it.rel }
            val seen = HashSet<String>(entries.size * 2)
            val upserts = ArrayList<FileState>()
            val events = ArrayList<ChangeEvent>()
            val deleteIds = ArrayList<Long>()
            val baseline = !folder.baselineDone
            val maxBytes = Prefs.maxBackupMb(ctx).toLong() * 1024 * 1024

            for (e in entries) {
                seen += e.rel
                var o = old[e.rel]
                if (o != null && o.isDir != e.isDir) { // file <-> dir replacement
                    events += deletedEvent(folder.id, o, now)
                    o = null
                }
                if (e.isDir) {
                    if (o == null) {
                        upserts += FileState(folderId = folder.id, rel = e.rel, isDir = true, size = 0, mtime = e.mtime)
                        if (!baseline) events += ChangeEvent(folderId = folder.id, rel = e.rel, type = EventType.CREATED,
                            time = now, isDir = true, size = 0)
                    }
                    continue
                }
                if (o != null && o.size == e.size && o.mtime == e.mtime) continue

                val type = when {
                    o == null && baseline -> EventType.BASELINE
                    o == null -> EventType.CREATED
                    else -> EventType.MODIFIED
                }
                var hash: String? = null
                var backupName: String? = null
                var note: String? = null
                var size = e.size
                if (!folder.backup) {
                    note = "未备份(已关闭备份)"
                } else if (e.size > maxBytes) {
                    note = "未备份(超过 ${Prefs.maxBackupMb(ctx)}MB)"
                } else {
                    try {
                        val r = backup(access, folder, e.rel)
                        hash = r.hash; backupName = r.name; size = r.size
                    } catch (ex: Exception) {
                        note = "备份失败: ${ex.message}"
                    }
                }
                if (type == EventType.MODIFIED && hash != null && hash == o?.hash) {
                    // only the timestamp changed; drop the duplicate copy
                    backupName?.let { File(backupDir(folder.id), it).delete() }
                    upserts += o.copy(size = e.size, mtime = e.mtime)
                    continue
                }
                upserts += FileState(id = o?.id ?: 0, folderId = folder.id, rel = e.rel, isDir = false,
                    size = size, mtime = e.mtime, hash = hash, backupFile = backupName)
                events += ChangeEvent(folderId = folder.id, rel = e.rel, type = type, time = now, isDir = false,
                    size = size, hash = hash, backupFile = backupName, note = note)
            }

            for ((rel, o) in old) {
                if (rel in seen) continue
                events += deletedEvent(folder.id, o, now)
                deleteIds += o.id
            }

            dao.commitScan(folder.copy(baselineDone = true, lastScan = now, lastError = null),
                upserts, deleteIds, events)
            events.size
        }
    }

    private fun deletedEvent(folderId: Long, o: FileState, now: Long) = ChangeEvent(
        folderId = folderId, rel = o.rel, type = EventType.DELETED, time = now, isDir = o.isDir,
        size = o.size, hash = o.hash, backupFile = o.backupFile
    )

    fun backupDir(folderId: Long) = File(Prefs.backupRoot(ctx), folderId.toString()).apply { mkdirs() }

    private class BackupResult(val name: String, val hash: String, val size: Long)

    private fun backup(access: FileAccess, folder: Folder, rel: String): BackupResult {
        val dir = backupDir(folder.id)
        val name = UUID.randomUUID().toString()
        val tmp = File(dir, "$name.tmp")
        val md = MessageDigest.getInstance("SHA-256")
        var n = 0L
        try {
            access.openRead(join(folder.path, rel)).use { ins ->
                tmp.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val r = ins.read(buf)
                        if (r < 0) break
                        md.update(buf, 0, r); out.write(buf, 0, r); n += r
                    }
                }
            }
            if (!tmp.renameTo(File(dir, name))) throw java.io.IOException("无法保存备份")
        } finally {
            if (tmp.exists()) tmp.delete()
        }
        return BackupResult(name, md.digest().joinToString("") { "%02x".format(it) }, n)
    }

    /** Writes a backed-up version back to the original location. */
    suspend fun restore(event: ChangeEvent): String = withContext(Dispatchers.IO) {
        val folder = dao.folder(event.folderId) ?: return@withContext "文件夹不存在"
        val name = event.backupFile ?: return@withContext "该记录没有备份"
        val src = File(backupDir(folder.id), name)
        if (!src.exists()) return@withContext "备份文件已丢失"
        val access = accessFor(folder) ?: return@withContext "Shizuku 未运行或未授权"
        try {
            src.inputStream().use { i -> access.openWrite(join(folder.path, event.rel)).use { o -> i.copyTo(o) } }
            "已恢复: ${event.rel}"
        } catch (e: Exception) {
            "恢复失败: ${e.message}"
        }
    }

    suspend fun deleteFolder(id: Long) = withContext(Dispatchers.IO) {
        dao.deleteFolder(id)
        File(Prefs.backupRoot(ctx), id.toString()).deleteRecursively()
    }
}
