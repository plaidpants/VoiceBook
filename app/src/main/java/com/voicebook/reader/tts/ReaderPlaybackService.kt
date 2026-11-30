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

    /** Seek within the current chapter (from dragging the notification's progress bar), in ms. */
    @Volatile var seekHandler: ((Long) -> Unit)? = null
}

/** Estimated position in the current chapter, for the notification's progress bar. */
data class ChapterProgress(val chapterTitle: String, val positionMs: Long, val durationMs: Long)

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
    private var progress: ChapterProgress? = null
    /** Rate the bar advances between updates (1 = real time). 0 while paused. */
    private var progressSpeed = 1f

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        session = MediaSession(this, "VoiceBook").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onMediaButtonEvent(mediaButtonIntent: Intent): Boolean {
                    val event = mediaButtonIntent.getParcelableExtra<android.view.KeyEvent>(Intent.EXTRA_KEY_EVENT)
                    if (event != null && event.action == android.view.KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                        when (event.keyCode) {
                            android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
                            android.view.KeyEvent.KEYCODE_HEADSETHOOK -> { dispatch(PlaybackRemote.Command.PLAY_PAUSE); return true }
                            android.view.KeyEvent.KEYCODE_MEDIA_PLAY -> { dispatch(PlaybackRemote.Command.PLAY); return true }
                            android.view.KeyEvent.KEYCODE_MEDIA_PAUSE -> { dispatch(PlaybackRemote.Command.PAUSE); return true }
                            android.view.KeyEvent.KEYCODE_MEDIA_NEXT -> { dispatch(PlaybackRemote.Command.NEXT); return true }
                            android.view.KeyEvent.KEYCODE_MEDIA_PREVIOUS -> { dispatch(PlaybackRemote.Command.PREVIOUS); return true }
                        }
                    }
                    return super.onMediaButtonEvent(mediaButtonIntent)
                }
                override fun onPlay() = dispatch(PlaybackRemote.Command.PLAY)
                override fun onPause() = dispatch(PlaybackRemote.Command.PAUSE)
                override fun onSkipToNext() = dispatch(PlaybackRemote.Command.NEXT)
                override fun onSkipToPrevious() = dispatch(PlaybackRemote.Command.PREVIOUS)
                override fun onStop() = dispatch(PlaybackRemote.Command.PAUSE)
                override fun onSeekTo(pos: Long) {
                    PlaybackRemote.seekHandler?.invoke(pos)
                }
            })
            isActive = true
        }
    }

    override fun onDestroy() {
        handler.removeCallbacks(demote)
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
                if (intent.hasExtra(EXTRA_DURATION_MS)) {
                    progress = ChapterProgress(
                        chapterTitle = intent.getStringExtra(EXTRA_CHAPTER) ?: "",
                        positionMs = intent.getLongExtra(EXTRA_POSITION_MS, 0L),
                        durationMs = intent.getLongExtra(EXTRA_DURATION_MS, 0L)
                    )
                    progressSpeed = intent.getFloatExtra(EXTRA_PROGRESS_SPEED, 1f)
                }
                playing = true
                handler.removeCallbacks(demote)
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

    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private val demote = Runnable {
        // Paused for a long time: stop holding foreground status but keep the notification.
        stopForeground(STOP_FOREGROUND_DETACH)
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification())
    }

    /**
     * Switches to the paused look. The service STAYS in the foreground for a while (as music apps
     * do): a backgrounded app that isn't foreground gets frozen by Android, and then a Bluetooth /
     * headset "play" press can't reach it. After PAUSED_FOREGROUND_MS it steps down.
     */
    fun showPaused() {
        playing = false
        updateSession()
        val notification = buildNotification()
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        }.onFailure {
            getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification)
        }
        handler.removeCallbacks(demote)
        handler.postDelayed(demote, PAUSED_FOREGROUND_MS)
    }

    private fun updateSession() {
        val p = progress
        session.setMetadata(
            MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, title)
                .putString(
                    MediaMetadata.METADATA_KEY_ARTIST,
                    if (p != null && p.chapterTitle.isNotBlank()) "${p.chapterTitle} · page $page of $totalPages"
                    else "Page $page of $totalPages"
                )
                // A duration is what makes Android draw the progress bar in the notification.
                .apply { if (p != null && p.durationMs > 0) putLong(MediaMetadata.METADATA_KEY_DURATION, p.durationMs) }
                .build()
        )
        session.setPlaybackState(
            PlaybackState.Builder()
                .setActions(
                    PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or
                        PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS or
                        PlaybackState.ACTION_STOP or PlaybackState.ACTION_SEEK_TO
                )
                .setState(
                    if (playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED,
                    p?.positionMs ?: PlaybackState.PLAYBACK_POSITION_UNKNOWN,
                    // Android animates the bar between our per-sentence updates at this rate.
                    if (playing) progressSpeed else 0f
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
        private const val PAUSED_FOREGROUND_MS = 10 * 60 * 1000L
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
        private const val EXTRA_CHAPTER = "extra_chapter"
        private const val EXTRA_POSITION_MS = "extra_position_ms"
        private const val EXTRA_DURATION_MS = "extra_duration_ms"
        private const val EXTRA_PROGRESS_SPEED = "extra_progress_speed"

        @Volatile private var instance: ReaderPlaybackService? = null

        private fun intent(
            context: Context, action: String, title: String, page: Int, totalPages: Int,
            progress: ChapterProgress?, progressSpeed: Float
        ) = Intent(context, ReaderPlaybackService::class.java).apply {
            this.action = action
            putExtra(EXTRA_TITLE, title)
            putExtra(EXTRA_PAGE, page)
            putExtra(EXTRA_TOTAL_PAGES, totalPages)
            if (progress != null) {
                putExtra(EXTRA_CHAPTER, progress.chapterTitle)
                putExtra(EXTRA_POSITION_MS, progress.positionMs)
                putExtra(EXTRA_DURATION_MS, progress.durationMs)
                putExtra(EXTRA_PROGRESS_SPEED, progressSpeed)
            }
        }

        fun start(
            context: Context, title: String, page: Int, totalPages: Int,
            progress: ChapterProgress? = null, progressSpeed: Float = 1f
        ) {
            runCatching {
                context.startForegroundService(intent(context, ACTION_START, title, page, totalPages, progress, progressSpeed))
            }
        }

        fun update(
            context: Context, title: String, page: Int, totalPages: Int,
            progress: ChapterProgress? = null, progressSpeed: Float = 1f
        ) {
            // While playing the service is in the foreground, so this is always allowed.
            runCatching {
                context.startService(intent(context, ACTION_UPDATE, title, page, totalPages, progress, progressSpeed))
            }
        }

        /** Playback stopped or paused: keep a resumable "paused" notification (no service start needed). */
        fun stop(context: Context) {
            instance?.showPaused()
        }

        /** Position moved while paused (seek, tapped sentence, page turn): refresh the paused notification. */
        fun refreshPaused(context: Context, title: String, page: Int, totalPages: Int, progress: ChapterProgress?) {
            val svc = instance ?: return
            svc.title = title
            svc.page = page
            svc.totalPages = totalPages
            if (progress != null) svc.progress = progress
            if (!svc.playing) svc.showPaused()
        }

        /** Remove the notification entirely (book closed / app shutting down). */
        fun dismiss(context: Context) {
            val svc = instance ?: return
            svc.stopForeground(STOP_FOREGROUND_REMOVE)
            svc.stopSelf()
        }
    }
}
