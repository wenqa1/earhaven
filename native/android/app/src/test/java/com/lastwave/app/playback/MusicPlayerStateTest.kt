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

    @Test
    fun `a state rebuild keeps a stop-after-track timer armed across UI recreation`() {
        // The timer lives in the player singleton, not the Composable: a
        // rebuilt player screen re-reads the flag from the same state flow.
        val armed = MusicPlayerState(sleepTimerStopAfterTrack = true)

        val rebuilt = MusicPlayerState().withSubsystemStateFrom(armed).withoutProgress()

        assertThat(rebuilt.sleepTimerStopAfterTrack).isTrue()
        assertThat(rebuilt.sleepTimerAtQueueEnd).isFalse()
        assertThat(rebuilt.sleepTimerRemainingMs).isNull()
        assertThat(rebuilt.sleepTimerDurationMs).isNull()
        assertThat(rebuilt.sleepTimerMode).isEqualTo(SleepTimerMode.STOP_AFTER_TRACK)
    }

    @Test
    fun `the state exposes exactly one armed timer mode`() {
        assertThat(MusicPlayerState().sleepTimerMode).isNull()
        assertThat(MusicPlayerState(sleepTimerRemainingMs = 1_000L).sleepTimerMode)
            .isEqualTo(SleepTimerMode.COUNTDOWN)
        assertThat(MusicPlayerState(sleepTimerAtQueueEnd = true).sleepTimerMode)
            .isEqualTo(SleepTimerMode.QUEUE_END)
        assertThat(MusicPlayerState(sleepTimerStopAfterTrack = true).sleepTimerMode)
            .isEqualTo(SleepTimerMode.STOP_AFTER_TRACK)
    }

    @Test
    fun `arming or clearing a timer republishes the media notification`() {
        val playing = MusicPlayerState(isPlaying = true, current = PlayableTrack(title = "Song", artist = "Artist"))

        assertThat(sameServiceState(playing, playing.copy(sleepTimerStopAfterTrack = true))).isFalse()
        assertThat(sameServiceState(playing, playing.copy(sleepTimerAtQueueEnd = true))).isFalse()
        assertThat(sameServiceState(playing, playing.copy(sleepTimerRemainingMs = 59_000L))).isFalse()
        assertThat(sameServiceState(playing.copy(sleepTimerStopAfterTrack = true), playing)).isFalse()
    }
}
