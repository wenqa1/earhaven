package com.earhaven.rebuild

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.drawable.Icon
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.IBinder
import androidx.compose.runtime.snapshotFlow
import com.earhaven.rebuild.audio.AudioState
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/** Hosts system controls for the existing process player. Never opens media or grants itself focus. */
class BackgroundPlaybackService : Service() {
    companion object {
        private const val CHANNEL = "playback"
        private const val NOTIFICATION = 101
        private const val START = "ensure"
        private const val PLAY = "play"
        private const val PAUSE = "pause"
        private const val PREVIOUS = "previous"
        private const val NEXT = "next"
        private const val STOP = "stop"

        /** Only for a visible user's play request. Acceptance is NOT proof of foreground promotion. */
        fun request(context: Context): Boolean = try {
            context.startForegroundService(
                Intent(context, BackgroundPlaybackService::class.java).setAction(START)
            ) != null
        } catch (_: IllegalStateException) {
            false // Visibility may have changed just before the call.
        } catch (_: SecurityException) {
            false
        }
    }

    private val model by lazy { ListeningModel.retained(application) }
    private val notifications by lazy { getSystemService(NotificationManager::class.java)!! }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val openApp by lazy {
        PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
    }
    private var updates: Job? = null
    private var session: MediaSession? = null
    private var active = false
    private var latestStart = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStart = startId
        when {
            intent?.action == START -> if (!active) activate()
            !active -> stopSelfResult(startId) // A stale control cannot start playback in a new process.
            else -> dispatch(intent?.action)
        }
        return START_NOT_STICKY
    }

    private fun activate() {
        try {
            val labels = labels(model.language)
            notifications.createNotificationChannel(
                NotificationChannel(CHANNEL, labels.getString(R.string.playback_channel),
                    NotificationManager.IMPORTANCE_LOW)
            )
            val media = MediaSession(this, "EarHaven")
            session = media
            media.setSessionActivity(openApp)
            media.setCallback(object : MediaSession.Callback() {
                override fun onPlay() = dispatch(PLAY)
                override fun onPause() = dispatch(PAUSE)
                override fun onSkipToPrevious() = dispatch(PREVIOUS)
                override fun onSkipToNext() = dispatch(NEXT)
                override fun onStop() = dispatch(STOP)
                override fun onSeekTo(pos: Long) {
                    if (active && pos >= 0 && model.audio.state.value.durationMs > 0) model.systemSeek(pos)
                }
            })
            val initial = controls(model.audio.state.value, queue())
            startForeground(NOTIFICATION, notification(initial, media), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
            media.isActive = true
            active = true
            model.setBackgroundServiceActive(true)
            updates = observe(media, initial)
        } catch (_: RuntimeException) {
            // A denied promotion must never count as permission to continue in the background.
            release()
            stopSelfResult(latestStart)
        }
    }

    private fun dispatch(action: String?) {
        if (!active) return
        when (action) {
            PLAY -> model.systemPlay()
            PAUSE -> model.systemPause()
            PREVIOUS -> if (model.previous != null) model.systemStep(-1)
            NEXT -> if (model.next != null) model.systemStep(1)
            STOP -> {
                model.systemPause()
                finish()
            }
        }
    }

    private data class Queue(val selected: Boolean, val previous: Boolean, val next: Boolean, val language: Language)
    private data class Controls(val queue: Queue, val playing: Boolean, val preparing: Boolean, val duration: Long)

    private fun queue() = Queue(model.selected != null, model.previous != null, model.next != null, model.language)
    private fun controls(state: AudioState, queue: Queue) =
        Controls(queue, state.isPlaying, state.preparing, state.durationMs)

    private fun observe(media: MediaSession, initial: Controls) = scope.launch {
        var previous: Controls? = null
        combine(model.audio.state, snapshotFlow { queue() }) { state, queue -> state to queue }
            .collectLatest { (state, queue) ->
                if (!active || session !== media) return@collectLatest
                if (!queue.selected || state.error || state.resumeRejected) {
                    delay(250) // Let a pending retry or replacement publish its state.
                    if (model.selected == null || model.audio.state.value.error || model.audio.state.value.resumeRejected) finish()
                    return@collectLatest
                }
                val current = controls(state, queue)
                try {
                    media.setPlaybackState(playbackState(current, state.positionMs))
                    if (current != previous) {
                        // Provider labels can contain paths or credentials. System surfaces receive
                        // only localized generic metadata, never the URI, display name or artwork.
                        media.setMetadata(MediaMetadata.Builder()
                            .putString(MediaMetadata.METADATA_KEY_TITLE, labels(queue.language).getString(R.string.local_audio))
                            .putLong(MediaMetadata.METADATA_KEY_DURATION, current.duration)
                            .build())
                        if (previous != null || current != initial) {
                            refreshMediaNotification(current, media)
                        }
                        previous = current
                    }
                } catch (_: RuntimeException) {
                    finish()
                    return@collectLatest
                }
                if (!current.playing) {
                    // No permanent foreground service after a stuck preparation, focus loss,
                    // pause or the end of a queue. Resume is always explicit.
                    delay(if (current.preparing) 30_000L else 60_000L)
                    if (model.audio.state.value == state) finish()
                }
            }
    }

    // This helper posts only MediaStyle notifications carrying this session's token.
    // Android exempts media-session notifications from POST_NOTIFICATIONS:
    // https://developer.android.com/develop/ui/compose/notifications/notification-permission#media-sessions
    @SuppressLint("NotificationPermission")
    private fun refreshMediaNotification(current: Controls, media: MediaSession) {
        notifications.notify(NOTIFICATION, notification(current, media))
    }

    private fun playbackState(c: Controls, position: Long): PlaybackState {
        var actions = PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_STOP
        actions = actions or if (c.playing || c.preparing) PlaybackState.ACTION_PAUSE else PlaybackState.ACTION_PLAY
        if (c.queue.previous) actions = actions or PlaybackState.ACTION_SKIP_TO_PREVIOUS
        if (c.queue.next) actions = actions or PlaybackState.ACTION_SKIP_TO_NEXT
        if (c.duration > 0) actions = actions or PlaybackState.ACTION_SEEK_TO
        val state = when {
            c.preparing -> PlaybackState.STATE_BUFFERING
            c.playing -> PlaybackState.STATE_PLAYING
            else -> PlaybackState.STATE_PAUSED
        }
        return PlaybackState.Builder().setActions(actions)
            .setState(state, position, if (c.playing) 1f else 0f).build()
    }

    private fun labels(language: Language): Context {
        val tag = language.tag ?: return this
        return createConfigurationContext(Configuration(resources.configuration).apply {
            setLocale(Locale.forLanguageTag(tag))
        })
    }

    private fun notification(c: Controls, media: MediaSession): Notification {
        val labels = labels(c.queue.language)
        val status = when {
            c.preparing -> R.string.loading
            c.playing -> R.string.current
            else -> R.string.paused
        }
        val builder = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(labels.getString(R.string.local_audio))
            .setContentText(labels.getString(status))
            .setContentIntent(openApp)
            .setCategory(Notification.CATEGORY_TRANSPORT)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setOngoing(c.playing || c.preparing)
        var count = 0
        fun button(action: String, icon: Int, label: Int) {
            val intent = Intent(this, BackgroundPlaybackService::class.java).setAction(action)
            val control = PendingIntent.getService(this, 0, intent, PendingIntent.FLAG_IMMUTABLE)
            builder.addAction(Notification.Action.Builder(
                Icon.createWithResource(this, icon), labels.getString(label), control
            ).build())
            count++
        }
        if (c.queue.previous) button(PREVIOUS, android.R.drawable.ic_media_previous, R.string.previous)
        if (c.playing || c.preparing) button(PAUSE, android.R.drawable.ic_media_pause, R.string.pause)
        else button(PLAY, android.R.drawable.ic_media_play, R.string.play)
        if (c.queue.next) button(NEXT, android.R.drawable.ic_media_next, R.string.next)
        val compact = IntArray(count) { it }
        button(STOP, android.R.drawable.ic_menu_close_clear_cancel, R.string.playback_stop)
        return builder.setStyle(Notification.MediaStyle().setMediaSession(media.sessionToken)
            .setShowActionsInCompactView(*compact)).setVisibility(Notification.VISIBILITY_PRIVATE).build()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        if (active) {
            val state = model.audio.state.value
            if (!state.isPlaying && !state.preparing) finish()
        }
        super.onTaskRemoved(rootIntent)
    }

    private fun finish() {
        // Don't withdraw an owner while a newer foreground start is waiting on the main looper.
        if (stopSelfResult(latestStart)) release()
    }

    private fun release() {
        active = false
        updates?.cancel()
        updates = null
        session?.release()
        session = null
        model.setBackgroundServiceActive(false)
        stopForeground(STOP_FOREGROUND_REMOVE)
    }

    override fun onDestroy() {
        scope.cancel()
        if (session != null || active) release()
        super.onDestroy()
    }
}
