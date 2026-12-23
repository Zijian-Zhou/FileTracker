package com.filelocker.core

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.file.Files

data class Entry(val rel: String, val isDir: Boolean, val size: Long, val mtime: Long)

/**
 * Recursive directory walk shared by the in-app (local) scanner and the Shizuku service.
 * Any directory that cannot be listed aborts the whole scan, so that an access problem is
 * never mistaken for "all those files were deleted".
 */
object TreeWalker {
    fun walk(root: File, emit: (Entry) -> Unit) {
        if (!root.isDirectory) throw FileNotFoundException("ERR_NOT_DIR|${root.path}")
        rec(root, "", emit)
    }

    private fun rec(dir: File, prefix: String, emit: (Entry) -> Unit) {
        val children = dir.listFiles()
        if (children == null) {
            if (!dir.exists()) return // vanished during the scan
            throw IOException("ERR_CANT_LIST|${dir.path}")
        }
        for (f in children) {
            if (Files.isSymbolicLink(f.toPath())) continue
            val rel = if (prefix.isEmpty()) f.name else "$prefix/${f.name}"
            if (f.isDirectory) {
                emit(Entry(rel, true, 0, f.lastModified()))
                rec(f, rel, emit)
            } else {
                emit(Entry(rel, false, f.length(), f.lastModified()))
            }
        }
    }

    // ---- pipe protocol: 1 entry | 2 error(UTF) | 0 end ----
    fun writeScan(root: File, out: DataOutputStream) {
        try {
            walk(root) { e ->
                out.writeByte(1)
                out.writeBoolean(e.isDir)
                out.writeLong(e.size)
                out.writeLong(e.mtime)
                out.writeUTF(e.rel)
            }
        } catch (t: Throwable) {
            out.writeByte(2)
            out.writeUTF((t.message ?: t.toString()).take(1000))
        }
        out.writeByte(0)
        out.flush()
    }

    fun readScan(inp: DataInputStream): List<Entry> {
        val list = ArrayList<Entry>()
        while (true) {
            when (inp.readByte().toInt()) {
                1 -> {
                    val dir = inp.readBoolean()
                    val size = inp.readLong()
                    val mtime = inp.readLong()
                    list += Entry(inp.readUTF(), dir, size, mtime)
                }
                2 -> throw IOException(inp.readUTF())
                0 -> return list
                else -> throw IOException("ERR_CORRUPT")
            }
        }
    }
}
