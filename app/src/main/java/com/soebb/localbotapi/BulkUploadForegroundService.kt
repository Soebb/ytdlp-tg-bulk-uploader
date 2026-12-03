package com.soebb.localbotapi

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder

class BulkUploadForegroundService : Service() {
    companion object {
        private const val CHANNEL_ID = "local_bot_api_bulk_upload"
        private const val NOTIFICATION_ID = 2062
        @Volatile private var downloadPercent = 0
        @Volatile private var uploadPercent = 0
        @Volatile private var currentStage = "Preparing upload"

        fun updateProgress(context: Context, stage: String, download: Int, upload: Int) {
            currentStage = stage
            downloadPercent = download.coerceIn(0, 100)
            uploadPercent = upload.coerceIn(0, 100)
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.notify(NOTIFICATION_ID, buildNotification(context))
        }

        private fun buildNotification(context: Context): Notification {
            val detail = "Download: $downloadPercent%  •  Upload: $uploadPercent%"
            return Notification.Builder(context, CHANNEL_ID)
                .setContentTitle("Instagram bulk upload")
                .setContentText(detail)
                .setStyle(Notification.BigTextStyle().bigText("$currentStage\n$detail"))
                .setSubText(currentStage)
                .setProgress(100, if (currentStage.contains("upload", true)) uploadPercent else downloadPercent, false)
                .setSmallIcon(android.R.drawable.stat_sys_upload)
                .setOngoing(true)
                .build()
        }
    }

    override fun onCreate() {
        super.onCreate()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(CHANNEL_ID, "Instagram bulk upload", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        updateProgress(this, "Preparing upload", 0, 0)
        startForeground(NOTIFICATION_ID, buildNotification(this))
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }
}
