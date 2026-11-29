package com.pcxx.earhaven.nativeapp

internal fun isVerifiedPlaybackEnd(positionMs: Long, durationMs: Long): Boolean =
    durationMs > 0L && positionMs >= durationMs

internal enum class CheckpointPlaybackState { WAITING, READY, ENDED, FAILED }

internal class PlaybackCheckpointPolicy {
    private var latest: PlaybackCheckpoint? = null
    private var ended = false
    private var failed = false

    fun current(
        id: String?,
        positionMs: Long,
        durationMs: Long,
        queueIds: List<String>,
        state: CheckpointPlaybackState,
    ): PlaybackCheckpoint? {
        if (id == null || id !in queueIds) return null
        if (state == CheckpointPlaybackState.FAILED) {
            if (latest?.audioId == id) failed = true
            return null
        }
        if (state == CheckpointPlaybackState.WAITING) return null
        ended = state == CheckpointPlaybackState.ENDED
        failed = false
        return PlaybackCheckpoint(
            audioId = id,
            positionMs = if (ended) 0L else positionMs,
            durationMs = durationMs,
            queueIds = queueIds,
        ).also { latest = it }
    }

    fun departed(oldId: String, newId: String?, positionMs: Long, autoAdvanced: Boolean): PlaybackCheckpoint? {
        val previous = latest?.takeIf { it.audioId == oldId } ?: return null
        if (oldId == newId) return null
        latest = null
        if (failed) return null
        return previous.copy(positionMs = if (autoAdvanced || ended) 0L else positionMs, queueIds = null)
    }
}
