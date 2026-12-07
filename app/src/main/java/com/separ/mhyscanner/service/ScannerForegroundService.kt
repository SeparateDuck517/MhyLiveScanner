package com.separ.mhyscanner.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import com.separ.mhyscanner.MainActivity
import com.separ.mhyscanner.MhyScannerApp
import java.util.concurrent.atomic.AtomicBoolean

class ScannerForegroundService : Service() {
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureChannels(this)
        if (intent == null) {
            stopSelf()
            return START_NOT_STICKY
        }

        when (intent.action) {
            ACTION_STOP -> {
                (application as MhyScannerApp).scannerController.stopMonitoring()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_START -> {
                val text = intent.getStringExtra(EXTRA_TEXT) ?: "直播抢码监听中..."
                acquireWakeLock()
                val notif = buildOngoingNotification(this, text)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    startForeground(
                        NOTIF_ID_ONGOING,
                        notif,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                    )
                } else {
                    startForeground(NOTIF_ID_ONGOING, notif)
                }
                running.set(true)
                return START_NOT_STICKY
            }
            else -> {
                stopSelf()
                return START_NOT_STICKY
            }
        }
    }

    override fun onTimeout(startId: Int) {
        handleServiceTimeout()
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        handleServiceTimeout()
    }

    private fun handleServiceTimeout() {
        running.set(false)
        releaseWakeLock()
        runCatching {
            (application as MhyScannerApp).scannerController.stopMonitoring()
        }
        notifyAlert(
            this,
            "后台监听已达到系统时长上限",
            "Android 系统限制单次前台数据同步时长，已自动停止监听，请重新启动"
        )
        stopSelf()
    }

    override fun onDestroy() {
        running.set(false)
        releaseWakeLock()
        super.onDestroy()
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(PowerManager::class.java)
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MhyLiveScanner::StreamMonitor").apply {
            setReferenceCounted(false)
            acquire(3 * 60 * 60 * 1000L)
        }
    }

    private fun releaseWakeLock() {
        runCatching {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        }
        wakeLock = null
    }

    companion object {
        private const val CHANNEL_ONGOING = "mhy_scanner_ongoing"
        private const val CHANNEL_ALERT = "mhy_scanner_alert"
        private const val NOTIF_ID_ONGOING = 1001
        private const val NOTIF_ID_ALERT = 1002

        private const val ACTION_START = "com.separ.mhyscanner.action.START"
        private const val ACTION_STOP = "com.separ.mhyscanner.action.STOP"
        private const val EXTRA_TEXT = "text"

        private val running = AtomicBoolean(false)

        private fun buildOngoingNotification(context: Context, contentText: String): Notification {
            val openIntent = PendingIntent.getActivity(
                context,
                0,
                Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val stopIntent = PendingIntent.getService(
                context,
                1,
                Intent(context, ScannerForegroundService::class.java).setAction(ACTION_STOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            return NotificationCompat.Builder(context, CHANNEL_ONGOING)
                .setSmallIcon(android.R.drawable.ic_menu_camera)
                .setContentTitle("MHY 直播抢码运行中")
                .setContentText(contentText)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(openIntent)
                .addAction(android.R.drawable.ic_media_pause, "停止监听", stopIntent)
                .build()
        }

        fun ensureChannels(context: Context) {
            val nm = context.getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(CHANNEL_ONGOING) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_ONGOING,
                        "直播抢码常驻服务",
                        NotificationManager.IMPORTANCE_LOW
                    ).apply {
                        description = "保持后台直播流解码与抢码连接"
                    }
                )
            }
            if (nm.getNotificationChannel(CHANNEL_ALERT) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_ALERT,
                        "抢码结果提醒",
                        NotificationManager.IMPORTANCE_HIGH
                    ).apply {
                        description = "捕获二维码、登录成功或直播中断提醒"
                    }
                )
            }
        }

        fun start(context: Context, text: String) {
            ensureChannels(context)
            val intent = Intent(context, ScannerForegroundService::class.java)
                .setAction(ACTION_START)
                .putExtra(EXTRA_TEXT, text)
            runCatching { context.startForegroundService(intent) }
        }

        fun updateStatus(context: Context, text: String) {
            if (!running.get()) return
            runCatching {
                ensureChannels(context)
                context.getSystemService(NotificationManager::class.java)
                    .notify(NOTIF_ID_ONGOING, buildOngoingNotification(context, text))
            }
        }

        fun stop(context: Context) {
            running.set(false)
            runCatching { context.stopService(Intent(context, ScannerForegroundService::class.java)) }
        }

        fun notifyAlert(context: Context, title: String, text: String) {
            ensureChannels(context)
            val openIntent = PendingIntent.getActivity(
                context,
                2,
                Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val notif = NotificationCompat.Builder(context, CHANNEL_ALERT)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle(title)
                .setContentText(text)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .setContentIntent(openIntent)
                .build()
            runCatching {
                context.getSystemService(NotificationManager::class.java)
                    .notify(NOTIF_ID_ALERT, notif)
            }
        }
    }
}
