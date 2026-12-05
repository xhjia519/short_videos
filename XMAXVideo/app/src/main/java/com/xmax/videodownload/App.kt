package com.xmax.videodownload

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        createDownloadChannel(this)
    }

    companion object {
        const val CHANNEL_DOWNLOAD = "xmax_downloads"

        fun createDownloadChannel(context: Context) {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (manager.getNotificationChannel(CHANNEL_DOWNLOAD) == null) {
                val channel = NotificationChannel(
                    CHANNEL_DOWNLOAD,
                    "下载任务",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "视频与图片下载进度"
                    setShowBadge(false)
                }
                manager.createNotificationChannel(channel)
            }
        }
    }
}
