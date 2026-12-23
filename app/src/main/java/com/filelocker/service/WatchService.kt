package com.filelocker.service

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.filelocker.R
import com.filelocker.core.Lang
import com.filelocker.core.Prefs
import com.filelocker.core.Realtime
import com.filelocker.data.Db
import com.filelocker.core.Tracker
import com.filelocker.ui.MainActivity
import kotlinx.coroutines.*

class WatchService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null
    private var total = 0

    companion object {
        private const val CH = "watch"
        private const val ID = 1

        fun start(c: Context) = ContextCompat.startForegroundService(c, Intent(c, WatchService::class.java))
        fun stop(c: Context) { c.stopService(Intent(c, WatchService::class.java)) }
    }

    override fun attachBaseContext(base: Context) = super.attachBaseContext(Lang.wrap(base))

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH, getString(R.string.ch_name), NotificationManager.IMPORTANCE_LOW))
        ServiceCompat.startForeground(
            this, ID, notification(getString(R.string.notif_running)), if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        )
        if (job?.isActive != true) {
            job = scope.launch {
                val tracker = Tracker(applicationContext)
                val rt = Realtime(applicationContext)
                val dao = Db.get(applicationContext).dao()
                launch {
                    for (ev in rt.events) {
                        val n = try { tracker.applyRealtime(ev) } catch (e: CancellationException) { throw e } catch (_: Throwable) { 0 }
                        if (n > 0) { total += n; nm.notify(ID, notification(getString(R.string.notif_recorded_rt, total))) }
                    }
                }
                launch {
                    for (id in rt.overflow) try { tracker.scanFolder(id) } catch (e: CancellationException) { throw e } catch (_: Throwable) { }
                }
                try {
                  while (isActive) {
                    try {
                        rt.ensure(dao.enabledFolders())
                        val n = tracker.scanAll()
                        total += n
                        if (n > 0) nm.notify(ID, notification(getString(R.string.notif_recorded, total, n)))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Throwable) { /* keep monitoring */ }
                    delay(Prefs.intervalSec(applicationContext) * 1000L)
                  }
                } finally {
                    withContext(NonCancellable) { rt.stopAll() }
                }
            }
        }
        return START_STICKY
    }

    private fun notification(text: String): Notification {
        val pi = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CH)
            .setSmallIcon(android.R.drawable.ic_menu_save)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(text)
            .setContentIntent(pi)
            .setOngoing(true)
            .build()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}

class BootReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        if (i.action == Intent.ACTION_BOOT_COMPLETED && Prefs.monitoring(c)) WatchService.start(c)
    }
}

class ScanWorker(ctx: Context, p: WorkerParameters) : CoroutineWorker(ctx, p) {
    override suspend fun doWork(): Result {
        try { Tracker(applicationContext).scanAll() } catch (_: Exception) { }
        return Result.success()
    }
}
