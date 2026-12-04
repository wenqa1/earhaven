package com.lastwave.app.playback

import androidx.annotation.OptIn
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import com.google.common.truth.Truth.assertThat
import io.mockk.every
import io.mockk.mockk
import org.junit.Test

@OptIn(UnstableApi::class)
class SleepTimerTest {
    private val queueEnd = SleepTimer.QueueEnd
    private val countdown = SleepTimer.Countdown(deadlineMs = 61_000L, durationMs = 60_000L)

    @Test
    fun `countdown uses the elapsed deadline and never shows negative time`() {
        assertThat(countdown.remainingMs(1_000L)).isEqualTo(60_000L)
        assertThat(countdown.remainingMs(60_000L)).isEqualTo(1_000L)
        assertThat(countdown.remainingMs(61_000L)).isEqualTo(0L)
        assertThat(countdown.remainingMs(62_000L)).isEqualTo(0L)
    }

    @Test
    fun `repeat resumes after cancellation or switching to a countdown`() {
        val requestedModes = listOf(Player.REPEAT_MODE_ALL, Player.REPEAT_MODE_ONE)
        for (requested in requestedModes) {
            assertThat(queueEnd.effectiveRepeatMode(requested)).isEqualTo(Player.REPEAT_MODE_OFF)
            assertThat(countdown.effectiveRepeatMode(requested)).isEqualTo(requested)
            assertThat(null.effectiveRepeatMode(requested)).isEqualTo(requested)
        }
    }

    @Test
    fun `shuffled last item wins over the physical last index`() {
        assertThat(queueEnd.shouldPauseAtQueueEnd(endedPlayer(index = 2, shuffle = true))).isFalse()
        assertThat(queueEnd.shouldPauseAtQueueEnd(endedPlayer(index = 1, shuffle = true))).isTrue()
        assertThat(queueEnd.shouldPauseAtQueueEnd(endedPlayer(index = 2, shuffle = false))).isTrue()
    }

    @Test
    fun `an exhausted retry skips failed successors without replaying earlier songs`() {
        val actualShuffleOrder = listOf(2, 0, 3, 1)
        assertThat(queueEndSuccessor(actualShuffleOrder, failedIndex = 0) { it != 3 }).isEqualTo(1)
        assertThat(queueEndSuccessor(actualShuffleOrder, failedIndex = 1) { true }).isNull()
        assertThat(queueEndSuccessor(0..3, failedIndex = 2) { true }).isEqualTo(3)
        assertThat(queueEndSuccessor(0..3, failedIndex = 2) { it < 2 }).isNull()
    }

    @Test
    fun `only an active queue timer can consume an end callback`() {
        val atEnd = endedPlayer(index = 2)
        assertThat(countdown.shouldPauseAtQueueEnd(atEnd)).isFalse()
        assertThat(null.shouldPauseAtQueueEnd(atEnd)).isFalse()
        every { atEnd.playWhenReady } returns false
        assertThat(queueEnd.shouldPauseAtQueueEnd(atEnd)).isFalse()
        every { atEnd.playWhenReady } returns true
        every { atEnd.playbackState } returns Player.STATE_READY
        assertThat(queueEnd.shouldPauseAtQueueEnd(atEnd)).isFalse()
    }

    private fun endedPlayer(index: Int, shuffle: Boolean = false): Player {
        val timeline = mockk<Timeline>()
        every { timeline.getLastWindowIndex(false) } returns 2
        every { timeline.getLastWindowIndex(true) } returns 1 // 0, 2, 1
        return mockk {
            every { playWhenReady } returns true
            every { playbackState } returns Player.STATE_ENDED
            every { playerError } returns null
            every { currentTimeline } returns timeline
            every { currentMediaItemIndex } returns index
            every { shuffleModeEnabled } returns shuffle
        }
    }
}
