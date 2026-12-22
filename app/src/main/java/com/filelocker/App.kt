package com.filelocker

import android.app.Application
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.filelocker.core.ShizukuBridge
import com.filelocker.service.ScanWorker
import java.util.concurrent.TimeUnit

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        ShizukuBridge.init(this)
        // Safety net in case the foreground service is killed by the system.
        WorkManager.getInstance(this).enqueueUniquePeriodicWork(
            "periodic-scan",
            ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<ScanWorker>(15, TimeUnit.MINUTES).build()
        )
    }
}
