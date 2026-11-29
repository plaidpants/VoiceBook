package com.voicebook.reader.tts

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.IBinder
import com.voicebook.reader.MainActivity

/** Commands from the notification, lock screen and headset buttons, handled by TtsController. */
object PlaybackRemote {
    enum class Command { PLAY_PAUSE, PLAY, PAUSE, NEXT, PREVIOUS }

    /** Set by TtsController; always invoked on the main thread. */
    @Volatile var handler: ((Command) -> Unit)? = null
}

/**
 * Foreground service + media session for narration. Shows a YouTube-style media notification with
 * previous-sentence / play-pause / next-sentence buttons, which also appear on the lock screen and
 * respond to headset buttons. While paused the notification stays (swipeable) so playback can be
 * resumed from it.
 */
class ReaderPlaybackService : Service() {

    private lateinit var session: MediaSession
    private var title = "VoiceBook"
    private var page = 1
    private var totalPages = 1
    private var playing = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        session = MediaSession(this, "VoiceBook").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() = dispatch(PlaybackRemote.Command.PLAY)
                override fun onPause() = dispatch(PlaybackRemote.Command.PAUSE)
                override fun onSkipToNext() = dispatch(PlaybackRemote.Command.NEXT)
                override fun onSkipToPrevious() = dispatch(PlaybackRemote.Command.PREVIOUS)
                override fun onStop() = dispatch(PlaybackRemote.Command.PAUSE)
            })
            isActive = true
        }
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        session.isActive = false
        session.release()
        super.onDestroy()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_DISMISS -> {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_PLAY_PAUSE -> dispatch(PlaybackRemote.Command.PLAY_PAUSE)
            ACTION_NEXT -> dispatch(PlaybackRemote.Command.NEXT)
            ACTION_PREVIOUS -> dispatch(PlaybackRemote.Command.PREVIOUS)
            ACTION_START, ACTION_UPDATE -> {
                title = intent.getStringExtra(EXTRA_TITLE) ?: title
                page = intent.getIntExtra(EXTRA_PAGE, page)
                totalPages = intent.getIntExtra(EXTRA_TOTAL_PAGES, totalPages)
                playing = true
                val notification = buildNotification()
                updateSession()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
                } else {
                    startForeground(NOTIFICATION_ID, notification)
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun dispatch(command: PlaybackRemote.Command) {
        PlaybackRemote.handler?.invoke(command)
    }

    /** Switches to the paused look: leaves foreground but keeps the notification so it can resume. */
    fun showPaused() {
        playing = false
        updateSession()
        stopForeground(STOP_FOREGROUND_DETACH)
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification())
    }

    private fun updateSession() {
        session.setMetadata(
            MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, title)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, "Page $page of $totalPages")
                .build()
        )
        session.setPlaybackState(
            PlaybackState.Builder()
                .setActions(
                    PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or
                        PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS or
                        PlaybackState.ACTION_STOP
                )
                .setState(
                    if (playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED,
                    PlaybackState.PLAYBACK_POSITION_UNKNOWN,
                    if (playing) 1f else 0f
                )
                .build()
        )
    }

    private fun serviceIntent(action: String, requestCode: Int): PendingIntent =
        PendingIntent.getService(
            this,
            requestCode,
            Intent(this, ReaderPlaybackService::class.java).setAction(action),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

    private fun buildNotification(): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Ebook Narration", NotificationManager.IMPORTANCE_LOW)
        )
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply { flags = Intent.FLAG_ACTIVITY_SINGLE_TOP },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        fun action(icon: Int, label: String, pi: PendingIntent) =
            Notification.Action.Builder(Icon.createWithResource(this, icon), label, pi).build()

        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(if (playing) android.R.drawable.ic_media_play else android.R.drawable.ic_media_pause)
            .setContentTitle(title)
            .setContentText(if (playing) "Reading page $page of $totalPages" else "Paused · page $page of $totalPages")
            .setContentIntent(openIntent)
            .setDeleteIntent(serviceIntent(ACTION_DISMISS, 4))
            .setOngoing(playing)
            .setShowWhen(false)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setCategory(Notification.CATEGORY_TRANSPORT)
            .addAction(action(android.R.drawable.ic_media_previous, "Previous sentence", serviceIntent(ACTION_PREVIOUS, 1)))
            .addAction(
                if (playing) action(android.R.drawable.ic_media_pause, "Pause", serviceIntent(ACTION_PLAY_PAUSE, 2))
                else action(android.R.drawable.ic_media_play, "Play", serviceIntent(ACTION_PLAY_PAUSE, 2))
            )
            .addAction(action(android.R.drawable.ic_media_next, "Next sentence", serviceIntent(ACTION_NEXT, 3)))
            .setStyle(
                Notification.MediaStyle()
                    .setMediaSession(session.sessionToken)
                    .setShowActionsInCompactView(0, 1, 2)
            )
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "voicebook_narration"
        private const val NOTIFICATION_ID = 1001
        private const val ACTION_START = "com.voicebook.reader.ACTION_START"
        private const val ACTION_UPDATE = "com.voicebook.reader.ACTION_UPDATE"
        private const val ACTION_DISMISS = "com.voicebook.reader.ACTION_DISMISS"
        private const val ACTION_PLAY_PAUSE = "com.voicebook.reader.ACTION_PLAY_PAUSE"
        private const val ACTION_NEXT = "com.voicebook.reader.ACTION_NEXT"
        private const val ACTION_PREVIOUS = "com.voicebook.reader.ACTION_PREVIOUS"
        private const val EXTRA_TITLE = "extra_title"
        private const val EXTRA_PAGE = "extra_page"
        private const val EXTRA_TOTAL_PAGES = "extra_total_pages"

        @Volatile private var instance: ReaderPlaybackService? = null

        private fun intent(context: Context, action: String, title: String, page: Int, totalPages: Int) =
            Intent(context, ReaderPlaybackService::class.java).apply {
                this.action = action
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_PAGE, page)
                putExtra(EXTRA_TOTAL_PAGES, totalPages)
            }

        fun start(context: Context, title: String, page: Int, totalPages: Int) {
            runCatching {
                context.startForegroundService(intent(context, ACTION_START, title, page, totalPages))
            }
        }

        fun update(context: Context, title: String, page: Int, totalPages: Int) {
            // While playing the service is in the foreground, so this is always allowed.
            runCatching { context.startService(intent(context, ACTION_UPDATE, title, page, totalPages)) }
        }

        /** Playback stopped or paused: keep a resumable "paused" notification (no service start needed). */
        fun stop(context: Context) {
            instance?.showPaused()
        }

        /** Remove the notification entirely (book closed / app shutting down). */
        fun dismiss(context: Context) {
            val svc = instance ?: return
            svc.stopForeground(STOP_FOREGROUND_REMOVE)
            svc.stopSelf()
        }
    }
}
