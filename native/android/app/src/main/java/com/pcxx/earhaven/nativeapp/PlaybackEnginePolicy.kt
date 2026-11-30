package com.pcxx.earhaven.nativeapp

import com.pcxx.earhaven.nativeapp.domain.PlaybackMode
import com.pcxx.earhaven.nativeapp.domain.SleepTimerState
import java.util.UUID

internal data class PlaybackLoad(
    val sessionId: String,
    val audioId: String?,
    val playWhenReady: Boolean,
    val sleepQueueRevision: Long?,
)

internal data class PlaybackIdentity(
    val sessionId: String,
    val audioId: String,
    val locationId: String,
    val sleepQueueRevision: Long? = null,
)

internal enum class EndAction { PAUSE, NEXT, REPEAT }

internal data class PlaybackEnd(
    val identity: PlaybackIdentity,
    val action: EndAction,
    val finishesTimer: Boolean,
    val continuesTimer: Boolean,
)

internal fun replacesPlaybackQueue(previousIds: List<String>, nextIds: List<String>): Boolean =
    previousIds.size != nextIds.size || previousIds.toSet() != nextIds.toSet()

/** Tracks which load, installed source and deferred end action are still current. */
internal class PlaybackEnginePolicy {
    var pending: PlaybackLoad? = null
        private set
    var active: PlaybackIdentity? = null
        private set
    var completed = false
        private set
    private var soughtToEnd = false
    private var allowContinuation = false
    private var continuation: PlaybackEnd? = null
    val continuing: Boolean get() = continuation != null

    fun begin(audioId: String?, playWhenReady: Boolean, sleepQueueRevision: Long? = null): PlaybackLoad {
        continuation = null
        return PlaybackLoad(UUID.randomUUID().toString(), audioId, playWhenReady, sleepQueueRevision).also { pending = it }
    }

    fun install(load: PlaybackLoad, audioId: String, locationId: String): PlaybackIdentity? {
        if (load != pending || load.audioId != null && load.audioId != audioId) return null
        pending = null
        completed = false
        soughtToEnd = false
        allowContinuation = load.playWhenReady
        return PlaybackIdentity(load.sessionId, audioId, locationId, load.sleepQueueRevision).also { active = it }
    }

    fun discard(load: PlaybackLoad): Boolean {
        if (load != pending) return false
        pending = null
        return true
    }

    fun play() {
        allowContinuation = true
    }

    fun interrupt() {
        allowContinuation = false
        pending = null
        continuation = null
    }

    fun seek(positionMs: Long, durationMs: Long) {
        continuation = null
        completed = false
        soughtToEnd = durationMs > 0L && positionMs >= durationMs
    }

    fun naturalEnd(
        identity: PlaybackIdentity,
        mode: PlaybackMode,
        hasNext: Boolean,
        timer: SleepTimerState = SleepTimerState.Off,
    ): PlaybackEnd? {
        if (identity != active || completed || soughtToEnd) return null
        completed = true
        val mayContinue = allowContinuation && pending == null
        val finishesTimer = mayContinue && (timer == SleepTimerState.EndOfCurrent ||
            timer == SleepTimerState.EndOfQueue && !hasNext)
        val action = when {
            !mayContinue || finishesTimer -> EndAction.PAUSE
            timer == SleepTimerState.EndOfQueue -> EndAction.NEXT
            mode == PlaybackMode.REPEAT_ONE -> EndAction.REPEAT
            mode == PlaybackMode.CONTINUOUS && hasNext -> EndAction.NEXT
            else -> EndAction.PAUSE
        }
        allowContinuation = false
        val continuesTimer = timer == SleepTimerState.EndOfQueue && action == EndAction.NEXT
        return PlaybackEnd(identity, action, finishesTimer, continuesTimer).also {
            if (action != EndAction.PAUSE) continuation = it
        }
    }

    fun claimContinuation(end: PlaybackEnd): Boolean {
        if (end !== continuation) return false
        continuation = null
        return true
    }
}
