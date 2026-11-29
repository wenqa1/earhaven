package com.pcxx.earhaven.nativeapp

import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionError
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

@UnstableApi
class PlaybackService : MediaSessionService() {
    private var exoPlayer: ExoPlayer? = null
    private var mediaSession: MediaSession? = null
    private var sleepTimer: SleepTimer? = null

    private val setSleepTimerCommand = SessionCommand(SET_SLEEP_TIMER_ACTION, Bundle.EMPTY)
    private val cancelSleepTimerCommand = SessionCommand(CANCEL_SLEEP_TIMER_ACTION, Bundle.EMPTY)

    override fun onCreate() {
        super.onCreate()
        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()
        val player = ExoPlayer.Builder(this)
            .setAudioAttributes(audioAttributes, true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()
        exoPlayer = player

        val serviceTimer = SleepTimer(
            preferences = getSharedPreferences(SleepTimer.PREFERENCES_NAME, Context.MODE_PRIVATE),
            handler = Handler(Looper.getMainLooper()),
            onTick = {},
            onFinished = { player.pause() },
        )
        sleepTimer = serviceTimer
        serviceTimer.restore()

        mediaSession = MediaSession.Builder(this, player)
            .setId("earhaven-player")
            .setCallback(object : MediaSession.Callback {
                override fun onConnectAsync(
                    session: MediaSession,
                    controller: MediaSession.ControllerInfo,
                ): ListenableFuture<MediaSession.ConnectionResult> {
                    val commands = MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon()
                    if (controller.packageName == packageName) {
                        commands.add(setSleepTimerCommand)
                        commands.add(cancelSleepTimerCommand)
                    }
                    return Futures.immediateFuture(
                        MediaSession.ConnectionResult.AcceptedResultBuilder(session, controller)
                            .setAvailableSessionCommands(commands.build())
                            .build(),
                    )
                }

                override fun onCustomCommand(
                    session: MediaSession,
                    controller: MediaSession.ControllerInfo,
                    customCommand: SessionCommand,
                    args: Bundle,
                ): ListenableFuture<SessionResult> {
                    if (controller.packageName != packageName) {
                        return Futures.immediateFuture(SessionResult(SessionError.ERROR_PERMISSION_DENIED))
                    }
                    val resultCode = when (customCommand.customAction) {
                        SET_SLEEP_TIMER_ACTION -> {
                            val durationMs = sleepTimerDurationMs(args.getInt(EXTRA_SLEEP_TIMER_MINUTES, 0))
                            if (durationMs == null) {
                                SessionResult.RESULT_ERROR_BAD_VALUE
                            } else {
                                sleepTimer?.start(durationMs)
                                SessionResult.RESULT_SUCCESS
                            }
                        }
                        CANCEL_SLEEP_TIMER_ACTION -> {
                            sleepTimer?.cancel()
                            SessionResult.RESULT_SUCCESS
                        }
                        else -> SessionResult.RESULT_ERROR_NOT_SUPPORTED
                    }
                    return Futures.immediateFuture(SessionResult(resultCode))
                }
            })
            .build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = mediaSession

    override fun onDestroy() {
        sleepTimer?.close()
        sleepTimer = null
        mediaSession?.release()
        mediaSession = null
        exoPlayer?.release()
        exoPlayer = null
        super.onDestroy()
    }
}
