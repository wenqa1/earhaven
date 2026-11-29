package com.pcxx.earhaven.nativeapp

import com.pcxx.earhaven.nativeapp.domain.PlaybackMode
import java.util.UUID

internal data class PlaybackLoad(val sessionId: String, val audioId: String?, val playWhenReady: Boolean)

internal data class PlaybackIdentity(val sessionId: String, val audioId: String, val locationId: String)

internal enum class EndAction { PAUSE, NEXT, REPEAT }

internal data class PlaybackEnd(val identity: PlaybackIdentity, val action: EndAction)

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

    fun begin(audioId: String?, playWhenReady: Boolean): PlaybackLoad {
        continuation = null
        return PlaybackLoad(UUID.randomUUID().toString(), audioId, playWhenReady).also { pending = it }
    }

    fun install(load: PlaybackLoad, audioId: String, locationId: String): PlaybackIdentity? {
        if (load != pending || load.audioId != null && load.audioId != audioId) return null
        pending = null
        completed = false
        soughtToEnd = false
        allowContinuation = load.playWhenReady
        return PlaybackIdentity(load.sessionId, audioId, locationId).also { active = it }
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

    fun naturalEnd(identity: PlaybackIdentity, mode: PlaybackMode, hasNext: Boolean): PlaybackEnd? {
        if (identity != active || completed || soughtToEnd) return null
        completed = true
        val action = when {
            !allowContinuation || pending != null -> EndAction.PAUSE
            mode == PlaybackMode.REPEAT_ONE -> EndAction.REPEAT
            mode == PlaybackMode.CONTINUOUS && hasNext -> EndAction.NEXT
            else -> EndAction.PAUSE
        }
        allowContinuation = false
        return PlaybackEnd(identity, action).also { if (action != EndAction.PAUSE) continuation = it }
    }

    fun claimContinuation(end: PlaybackEnd): Boolean {
        if (end !== continuation) return false
        continuation = null
        return true
    }
}
