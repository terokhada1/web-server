package com.hybrid.apkbuilder.service

import android.app.*
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import com.hybrid.apkbuilder.engine.BuildRunner
import kotlinx.coroutines.*

/** Foreground service that keeps the process (and CPU) alive while BuildRunner is running a build. */
class BuildService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var watcher: Job? = null
    private var wake: PowerManager.WakeLock? = null
    private var lastNotify = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureChannel()
        startForeground(ONGOING_ID, notification("Build running…", ongoing = true))
        if (intent?.action == ACTION_CANCEL) BuildRunner.cancel()
        if (wake == null) {
            wake = (getSystemService(Context.POWER_SERVICE) as PowerManager)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "hab:build").apply { acquire(3 * 60 * 60 * 1000L) }
        }
        if (watcher == null) watcher = scope.launch {
            BuildRunner.state.collect { st ->
                val nm = getSystemService(NotificationManager::class.java)
                if (st.running) {
                    val now = System.currentTimeMillis()
                    if (now - lastNotify > 1000) {
                        lastNotify = now
                        nm.notify(ONGOING_ID, notification(st.log.lastOrNull()?.line?.take(120) ?: "Starting…", ongoing = true))
                    }
                } else {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    nm.notify(DONE_ID, notification(st.status, ongoing = false))
                    stopSelf()
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        wake?.let { if (it.isHeld) it.release() }
        scope.cancel()
        super.onDestroy()
    }

    private fun ensureChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null)
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Builds", NotificationManager.IMPORTANCE_LOW))
    }

    private fun notification(text: String, ongoing: Boolean): Notification {
        val open = PendingIntent.getActivity(this, 0,
            packageManager.getLaunchIntentForPackage(packageName), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val b = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Hybrid APK Builder")
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(ongoing)
            .setOnlyAlertOnce(true)
        if (ongoing) {
            val cancel = PendingIntent.getService(this, 1, Intent(this, BuildService::class.java).setAction(ACTION_CANCEL),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            b.addAction(0, "Cancel", cancel).setProgress(0, 0, true)
        } else b.setAutoCancel(true)
        return b.build()
    }

    companion object {
        const val ACTION_CANCEL = "com.hybrid.apkbuilder.CANCEL_BUILD"
        private const val CHANNEL = "builds"
        private const val ONGOING_ID = 1001
        private const val DONE_ID = 1002
    }
}
