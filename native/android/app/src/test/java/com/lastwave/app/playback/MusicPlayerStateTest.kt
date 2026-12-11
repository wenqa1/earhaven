package com.lastwave.app.playback

import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertSame
import org.junit.Test

class MusicPlayerStateTest {
    @Test
    fun `a state rebuild keeps the quality switch indicator`() {
        val switch = QualitySwitch(upgrade = true, tier = AudioQualityTier.LOSSLESS)
        val live = MusicPlayerState(qualitySwitch = switch)

        assertSame(switch, MusicPlayerState().withSubsystemStateFrom(live).qualitySwitch)
    }

    @Test
    fun `a state rebuild preserves the countdown or queue end selection`() {
        val countdown = MusicPlayerState(sleepTimerRemainingMs = 59_900L, sleepTimerDurationMs = 60_000L)
        val queueEnd = MusicPlayerState(sleepTimerAtQueueEnd = true)

        val rebuiltCountdown = MusicPlayerState().withSubsystemStateFrom(countdown).withoutProgress()
        assertThat(rebuiltCountdown.sleepTimerRemainingMs).isEqualTo(59_000L)
        assertThat(rebuiltCountdown.sleepTimerDurationMs).isEqualTo(60_000L)
        assertThat(rebuiltCountdown.sleepTimerAtQueueEnd).isFalse()

        val rebuiltQueueEnd = rebuiltCountdown.withSubsystemStateFrom(queueEnd)
        assertThat(rebuiltQueueEnd.sleepTimerRemainingMs).isNull()
        assertThat(rebuiltQueueEnd.sleepTimerDurationMs).isNull()
        assertThat(rebuiltQueueEnd.sleepTimerAtQueueEnd).isTrue()
    }

    @Test
    fun `play next inserts directly after the current track`() {
        assertThat(queueInsertIndexAfter(currentIndex = 0, queueSize = 3)).isEqualTo(1)
        assertThat(queueInsertIndexAfter(currentIndex = 1, queueSize = 3)).isEqualTo(2)
        assertThat(queueInsertIndexAfter(currentIndex = 2, queueSize = 3)).isEqualTo(3)
        assertThat(queueInsertIndexAfter(currentIndex = -1, queueSize = 0)).isEqualTo(0)
        assertThat(queueInsertIndexAfter(currentIndex = 4, queueSize = 3)).isEqualTo(3)
    }
}
