package com.mobilaunch.multitool

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.os.PowerManager

/** Keeps the process and CPU awake while MainActivity's write coroutine runs. */
class FlashService : Service() {
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel("flash", "USB writing", NotificationManager.IMPORTANCE_LOW)
        )
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        startForeground(1, Notification.Builder(this, "flash")
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle("Writing USB drive")
            .setContentText("Keep the drive connected.")
            .setContentIntent(open)
            .setOngoing(true)
            .build())
        if (wakeLock == null) {
            wakeLock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "multitool:flash")
                .apply { acquire(6 * 60 * 60 * 1000L) }
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) = stopSelf()

    override fun onDestroy() {
        wakeLock?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }

    companion object {
        fun start(context: Context) {
            check(context.startService(Intent(context, FlashService::class.java)) != null) {
                "Android did not start the USB write service."
            }
        }
        fun notifyDone(context: Context, text: String) {
            runCatching {
                context.getSystemService(NotificationManager::class.java).notify(2,
                    Notification.Builder(context, "flash").setSmallIcon(android.R.drawable.stat_sys_upload_done)
                        .setContentTitle("MultiTool finished").setContentText(text).setAutoCancel(true).build())
            }
        }
        fun stop(context: Context) {
            context.stopService(Intent(context, FlashService::class.java))
        }
    }
}
