package com.filelocker.privileged

import android.os.ParcelFileDescriptor
import android.system.Os
import com.filelocker.IFileService
import com.filelocker.IWatchCallback
import com.filelocker.core.RecursiveWatcher
import com.filelocker.core.TreeWalker
import com.filelocker.core.WatchKinds
import com.filelocker.core.WatchSink
import java.util.concurrent.ConcurrentHashMap
import java.io.BufferedOutputStream
import java.io.DataOutputStream
import java.io.File
import kotlin.concurrent.thread
import kotlin.system.exitProcess

/**
 * Instantiated by Shizuku in a separate process running as shell (adb) or root.
 * Must not touch Android app Context / resources.
 */
class FileService : IFileService.Stub() {
    private val watchers = ConcurrentHashMap<Long, RecursiveWatcher>()

    override fun destroy() {
        exitProcess(0)
    }

    override fun uid(): Int = Os.getuid()

    override fun scan(root: String): ParcelFileDescriptor {
        val pipe = ParcelFileDescriptor.createPipe()
        val readSide = pipe[0]
        val writeSide = pipe[1]
        thread(name = "scan", isDaemon = true) {
            try {
                DataOutputStream(
                    BufferedOutputStream(ParcelFileDescriptor.AutoCloseOutputStream(writeSide), 64 * 1024)
                ).use { TreeWalker.writeScan(File(root), it) }
            } catch (_: Throwable) {
                // reader went away; nothing to do (must never crash this process)
            }
        }
        return readSide
    }

    override fun openRead(path: String): ParcelFileDescriptor =
        ParcelFileDescriptor.open(File(path), ParcelFileDescriptor.MODE_READ_ONLY)

    override fun openWrite(path: String): ParcelFileDescriptor {
        File(path).parentFile?.mkdirs()
        return ParcelFileDescriptor.open(
            File(path),
            ParcelFileDescriptor.MODE_WRITE_ONLY or ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE
        )
    }

    override fun startWatch(watchId: Long, root: String, maxBytes: Long, cb: IWatchCallback) {
        stopWatch(watchId)
        val sink = object : WatchSink {
            override fun onEvent(kind: Int, rel: String, isDir: Boolean, size: Long, mtime: Long, stash: String?) {
                try { cb.onEvent(watchId, kind, rel, isDir, size, mtime, stash) } catch (_: Throwable) { stopWatch(watchId) }
            }
            override fun onOverflow() {
                try { cb.onOverflow(watchId) } catch (_: Throwable) { stopWatch(watchId) }
            }
        }
        val w = RecursiveWatcher(File(root), File(WatchKinds.PRIV_STASH), maxBytes, sink)
        watchers[watchId] = w
        w.start()
    }

    override fun stopWatch(watchId: Long) {
        watchers.remove(watchId)?.stop()
    }

    override fun deleteStash(path: String) {
        if (path.startsWith(WatchKinds.PRIV_STASH + "/") && !path.contains("..")) File(path).delete()
    }
}
