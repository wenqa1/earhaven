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
}

internal fun SleepTimer?.effectiveRepeatMode(requestedMode: Int): Int =
    if (this == SleepTimer.QueueEnd) Player.REPEAT_MODE_OFF else requestedMode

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
