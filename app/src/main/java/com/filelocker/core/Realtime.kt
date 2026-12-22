package com.filelocker.core

import android.content.Context
import com.filelocker.IFileService
import com.filelocker.IWatchCallback
import com.filelocker.data.Folder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

class RtEvent(
    val folderId: Long, val kind: Int, val rel: String, val isDir: Boolean,
    val size: Long, val mtime: Long, val stash: String?,
)

/** Keeps one inotify watch per enabled folder alive (in the Shizuku process or in-app). */
class Realtime(context: Context) {
    private val ctx = context.applicationContext
    val events = Channel<RtEvent>(Channel.UNLIMITED)
    val overflow = Channel<Long>(Channel.UNLIMITED)

    private class Active(val path: String, val privileged: Boolean, val svc: IFileService?, val local: RecursiveWatcher?)

    private val active = HashMap<Long, Active>()
    private val mutex = Mutex()

    private val cb = object : IWatchCallback.Stub() {
        override fun onEvent(watchId: Long, kind: Int, rel: String, isDir: Boolean, size: Long, mtime: Long, stash: String?) {
            events.trySend(RtEvent(watchId, kind, rel, isDir, size, mtime, stash))
        }

        override fun onOverflow(watchId: Long) {
            overflow.trySend(watchId)
        }
    }

    /** Call regularly: (re)starts watches for new folders or after the Shizuku service was restarted. */
    suspend fun ensure(folders: List<Folder>) = mutex.withLock {
        withContext(Dispatchers.IO) {
            val wanted = folders.filter { it.enabled }.associateBy { it.id }
            for (id in active.keys.toList()) if (id !in wanted) stop(id)
            val svc = if (wanted.values.any { it.privileged }) ShizukuBridge.service() else null
            for (f in wanted.values) {
                val a = active[f.id]
                if (a != null && a.path == f.path && a.privileged == f.privileged && (!f.privileged || a.svc === svc)) continue
                stop(f.id)
                start(f, svc)
            }
        }
    }

    suspend fun stopAll() = mutex.withLock { active.keys.toList().forEach { stop(it) } }

    private fun start(f: Folder, svc: IFileService?) {
        val max = Prefs.maxBackupMb(ctx).toLong() * 1024 * 1024
        try {
            if (f.privileged) {
                svc ?: return
                svc.startWatch(f.id, f.path, max, cb)
                active[f.id] = Active(f.path, true, svc, null)
            } else {
                val w = RecursiveWatcher(File(f.path), File(ctx.cacheDir, "stash"), max, object : WatchSink {
                    override fun onEvent(kind: Int, rel: String, isDir: Boolean, size: Long, mtime: Long, stash: String?) {
                        events.trySend(RtEvent(f.id, kind, rel, isDir, size, mtime, stash))
                    }

                    override fun onOverflow() { overflow.trySend(f.id) }
                })
                w.start()
                active[f.id] = Active(f.path, false, null, w)
            }
        } catch (_: Exception) {
            // retried on the next ensure()
        }
    }

    private fun stop(id: Long) {
        val a = active.remove(id) ?: return
        try {
            if (a.privileged) a.svc?.stopWatch(id) else a.local?.stop()
        } catch (_: Exception) { }
    }
}
