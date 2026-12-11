package com.lastwave.app.playback

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi

internal val SLEEP_TIMER_PRESET_MINUTES = listOf(10, 15, 20, 30, 60)

internal sealed interface SleepTimer {
    data class Countdown(val deadlineMs: Long, val durationMs: Long) : SleepTimer {
        fun remainingMs(nowMs: Long) = (deadlineMs - nowMs).coerceAtLeast(0L)
    }

    data object QueueEnd : SleepTimer

    /**
     * Pauses when the track that is current at that moment reaches its end.
     * The timer is bound to "whatever is playing now", not to the item that
     * was playing when the option was chosen: a manual next/previous keeps
     * the timer armed and the newly selected track becomes the one to
     * finish. Only the playback-end event or an explicit cancel clears it.
     */
    data object StopAfterTrack : SleepTimer
}

/** The UI-facing mode derived from [MusicPlayerState]'s timer fields. */
internal enum class SleepTimerMode { COUNTDOWN, QUEUE_END, STOP_AFTER_TRACK }

/** Modes that pin the engine to repeat-off and end playback at a boundary. */
internal val SleepTimer?.pausesPlaybackAtEnd: Boolean
    get() = this == SleepTimer.QueueEnd || this == SleepTimer.StopAfterTrack

internal fun SleepTimer?.effectiveRepeatMode(requestedMode: Int): Int =
    if (pausesPlaybackAtEnd) Player.REPEAT_MODE_OFF else requestedMode

/** Only this mode asks the engine to pause at every media-item boundary. */
internal val SleepTimer?.pausesAtMediaItemEnd: Boolean
    get() = this == SleepTimer.StopAfterTrack

/**
 * True for the engine's own end-of-window pause (Media3
 * `pauseAtEndOfMediaItems`). User pauses and focus losses must leave the
 * timer armed, so only [Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM]
 * finishes it.
 */
internal fun SleepTimer?.shouldFinishAtMediaItemEnd(
    playWhenReady: Boolean,
    playWhenReadyChangeReason: Int,
): Boolean = this == SleepTimer.StopAfterTrack && !playWhenReady &&
    playWhenReadyChangeReason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM

internal fun queueEndSuccessor(
    order: Iterable<Int>,
    failedIndex: Int,
    isPlayable: (Int) -> Boolean,
): Int? = order.asSequence()
    .dropWhile { it != failedIndex }
    .drop(1)
    .firstOrNull(isPlayable)

@OptIn(UnstableApi::class)
internal fun SleepTimer?.shouldPauseAtQueueEnd(player: Player): Boolean {
    if (this != SleepTimer.QueueEnd || !player.playWhenReady ||
        player.playbackState != Player.STATE_ENDED || player.playerError != null
    ) return false
    val timeline = player.currentTimeline
    val index = player.currentMediaItemIndex
    return index != C.INDEX_UNSET && index == timeline.getLastWindowIndex(player.shuffleModeEnabled)
}
