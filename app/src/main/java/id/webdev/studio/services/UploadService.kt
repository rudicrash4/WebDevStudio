package id.webdev.studio.services

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import id.webdev.studio.MainActivity
import id.webdev.studio.R
import id.webdev.studio.WebDevApp

/**
 * Foreground service untuk unggahan GitHub: menjaga proses, CPU (wake lock) dan Wi-Fi tetap aktif
 * saat aplikasi di latar belakang atau layar mati. Pekerjaannya sendiri dijalankan oleh UploadCenter.
 */
class UploadService : Service() {
    private var wake: PowerManager.WakeLock? = null
    private var wifi: WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) { (application as WebDevApp).uploads.cancelUpload(); return START_NOT_STICKY }
        startForeground(NOTIF_ID, build(this, text))
        if (wake == null) {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "webdevstudio:upload").apply { setReferenceCounted(false); acquire(24 * 60 * 60 * 1000L) }
        }
        if (wifi == null) try {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            @Suppress("DEPRECATION")
            wifi = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "webdevstudio:upload").apply { setReferenceCounted(false); acquire() }
        } catch (_: Exception) {}
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        try { wake?.takeIf { it.isHeld }?.release() } catch (_: Exception) {}
        try { wifi?.takeIf { it.isHeld }?.release() } catch (_: Exception) {}
        wake = null; wifi = null
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "uploads"
        private const val CHANNEL_DONE = "uploads_done"
        private const val NOTIF_ID = 1002
        private const val NOTIF_DONE = 1003
        const val ACTION_CANCEL = "id.webdev.studio.CANCEL_UPLOAD"
        @Volatile private var text = "Mengunggah ke GitHub…"

        private fun channels(ctx: Context) {
            if (Build.VERSION.SDK_INT >= 26) {
                val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                nm.createNotificationChannel(NotificationChannel(CHANNEL, "Unggahan GitHub", NotificationManager.IMPORTANCE_LOW))
                nm.createNotificationChannel(NotificationChannel(CHANNEL_DONE, "Hasil unggahan", NotificationManager.IMPORTANCE_DEFAULT))
            }
        }

        private fun open(ctx: Context) = PendingIntent.getActivity(ctx, 0, Intent(ctx, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

        private fun build(ctx: Context, t: String): Notification {
            channels(ctx)
            val cancel = PendingIntent.getService(ctx, 2, Intent(ctx, UploadService::class.java).setAction(ACTION_CANCEL),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            return NotificationCompat.Builder(ctx, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat).setContentTitle("WebDev Studio — mengunggah")
                .setContentText(t).setStyle(NotificationCompat.BigTextStyle().bigText(t))
                .setOngoing(true).setOnlyAlertOnce(true).setProgress(0, 0, true)
                .setContentIntent(open(ctx)).addAction(0, "Batalkan", cancel).build()
        }

        fun start(ctx: Context) {
            text = "Mengunggah ke GitHub…"
            try { ContextCompat.startForegroundService(ctx, Intent(ctx, UploadService::class.java)) } catch (_: Exception) {}
        }

        fun update(ctx: Context, t: String) {
            text = t
            try { (ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).notify(NOTIF_ID, build(ctx, t)) } catch (_: Exception) {}
        }

        fun finish(ctx: Context, msg: String, ok: Boolean) {
            try { ctx.stopService(Intent(ctx, UploadService::class.java)) } catch (_: Exception) {}
            try {
                channels(ctx)
                val n = NotificationCompat.Builder(ctx, CHANNEL_DONE).setSmallIcon(R.drawable.ic_stat)
                    .setContentTitle(if (ok) "Unggahan selesai" else "Unggahan terhenti")
                    .setContentText(msg).setStyle(NotificationCompat.BigTextStyle().bigText(msg))
                    .setAutoCancel(true).setContentIntent(open(ctx)).build()
                (ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).notify(NOTIF_DONE, n)
            } catch (_: Exception) {}
        }
    }
}
