package com.pcxx.earhaven.nativeapp

import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionError
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import java.util.concurrent.Executors
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

@UnstableApi
@AndroidEntryPoint
class PlaybackService : MediaSessionService() {
    @Inject internal lateinit var libraryStore: LibraryStore

    private var exoPlayer: ExoPlayer? = null
    private var mediaSession: MediaSession? = null
    private var sleepTimer: SleepTimer? = null
    private var playbackCheckpoints: ServicePlaybackCheckpoints? = null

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
        playbackCheckpoints = ServicePlaybackCheckpoints(player, libraryStore)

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
        playbackCheckpoints?.close()
        playbackCheckpoints = null
        mediaSession?.release()
        mediaSession = null
        exoPlayer?.release()
        exoPlayer = null
        super.onDestroy()
    }
}

// Retain submission order across service instances, including the last checkpoint at shutdown.
private val playbackCheckpointWrites = Executors.newSingleThreadExecutor()
private val checkpointSaveFailure = MutableStateFlow(false)
internal val playbackCheckpointSaveFailed = checkpointSaveFailure.asStateFlow()

internal fun awaitPlaybackCheckpointWrites() {
    playbackCheckpointWrites.submit {}.get()
}

@UnstableApi
private class ServicePlaybackCheckpoints(
    private val player: Player,
    private val store: LibraryStore,
) : Player.Listener {
    private val handler = Handler(player.applicationLooper)
    private val policy = PlaybackCheckpointPolicy()
    private var queueIds = emptyList<String>()
    private var latestCheckpoint: PlaybackCheckpoint? = null
    private var currentWriteRevision = 0L
    private var closed = false
    private val retry = Runnable { saveCurrent(retrying = true) }
    // These two values belong to the checkpoint executor.
    private var savedCurrent: PlaybackCheckpoint? = null
    private var savedQueue: List<String>? = null
    private val ticker = Runnable {
        saveCurrent()
        scheduleTick()
    }

    init {
        player.addListener(this)
    }

    override fun onPositionDiscontinuity(
        oldPosition: Player.PositionInfo,
        newPosition: Player.PositionInfo,
        reason: Int,
    ) {
        val oldId = oldPosition.mediaItem?.mediaId ?: return
        val previous = policy.departed(
            oldId,
            newPosition.mediaItem?.mediaId,
            oldPosition.positionMs,
            reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION,
        ) ?: return
        latestCheckpoint = latestCheckpoint?.let { current ->
            if (current.audioId == previous.audioId) current.copy(positionMs = previous.positionMs) else current
        }
        playbackCheckpointWrites.execute {
            try {
                if (store.save(previous, updateCurrent = false) && savedCurrent?.audioId == previous.audioId) {
                    savedCurrent = null
                }
            } catch (_: Exception) {
                Log.w("EarHaven", "Unable to save the previous track's progress")
            }
        }
    }

    override fun onEvents(player: Player, events: Player.Events) {
        if (events.contains(Player.EVENT_TIMELINE_CHANGED)) {
            queueIds = (0 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId }
        }
        // Replacement, seek and transition callbacks in a batch have settled by onEvents.
        val checkpointChanged = events.containsAny(
            Player.EVENT_TIMELINE_CHANGED,
            Player.EVENT_MEDIA_ITEM_TRANSITION,
            Player.EVENT_POSITION_DISCONTINUITY,
            Player.EVENT_PLAYBACK_STATE_CHANGED,
            Player.EVENT_PLAY_WHEN_READY_CHANGED,
            Player.EVENT_IS_PLAYING_CHANGED,
            Player.EVENT_PLAYER_ERROR,
        )
        if (checkpointChanged) {
            saveCurrent()
            scheduleTick()
        }
    }

    private fun scheduleTick() {
        handler.removeCallbacks(ticker)
        if (player.isPlaying) handler.postDelayed(ticker, 5_000L)
    }

    private fun saveCurrent(retrying: Boolean = false) {
        val currentId = player.currentMediaItem?.mediaId
        val position = player.currentPosition.coerceAtLeast(0L)
        val duration = player.duration.coerceAtLeast(0L)
        val state = when {
            player.playerError != null -> CheckpointPlaybackState.FAILED
            player.playbackState == Player.STATE_READY -> CheckpointPlaybackState.READY
            player.playbackState == Player.STATE_ENDED && isVerifiedPlaybackEnd(position, duration) ->
                CheckpointPlaybackState.ENDED
            else -> CheckpointPlaybackState.WAITING
        }
        val candidate = policy.current(currentId, position, duration, queueIds, state)
        if (candidate != null) latestCheckpoint = candidate
        val finalWrite = closed
        val checkpoint = candidate ?: latestCheckpoint?.takeIf { retrying || finalWrite } ?: return
        handler.removeCallbacks(retry)
        val revision = ++currentWriteRevision
        playbackCheckpointWrites.execute {
            // A terminal attempt stays on the writer so the next session reads after both tries.
            repeat(if (finalWrite) 2 else 1) {
                try {
                    writeCurrent(checkpoint)
                    return@execute
                } catch (_: Exception) {
                    Log.w("EarHaven", "Unable to save playback progress")
                }
            }
            if (finalWrite) {
                checkpointSaveFailure.value = true
            } else {
                handler.post {
                    if (closed || revision != currentWriteRevision) return@post
                    if (retrying) checkpointSaveFailure.value = true
                    else handler.postDelayed(retry, 250L)
                }
            }
        }
    }

    private fun writeCurrent(checkpoint: PlaybackCheckpoint) {
        if (checkpoint == savedCurrent) {
            checkpointSaveFailure.value = false
            return
        }
        val queueToSave = checkpoint.queueIds.takeUnless { it == savedQueue }
        if (store.save(checkpoint.copy(queueIds = queueToSave))) {
            savedCurrent = checkpoint
            savedQueue = checkpoint.queueIds
            checkpointSaveFailure.value = false
        }
    }

    fun close() {
        closed = true
        handler.removeCallbacks(ticker)
        handler.removeCallbacks(retry)
        player.removeListener(this)
        saveCurrent()
    }
}
