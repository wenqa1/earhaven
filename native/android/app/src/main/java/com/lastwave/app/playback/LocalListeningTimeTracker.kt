package com.lastwave.app.playback

internal data class LocalListeningTime(
    val listenedMs: Long = 0L,
    val mediaAdvancedMs: Long = 0L,
) {
    fun coversTrack(durationMs: Long): Boolean =
        durationMs <= 0L || mediaAdvancedMs >= durationMs - minOf(durationMs / 20L, 1_000L)
}

internal class LocalListeningTimeTracker {
    private var trackKey: String? = null
    private var lastPositionMs = 0L
    private var lastSampleElapsedMs = 0L
    private var wasPlaying = false
    private var listenedMs = 0L
    private var mediaAdvancedMs = 0L

    fun sample(
        currentTrackKey: String?,
        positionMs: Long,
        isPlaying: Boolean,
        elapsedRealtimeMs: Long,
        playbackSpeed: Float = 1f,
        discontinuity: Boolean = false,
    ) {
        if (currentTrackKey.isNullOrBlank()) {
            reset()
            return
        }

        if (trackKey != currentTrackKey) {
            reset()
            trackKey = currentTrackKey
            lastPositionMs = positionMs
            lastSampleElapsedMs = elapsedRealtimeMs
            wasPlaying = isPlaying
            return
        }

        val elapsedMs = elapsedRealtimeMs - lastSampleElapsedMs
        val mediaDeltaMs = positionMs - lastPositionMs
        val speed = playbackSpeed.takeIf { it.isFinite() && it > 0f }?.coerceIn(MIN_SPEED, MAX_SPEED) ?: 1f
        val maximumMediaDeltaMs = (elapsedMs * speed * MAX_PROGRESS_RATE).toLong() + POSITION_JITTER_MS
        if (!discontinuity && wasPlaying && elapsedMs in 1..MAX_SAMPLE_GAP_MS &&
            mediaDeltaMs in 1..maximumMediaDeltaMs
        ) {
            listenedMs += elapsedMs
            mediaAdvancedMs += mediaDeltaMs
        }
        lastPositionMs = positionMs
        lastSampleElapsedMs = elapsedRealtimeMs
        wasPlaying = isPlaying
    }

    fun finish(completedTrackKey: String): LocalListeningTime {
        val duration = if (trackKey == completedTrackKey) {
            LocalListeningTime(listenedMs, mediaAdvancedMs)
        } else {
            LocalListeningTime()
        }
        reset()
        return duration
    }

    private fun reset() {
        trackKey = null
        lastPositionMs = 0L
        lastSampleElapsedMs = 0L
        wasPlaying = false
        listenedMs = 0L
        mediaAdvancedMs = 0L
    }

    private companion object {
        const val MAX_SAMPLE_GAP_MS = 2_000L
        const val POSITION_JITTER_MS = 150L
        const val MAX_PROGRESS_RATE = 1.35f
        const val MIN_SPEED = 0.25f
        const val MAX_SPEED = 3f
    }
}
