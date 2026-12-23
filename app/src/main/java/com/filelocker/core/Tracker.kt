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
    private val pending = HashSet<String>() // created empty, content not yet written (realtime)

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
                dao.updateFolder(folder.copy(lastError = "ERR_SHIZUKU"))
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
                    note = "NOTE_BACKUP_OFF"
                } else if (e.size > maxBytes) {
                    note = "NOTE_TOO_BIG|${Prefs.maxBackupMb(ctx)}"
                } else {
                    try {
                        val r = backup(access, folder.id, join(folder.path, e.rel))
                        hash = r.hash; backupName = r.name; size = r.size
                    } catch (ex: Exception) {
                        note = "NOTE_BACKUP_FAILED|${ex.message}"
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

    private fun backup(access: FileAccess, folderId: Long, absPath: String): BackupResult {
        val dir = backupDir(folderId)
        val name = UUID.randomUUID().toString()
        val tmp = File(dir, "$name.tmp")
        val md = MessageDigest.getInstance("SHA-256")
        var n = 0L
        try {
            access.openRead(absPath).use { ins ->
                tmp.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val r = ins.read(buf)
                        if (r < 0) break
                        md.update(buf, 0, r); out.write(buf, 0, r); n += r
                    }
                }
            }
            if (!tmp.renameTo(File(dir, name))) throw java.io.IOException("ERR_SAVE_BACKUP")
        } finally {
            if (tmp.exists()) tmp.delete()
        }
        return BackupResult(name, md.digest().joinToString("") { "%02x".format(it) }, n)
    }

    /**
     * Applies one realtime (inotify) event. Content was already copied to a stash by the watcher,
     * so even a file that is deleted right after being written is usually preserved.
     * @return number of change events recorded.
     */
    suspend fun applyRealtime(ev: RtEvent): Int = lock.withLock {
        withContext(Dispatchers.IO) {
            val folder = dao.folder(ev.folderId)
            val access = folder?.let { accessFor(it) }
            try {
                if (folder == null || access == null || !folder.baselineDone) return@withContext 0
                val now = System.currentTimeMillis()
                val key = "${folder.id}:${ev.rel}"
                val st = dao.state(folder.id, ev.rel)
                val events = ArrayList<ChangeEvent>()
                val upserts = ArrayList<FileState>()
                val del = ArrayList<Long>()

                if (ev.kind == WatchKinds.DELETE || ev.kind == WatchKinds.MOVED_FROM) {
                    val wasPending = pending.remove(key)
                    if (st != null) {
                        events += deletedEvent(folder.id, st, now); del += st.id
                    } else if (wasPending) {
                        events += ChangeEvent(folderId = folder.id, rel = ev.rel, type = EventType.CREATED, time = now,
                            isDir = false, size = 0, note = "NOTE_CREATED_DELETED")
                        events += ChangeEvent(folderId = folder.id, rel = ev.rel, type = EventType.DELETED, time = now,
                            isDir = false, size = 0, note = "NOTE_CREATED_DELETED")
                    } else {
                        events += ChangeEvent(folderId = folder.id, rel = ev.rel, type = EventType.DELETED, time = now,
                            isDir = ev.isDir, size = 0, note = "NOTE_UNRECORDED")
                    }
                } else if (ev.isDir) {
                    if (st == null) {
                        upserts += FileState(folderId = folder.id, rel = ev.rel, isDir = true, size = 0, mtime = ev.mtime)
                        events += ChangeEvent(folderId = folder.id, rel = ev.rel, type = EventType.CREATED, time = now,
                            isDir = true, size = 0)
                    }
                } else if (st == null && ev.kind != WatchKinds.CLOSE_WRITE && ev.size == 0L) {
                    pending += key // empty file just created; wait for the write to finish
                } else {
                    pending.remove(key)
                    val maxBytes = Prefs.maxBackupMb(ctx).toLong() * 1024 * 1024
                    var hash: String? = null
                    var name: String? = null
                    var size = ev.size
                    var note: String? = null
                    if (!folder.backup) note = "NOTE_BACKUP_OFF"
                    else if (ev.size > maxBytes) note = "NOTE_TOO_BIG|${Prefs.maxBackupMb(ctx)}"
                    else try {
                        val r = backup(access, folder.id, ev.stash ?: join(folder.path, ev.rel))
                        hash = r.hash; name = r.name; size = r.size
                    } catch (ex: Exception) {
                        note = "NOTE_BACKUP_FAILED|${ex.message}"
                    }
                    if (st != null && !st.isDir && hash != null && hash == st.hash) {
                        name?.let { File(backupDir(folder.id), it).delete() }
                        upserts += st.copy(size = size, mtime = ev.mtime)
                    } else {
                        upserts += FileState(id = st?.takeIf { !it.isDir }?.id ?: 0, folderId = folder.id, rel = ev.rel,
                            isDir = false, size = size, mtime = ev.mtime, hash = hash, backupFile = name)
                        events += ChangeEvent(folderId = folder.id, rel = ev.rel,
                            type = if (st == null || st.isDir) EventType.CREATED else EventType.MODIFIED,
                            time = now, isDir = false, size = size, hash = hash, backupFile = name, note = note)
                    }
                }
                dao.commitRt(upserts, del, events)
                events.size
            } finally {
                ev.stash?.let { s -> access?.deleteTemp(s) }
            }
        }
    }

    /** Writes a backed-up version back to the original location. */
    suspend fun restore(event: ChangeEvent): String = withContext(Dispatchers.IO) {
        val folder = dao.folder(event.folderId) ?: return@withContext "ERR_NO_FOLDER"
        val name = event.backupFile ?: return@withContext "ERR_NO_BACKUP"
        val src = File(backupDir(folder.id), name)
        if (!src.exists()) return@withContext "ERR_BACKUP_LOST"
        val access = accessFor(folder) ?: return@withContext "ERR_SHIZUKU"
        try {
            src.inputStream().use { i -> access.openWrite(join(folder.path, event.rel)).use { o -> i.copyTo(o) } }
            "RES_RESTORED|${event.rel}"
        } catch (e: Exception) {
            "RES_RESTORE_FAILED|${e.message}"
        }
    }

    /** Deletes backup files of one folder (or all folders if null); change records are kept. @return bytes freed */
    suspend fun clearBackups(folderId: Long?): Long = lock.withLock {
        withContext(Dispatchers.IO) {
            var freed = 0L
            val dirs = if (folderId == null) Prefs.backupRoot(ctx).listFiles()?.toList().orEmpty()
            else listOf(File(Prefs.backupRoot(ctx), folderId.toString()))
            dirs.forEach { d -> d.walkBottomUp().filter { it.isFile }.forEach { freed += it.length(); it.delete() } }
            dao.clearBackupRefs(folderId)
            freed
        }
    }

    /** Deletes one record; its backup file goes too unless another record still points at it. */
    suspend fun deleteEvent(e: ChangeEvent) = lock.withLock {
        withContext(Dispatchers.IO) {
            dao.deleteEvent(e.id)
            val name = e.backupFile ?: return@withContext
            if (dao.eventRefs(e.folderId, name) == 0) {
                File(backupDir(e.folderId), name).delete()
                dao.clearStateBackup(e.folderId, name)
            }
        }
    }

    fun backupFileOf(e: ChangeEvent): File? = e.backupFile?.let { File(backupDir(e.folderId), it) }

    suspend fun deleteFolder(id: Long) = withContext(Dispatchers.IO) {
        dao.deleteFolder(id)
        File(Prefs.backupRoot(ctx), id.toString()).deleteRecursively()
    }
}
