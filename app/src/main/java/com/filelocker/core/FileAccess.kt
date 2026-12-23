package com.filelocker.core

import android.os.ParcelFileDescriptor
import com.filelocker.IFileService
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** All methods throw IOException on failure. */
interface FileAccess {
    fun scan(root: String): List<Entry>
    fun openRead(path: String): InputStream
    fun openWrite(path: String): OutputStream
    /** Remove a temporary stash copy (best effort). */
    fun deleteTemp(path: String)
}

/** Direct java.io access with the app's own permissions. */
object LocalAccess : FileAccess {
    override fun scan(root: String): List<Entry> {
        val list = ArrayList<Entry>()
        TreeWalker.walk(File(root)) { list += it }
        return list
    }

    override fun openRead(path: String): InputStream = FileInputStream(path)

    override fun openWrite(path: String): OutputStream {
        File(path).parentFile?.mkdirs()
        return FileOutputStream(path)
    }

    override fun deleteTemp(path: String) { File(path).delete() }
}

/** Access through the Shizuku user service (runs as shell or root). */
class ShizukuAccess(private val svc: IFileService) : FileAccess {
    override fun scan(root: String): List<Entry> = try {
        val pfd = svc.scan(root)
        DataInputStream(BufferedInputStream(ParcelFileDescriptor.AutoCloseInputStream(pfd), 64 * 1024))
            .use { TreeWalker.readScan(it) }
    } catch (e: android.os.RemoteException) {
        throw IOException("ERR_SHIZUKU_SVC|${e.message}", e)
    }

    override fun openRead(path: String): InputStream = try {
        ParcelFileDescriptor.AutoCloseInputStream(svc.openRead(path))
    } catch (e: android.os.RemoteException) {
        throw IOException("ERR_SHIZUKU_SVC|${e.message}", e)
    }

    override fun openWrite(path: String): OutputStream = try {
        BufferedOutputStream(ParcelFileDescriptor.AutoCloseOutputStream(svc.openWrite(path)))
    } catch (e: android.os.RemoteException) {
        throw IOException("ERR_SHIZUKU_SVC|${e.message}", e)
    }

    override fun deleteTemp(path: String) {
        try { svc.deleteStash(path) } catch (_: Exception) { }
    }
}
