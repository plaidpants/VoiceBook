package com.voicebook.reader.tts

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
import androidx.core.app.NotificationCompat
import com.voicebook.reader.MainActivity

class ReaderPlaybackService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_START, ACTION_UPDATE -> {
                val title = intent.getStringExtra(EXTRA_TITLE) ?: "VoiceBook"
                val page = intent.getIntExtra(EXTRA_PAGE, 1)
                val totalPages = intent.getIntExtra(EXTRA_TOTAL_PAGES, 1)
                val notification = buildNotification(title, page, totalPages)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    startForeground(
                        NOTIFICATION_ID,
                        notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                    )
                } else {
                    startForeground(NOTIFICATION_ID, notification)
                }
            }
        }
        return START_STICKY
    }

    private fun buildNotification(title: String, page: Int, totalPages: Int): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Ebook Narration",
                NotificationManager.IMPORTANCE_LOW
            )
            manager.createNotificationChannel(channel)
        }

        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(title)
            .setContentText("Reading page $page of $totalPages")
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setSilent(true)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "voicebook_narration"
        private const val NOTIFICATION_ID = 1001
        private const val ACTION_START = "com.voicebook.reader.ACTION_START"
        private const val ACTION_UPDATE = "com.voicebook.reader.ACTION_UPDATE"
        private const val ACTION_STOP = "com.voicebook.reader.ACTION_STOP"
        private const val EXTRA_TITLE = "extra_title"
        private const val EXTRA_PAGE = "extra_page"
        private const val EXTRA_TOTAL_PAGES = "extra_total_pages"

        fun start(context: Context, title: String, page: Int, totalPages: Int) {
            val intent = Intent(context, ReaderPlaybackService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_PAGE, page)
                putExtra(EXTRA_TOTAL_PAGES, totalPages)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun update(context: Context, title: String, page: Int, totalPages: Int) {
            val intent = Intent(context, ReaderPlaybackService::class.java).apply {
                action = ACTION_UPDATE
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_PAGE, page)
                putExtra(EXTRA_TOTAL_PAGES, totalPages)
            }
            context.startService(intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, ReaderPlaybackService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }
    }
}
