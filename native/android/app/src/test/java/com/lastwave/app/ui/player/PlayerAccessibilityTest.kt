package com.lastwave.app.ui.player

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * #82: TalkBack labels for the transport button and the seek bar.
 */
class PlayerAccessibilityTest {

    private fun playPause(isBuffering: Boolean, isPlaying: Boolean) = playPauseContentDescription(
        isBuffering = isBuffering,
        isPlaying = isPlaying,
        bufferingLabel = "Loading",
        playLabel = "Play",
        pauseLabel = "Pause",
    )

    @Test
    fun bufferingWinsOverPlaybackState() {
        assertThat(playPause(isBuffering = true, isPlaying = true)).isEqualTo("Loading")
        assertThat(playPause(isBuffering = true, isPlaying = false)).isEqualTo("Loading")
    }

    @Test
    fun playingButtonReadsPause() {
        assertThat(playPause(isBuffering = false, isPlaying = true)).isEqualTo("Pause")
    }

    @Test
    fun pausedButtonReadsPlay() {
        assertThat(playPause(isBuffering = false, isPlaying = false)).isEqualTo("Play")
    }

    @Test
    fun seekStateSpellsOutBothTimes() {
        assertThat(seekStateTimes(elapsedMs = 42_000L, durationMs = 198_000L))
            .isEqualTo("0:42" to "3:18")
    }

    @Test
    fun seekStateClampsNegativeElapsed() {
        assertThat(seekStateTimes(elapsedMs = -5_000L, durationMs = 65_000L))
            .isEqualTo("0:00" to "1:05")
    }

    @Test
    fun unknownDurationHasNoTimes() {
        assertThat(seekStateTimes(elapsedMs = 12_000L, durationMs = 0L)).isNull()
        assertThat(seekStateTimes(elapsedMs = 12_000L, durationMs = -1L)).isNull()
    }
}