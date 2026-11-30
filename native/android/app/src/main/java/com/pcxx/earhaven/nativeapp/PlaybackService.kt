package com.pcxx.earhaven.nativeapp

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Process
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.Log as Media3Log
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.pcxx.earhaven.nativeapp.domain.PlaybackMode
import com.pcxx.earhaven.nativeapp.domain.SleepTimerState
import dagger.hilt.android.AndroidEntryPoint
import java.util.UUID
import javax.inject.Inject

internal const val PLAY_AUDIO_ACTION = "com.pcxx.earhaven.nativeapp.PLAY_AUDIO"
internal const val PLAY_QUEUE_AUDIO_ACTION = "com.pcxx.earhaven.nativeapp.PLAY_QUEUE_AUDIO"
internal const val SET_PLAYBACK_MODE_ACTION = "com.pcxx.earhaven.nativeapp.SET_PLAYBACK_MODE"
internal const val CLEAR_PLAYBACK_NOTICE_ACTION = "com.pcxx.earhaven.nativeapp.CLEAR_PLAYBACK_NOTICE"
internal const val EXTRA_AUDIO_ID = "audio_id"
internal const val EXTRA_PLAYBACK_MODE = "playback_mode"

@UnstableApi
@AndroidEntryPoint
class PlaybackService : MediaSessionService() {
    @Inject internal lateinit var libraryStore: LibraryStore
    @Inject internal lateinit var playbackSession: AndroidPlaybackSession

    private lateinit var engine: AndroidPlaybackEngine
    private lateinit var sleepTimer: SleepTimer
    private var mediaSession: MediaSession? = null
    private val customActions = listOf(
        PLAY_AUDIO_ACTION,
        PLAY_QUEUE_AUDIO_ACTION,
        SET_PLAYBACK_MODE_ACTION,
        CLEAR_PLAYBACK_NOTICE_ACTION,
        SET_SLEEP_TIMER_ACTION,
        CANCEL_SLEEP_TIMER_ACTION,
    )

    override fun onCreate() {
        super.onCreate()
        // Media3 logs source exceptions with file paths or content URIs. Report only error codes.
        Media3Log.setLogLevel(Media3Log.LOG_LEVEL_OFF)
        val attributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH)
            .build()
        val player = ExoPlayer.Builder(this)
            .setAudioAttributes(attributes, true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .setPauseAtEndOfMediaItems(true)
            .build()
        val timerPreferences = getSharedPreferences(SleepTimer.PREFERENCES_NAME, Context.MODE_PRIVATE)
        val handler = Handler(player.applicationLooper)
        sleepTimer = SleepTimer(
            nowMs = System::currentTimeMillis,
            schedule = { delay, tick ->
                val work = Runnable(tick)
                handler.postDelayed(work, delay)
                val cancel = { handler.removeCallbacks(work) }
                cancel
            },
            readCountdown = {
                timerPreferences.getLong(SleepTimer.KEY_DEADLINE_MS, 0L).takeIf { it > 0L }?.let { deadline ->
                    val minutes = timerPreferences.getInt(SleepTimer.KEY_MINUTES, 0).takeIf { it in 1..180 }
                    SleepCountdown(deadline, minutes)
                }
            },
            writeCountdown = { countdown ->
                val edit = timerPreferences.edit()
                if (countdown == null) {
                    edit.remove(SleepTimer.KEY_DEADLINE_MS).remove(SleepTimer.KEY_MINUTES)
                } else {
                    edit.putLong(SleepTimer.KEY_DEADLINE_MS, countdown.deadlineMs)
                        .putInt(SleepTimer.KEY_MINUTES, countdown.minutes ?: 0)
                }
                edit.commit()
            },
            readVolume = { player.volume },
            writeVolume = { player.volume = it },
            publishState = { state -> playbackSession.update { it.copy(sleepTimer = state) } },
            pausePlayback = { engine.setPlaying(false) },
        )
        engine = AndroidPlaybackEngine(player, libraryStore, playbackSession, sleepTimer)
        sleepTimer.restore()
        val openApp = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        mediaSession = MediaSession.Builder(this, engine.sessionPlayer)
            // Media3 addresses immutable notification actions to this live session ID.
            .setId("earhaven-player-${UUID.randomUUID()}")
            .setSessionActivity(openApp)
            .setCallback(SessionCallback())
            .build()
        engine.restore()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? =
        mediaSession.takeIf { isAllowedController(controllerInfo) }

    override fun onDestroy() {
        sleepTimer.close()
        mediaSession?.release()
        mediaSession = null
        engine.close()
        super.onDestroy()
    }

    private fun isAppController(controller: MediaSession.ControllerInfo): Boolean =
        controller.uid == Process.myUid() && controller.packageName == packageName

    // Media3's notification controller connects in-process with the app UID.
    private fun isAllowedController(controller: MediaSession.ControllerInfo): Boolean =
        isAppController(controller) || controller.isTrusted

    private inner class SessionCallback : MediaSession.Callback {
        override fun onConnectAsync(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): ListenableFuture<MediaSession.ConnectionResult> {
            if (!isAllowedController(controller)) {
                return Futures.immediateFuture(MediaSession.ConnectionResult.reject())
            }
            val isApp = isAppController(controller)
            val sessionCommands = MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon()
            if (isApp) customActions.forEach { action -> sessionCommands.add(SessionCommand(action, Bundle.EMPTY)) }
            val playerCommands = MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS.buildUpon()
                .removeAll(Player.COMMAND_SET_MEDIA_ITEM, Player.COMMAND_RELEASE)
                .removeIf(Player.COMMAND_CHANGE_MEDIA_ITEMS, !isApp)
                .build()
            return Futures.immediateFuture(
                MediaSession.ConnectionResult.AcceptedResultBuilder(session, controller)
                    .setAvailableSessionCommands(sessionCommands.build())
                    .setAvailablePlayerCommands(playerCommands)
                    .build(),
            )
        }

        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: List<MediaItem>,
        ): ListenableFuture<List<MediaItem>> = Futures.immediateFailedFuture(UnsupportedOperationException())

        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: Bundle,
        ): ListenableFuture<SessionResult> {
            val result = if (isAppController(controller)) {
                handleCustomCommand(customCommand.customAction, args)
            } else {
                SessionError.ERROR_PERMISSION_DENIED
            }
            return Futures.immediateFuture(SessionResult(result))
        }
    }

    private fun handleCustomCommand(action: String, args: Bundle): Int {
        when (action) {
            PLAY_AUDIO_ACTION, PLAY_QUEUE_AUDIO_ACTION -> {
                val id = args.getString(EXTRA_AUDIO_ID)?.takeIf(String::isNotBlank)
                    ?: return SessionResult.RESULT_ERROR_BAD_VALUE
                if (action == PLAY_AUDIO_ACTION) engine.selectAudio(id)
                else if (!engine.selectQueuedAudio(id)) return SessionResult.RESULT_ERROR_BAD_VALUE
            }
            SET_PLAYBACK_MODE_ACTION -> {
                val mode = PlaybackMode.entries.firstOrNull { it.name == args.getString(EXTRA_PLAYBACK_MODE) }
                    ?: return SessionResult.RESULT_ERROR_BAD_VALUE
                engine.setMode(mode)
            }
            SET_SLEEP_TIMER_ACTION -> {
                val endMode = args.getString(EXTRA_SLEEP_TIMER_END)
                if (endMode == null) {
                    val minutes = args.getInt(EXTRA_SLEEP_TIMER_MINUTES, 0)
                    if (sleepTimerDurationMs(minutes) == null) return SessionResult.RESULT_ERROR_BAD_VALUE
                    if (!sleepTimer.startCountdown(minutes)) return SessionResult.RESULT_ERROR_IO
                } else {
                    val mode = when (endMode) {
                        SLEEP_TIMER_END_CURRENT -> SleepTimerState.EndOfCurrent
                        SLEEP_TIMER_END_QUEUE -> SleepTimerState.EndOfQueue
                        else -> return SessionResult.RESULT_ERROR_BAD_VALUE
                    }
                    if (engine.snapshot.current == null) return SessionResult.RESULT_ERROR_BAD_VALUE
                    if (!sleepTimer.setEndMode(mode)) return SessionResult.RESULT_ERROR_IO
                }
            }
            CANCEL_SLEEP_TIMER_ACTION -> {
                if (!sleepTimer.cancel()) return SessionResult.RESULT_ERROR_IO
            }
            CLEAR_PLAYBACK_NOTICE_ACTION -> engine.clearNotice()
            else -> return SessionResult.RESULT_ERROR_NOT_SUPPORTED
        }
        return SessionResult.RESULT_SUCCESS
    }
}
