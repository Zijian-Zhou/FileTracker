package com.filelocker.core

import android.content.Context
import java.io.File

object Prefs {
    private fun sp(c: Context) = c.getSharedPreferences("prefs", Context.MODE_PRIVATE)

    fun monitoring(c: Context) = sp(c).getBoolean("monitoring", false)
    fun setMonitoring(c: Context, v: Boolean) = sp(c).edit().putBoolean("monitoring", v).apply()

    fun intervalSec(c: Context) = sp(c).getInt("interval", 30)
    fun setIntervalSec(c: Context, v: Int) = sp(c).edit().putInt("interval", v.coerceAtLeast(5)).apply()

    fun maxBackupMb(c: Context) = sp(c).getInt("max_mb", 100)
    fun setMaxBackupMb(c: Context, v: Int) = sp(c).edit().putInt("max_mb", v.coerceAtLeast(1)).apply()

    /** Where backed-up versions live: /sdcard/Android/data/<pkg>/files/backups (falls back to internal). */
    fun backupRoot(c: Context): File =
        File(c.getExternalFilesDir(null) ?: c.filesDir, "backups").apply { mkdirs() }
}
