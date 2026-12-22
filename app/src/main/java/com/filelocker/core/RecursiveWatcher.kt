package com.filelocker.core

import android.os.FileObserver
import java.io.File
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

object WatchKinds {
    const val CREATE = 1
    const val CLOSE_WRITE = 2
    const val DELETE = 3
    const val MOVED_FROM = 4
    const val MOVED_TO = 5

    /** Shell-writable scratch dir used by the privileged service. */
    const val PRIV_STASH = "/data/local/tmp/filelocker_stash"
}

interface WatchSink {
    fun onEvent(kind: Int, rel: String, isDir: Boolean, size: Long, mtime: Long, stash: String?)
    fun onOverflow()
}

/**
 * Recursive inotify watcher. For every created / written file it immediately copies the content to
 * [stashDir] on the event thread (events stay ordered), so a file that is deleted right after being
 * written can still be recovered as long as the copy wins the race.
 * Used inside the Shizuku process and, for non-privileged folders, inside the app.
 */
@Suppress("DEPRECATION")
class RecursiveWatcher(
    private val root: File,
    private val stashDir: File,
    private val maxBytes: Long,
    private val sink: WatchSink,
) {
    private val observers = ConcurrentHashMap<String, FileObserver>() // dir rel ("" = root) -> observer
    @Volatile private var stopped = false

    companion object {
        private const val MASK = FileObserver.CREATE or FileObserver.CLOSE_WRITE or FileObserver.DELETE or
            FileObserver.MOVED_FROM or FileObserver.MOVED_TO
        private const val IS_DIR = 0x40000000
        private const val Q_OVERFLOW = 0x4000
        private const val SYNC_LIMIT = 16L * 1024 * 1024 // bigger files are left to the normal backup path
    }

    fun start() {
        stashDir.mkdirs()
        // drop leftovers of earlier runs
        val cutoff = System.currentTimeMillis() - 10 * 60_000
        stashDir.listFiles()?.forEach { if (it.lastModified() < cutoff) it.delete() }
        watchTree("")
    }

    fun stop() {
        stopped = true
        observers.values.forEach { it.stopWatching() }
        observers.clear()
    }

    private fun fileOf(rel: String) = if (rel.isEmpty()) root else File(root, rel)

    private fun watchDir(rel: String) {
        if (stopped || observers.containsKey(rel)) return
        val obs = object : FileObserver(fileOf(rel).path, MASK) {
            override fun onEvent(event: Int, path: String?) = handle(rel, event, path)
        }
        observers[rel] = obs
        obs.startWatching()
    }

    private fun watchTree(rel: String) {
        watchDir(rel)
        fileOf(rel).listFiles()?.forEach { c ->
            if (c.isDirectory && !Files.isSymbolicLink(c.toPath())) watchTree(if (rel.isEmpty()) c.name else "$rel/${c.name}")
        }
    }

    private fun handle(dirRel: String, event: Int, name: String?) {
        if (stopped) return
        try {
            if (event and Q_OVERFLOW != 0) { sink.onOverflow(); return }
            if (name == null) return
            val rel = if (dirRel.isEmpty()) name else "$dirRel/$name"
            val isDir = event and IS_DIR != 0
            when (event and FileObserver.ALL_EVENTS) {
                FileObserver.CREATE, FileObserver.MOVED_TO -> {
                    val kind = if (event and FileObserver.MOVED_TO != 0) WatchKinds.MOVED_TO else WatchKinds.CREATE
                    if (isDir) {
                        sink.onEvent(kind, rel, true, 0, 0, null)
                        watchTree(rel)
                        announceExisting(rel)
                    } else emitFile(kind, rel)
                }
                FileObserver.CLOSE_WRITE -> if (!isDir) emitFile(WatchKinds.CLOSE_WRITE, rel)
                FileObserver.DELETE, FileObserver.MOVED_FROM -> {
                    if (isDir) {
                        observers.keys.filter { it == rel || it.startsWith("$rel/") }
                            .forEach { observers.remove(it)?.stopWatching() }
                    }
                    val kind = if (event and FileObserver.MOVED_FROM != 0) WatchKinds.MOVED_FROM else WatchKinds.DELETE
                    sink.onEvent(kind, rel, isDir, 0, 0, null)
                }
            }
        } catch (_: Throwable) {
            // never let an exception kill the observer thread
        }
    }

    /** Files that appeared in a new directory before its watch was installed (e.g. `mv`, `cp -r`). */
    private fun announceExisting(rel: String) {
        fileOf(rel).listFiles()?.forEach { c ->
            val crel = "$rel/${c.name}"
            if (Files.isSymbolicLink(c.toPath())) return@forEach
            if (c.isDirectory) {
                sink.onEvent(WatchKinds.CREATE, crel, true, 0, 0, null)
                announceExisting(crel)
            } else emitFile(WatchKinds.CREATE, crel)
        }
    }

    private fun emitFile(kind: Int, rel: String) {
        val f = fileOf(rel)
        var size = f.length()
        val mtime = f.lastModified()
        var stash: String? = null
        if (size <= minOf(maxBytes, SYNC_LIMIT)) {
            val s = File(stashDir, UUID.randomUUID().toString())
            try {
                f.inputStream().use { i -> s.outputStream().use { o -> i.copyTo(o) } }
                stash = s.path
                size = s.length()
            } catch (_: Exception) {
                s.delete() // file already gone or unreadable
            }
        }
        sink.onEvent(kind, rel, false, size, mtime, stash)
    }
}
