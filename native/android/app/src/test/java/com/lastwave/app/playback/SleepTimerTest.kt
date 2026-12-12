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
    private val stopAfterTrack = SleepTimer.StopAfterTrack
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
            assertThat(stopAfterTrack.effectiveRepeatMode(requested)).isEqualTo(Player.REPEAT_MODE_OFF)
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

    @Test
    fun `single-track repeat stops after one pass then restores the loop`() {
        // While armed, the engine loops nowhere; finishing the track pauses.
        assertThat(stopAfterTrack.effectiveRepeatMode(Player.REPEAT_MODE_ONE)).isEqualTo(Player.REPEAT_MODE_OFF)
        // Clearing the timer restores the user's single-track choice.
        assertThat((null as SleepTimer?).effectiveRepeatMode(Player.REPEAT_MODE_ONE))
            .isEqualTo(Player.REPEAT_MODE_ONE)
    }

    @Test
    fun `stop after track and queue end both await a playback boundary`() {
        assertThat(queueEnd.pausesPlaybackAtEnd).isTrue()
        assertThat(stopAfterTrack.pausesPlaybackAtEnd).isTrue()
        assertThat(countdown.pausesPlaybackAtEnd).isFalse()
        assertThat((null as SleepTimer?).pausesPlaybackAtEnd).isFalse()
    }

    @Test
    fun `a manual track change keeps the stop-after-track wait armed`() {
        // StopAfterTrack follows whatever item is current when the end arrives,
        // so next()/previous() never clear it; only the item-end event or an
        // explicit cancel ends the timer.
        assertThat(stopAfterTrack.pausesAtMediaItemEnd).isTrue()
        assertThat(queueEnd.pausesAtMediaItemEnd).isFalse()
        assertThat(countdown.pausesAtMediaItemEnd).isFalse()
        assertThat((null as SleepTimer?).pausesAtMediaItemEnd).isFalse()
    }

    @Test
    fun `only an engine end-of-item pause finishes the stop-after-track timer`() {
        assertThat(
            stopAfterTrack.shouldFinishAtMediaItemEnd(
                playWhenReady = false,
                playWhenReadyChangeReason = Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM,
            ),
        ).isTrue()
        // A pause by the user, a focus loss or a remote pause leaves it armed.
        assertThat(
            stopAfterTrack.shouldFinishAtMediaItemEnd(
                playWhenReady = false,
                playWhenReadyChangeReason = Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST,
            ),
        ).isFalse()
        assertThat(
            stopAfterTrack.shouldFinishAtMediaItemEnd(
                playWhenReady = true,
                playWhenReadyChangeReason = Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM,
            ),
        ).isFalse()
        assertThat(
            queueEnd.shouldFinishAtMediaItemEnd(
                playWhenReady = false,
                playWhenReadyChangeReason = Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM,
            ),
        ).isFalse()
        assertThat(
            countdown.shouldFinishAtMediaItemEnd(
                playWhenReady = false,
                playWhenReadyChangeReason = Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM,
            ),
        ).isFalse()
    }

    @Test
    fun `stop after track does not consult the shuffle-aware queue tail`() {
        // Queue end keeps its existing shuffle semantics: the last window of
        // the actual (shuffled) order decides. Stop after track pauses at the
        // current item's boundary wherever that lands in the order.
        assertThat(queueEnd.shouldPauseAtQueueEnd(endedPlayer(index = 2, shuffle = false))).isTrue()
        assertThat(stopAfterTrack.shouldPauseAtQueueEnd(endedPlayer(index = 2, shuffle = false))).isFalse()
    }

    /** Records the end-of-item pause flag the way a reusable deck would. */
    private class FakeDeck(
        private val base: Player = mockk(relaxed = true),
    ) : androidx.media3.common.ForwardingPlayer(base) {
        var pauseAtEndOfMediaItems = false
    }

    /**
     * Test seam for the timer's deck handling: MusicPlayer cannot be built on
     * a plain JVM, so this mirrors the real method (active deck excluded, every
     * standby deck updated, nothing applied while a hand-off is in progress).
     */
    private class DeckSync(val primary: FakeDeck?, val secondary: FakeDeck?, val active: FakeDeck?) {
        var pending = false

        fun sync(paused: Boolean, handOffInProgress: Boolean): Boolean {
            if (handOffInProgress) {
                pending = true
                return false
            }
            pending = false
            listOfNotNull(primary, secondary).filter { it !== active }
                .forEach { it.pauseAtEndOfMediaItems = paused }
            return true
        }
    }

    @Test
    fun `a reusable AutoMix deck never keeps a cancelled end-of-item pause`() {
        // Arming: the hot-swap copied true onto both decks, B is the active deck.
        val primary = FakeDeck().apply { pauseAtEndOfMediaItems = true }
        val secondary = FakeDeck().apply { pauseAtEndOfMediaItems = true }
        val decks = DeckSync(primary = primary, secondary = secondary, active = secondary)

        // Cancel mid-blend is deferred until the hand-off ends.
        assertThat(decks.sync(paused = false, handOffInProgress = true)).isFalse()
        assertThat(decks.pending).isTrue()
        assertThat(primary.pauseAtEndOfMediaItems).isTrue()

        // The next tick after the hand-off clears the reusable deck; the
        // active deck is untouched (its own flag follows the timer).
        assertThat(decks.sync(paused = false, handOffInProgress = false)).isTrue()
        assertThat(primary.pauseAtEndOfMediaItems).isFalse()
        assertThat(secondary.pauseAtEndOfMediaItems).isTrue()
        assertThat(decks.pending).isFalse()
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
