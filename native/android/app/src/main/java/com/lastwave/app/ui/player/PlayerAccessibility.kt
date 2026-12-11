package com.lastwave.app.ui.player

/**
 * TalkBack text for the main play/pause button (#82 P1-1, P2-1).
 *
 * The visible label already follows playback, but the icon used to carry the
 * fixed "Play or pause" name, and the buffering branch had no name at all.
 * Kept free of Compose so the state mapping is unit-testable.
 */
internal fun playPauseContentDescription(
    isBuffering: Boolean,
    isPlaying: Boolean,
    bufferingLabel: String,
    playLabel: String,
    pauseLabel: String,
): String = when {
    isBuffering -> bufferingLabel
    isPlaying -> pauseLabel
    else -> playLabel
}

/**
 * Elapsed / total pair for a seek bar's state line (#82 P2-7), or null when the
 * duration is unknown and the bar must say so instead of showing times.
 */
internal fun seekStateTimes(elapsedMs: Long, durationMs: Long): Pair<String, String>? =
    if (durationMs > 0L) formatTime(elapsedMs.coerceAtLeast(0L)) to formatTime(durationMs) else null
