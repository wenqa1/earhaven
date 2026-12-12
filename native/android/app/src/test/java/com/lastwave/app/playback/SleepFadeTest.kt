package com.lastwave.app.playback

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class SleepFadeTest {
    private val countdown = SleepTimer.Countdown(deadlineMs = 600_000L, durationMs = 600_000L)
    private val replacement = SleepTimer.Countdown(deadlineMs = 1_200_000L, durationMs = 600_000L)

    @Test
    fun `the curve is a linear ramp from full level to silence`() {
        assertThat(SleepFade.curve(0f)).isEqualTo(1f)
        assertThat(SleepFade.curve(0.25f)).isWithin(TOLERANCE).of(0.75f)
        assertThat(SleepFade.curve(0.5f)).isWithin(TOLERANCE).of(0.5f)
        assertThat(SleepFade.curve(0.75f)).isWithin(TOLERANCE).of(0.25f)
        assertThat(SleepFade.curve(1f)).isEqualTo(0f)
        // Never overshoots the 0..1 range, whichever side the input lands on.
        assertThat(SleepFade.curve(-0.5f)).isEqualTo(1f)
        assertThat(SleepFade.curve(1.5f)).isEqualTo(0f)
    }

    @Test
    fun `gain stays at unity until the fade window opens and is silent at the deadline`() {
        assertThat(SleepFade.gainFor(60_000L)).isEqualTo(1f)
        assertThat(SleepFade.gainFor(SleepFade.DEFAULT_FADE_OUT_MS)).isEqualTo(1f)
        assertThat(SleepFade.gainFor(SleepFade.DEFAULT_FADE_OUT_MS - 1L)).isWithin(TOLERANCE).of(0.9999f)
        assertThat(SleepFade.gainFor(9_000L)).isWithin(TOLERANCE).of(0.9f)
        assertThat(SleepFade.gainFor(5_000L)).isWithin(TOLERANCE).of(0.5f)
        assertThat(SleepFade.gainFor(1_000L)).isWithin(TOLERANCE).of(0.1f)
        assertThat(SleepFade.gainFor(0L)).isEqualTo(0f)
        // A tick that arrives after the deadline is silent, never negative.
        assertThat(SleepFade.gainFor(-250L)).isEqualTo(0f)
    }

    @Test
    fun `gain never rises as the deadline approaches`() {
        var previous = 1f
        for (remaining in 12_000L downTo 0L step 100L) {
            val gain = SleepFade.gainFor(remaining)
            assertThat(gain).isAtMost(previous)
            assertThat(gain).isAtLeast(0f)
            previous = gain
        }
        assertThat(previous).isEqualTo(0f)
    }

    @Test
    fun `a zero length window silences only when the countdown expires`() {
        assertThat(SleepFade.gainFor(1L, fadeOutMs = 0L)).isEqualTo(1f)
        assertThat(SleepFade.gainFor(0L, fadeOutMs = 0L)).isEqualTo(0f)
    }

    @Test
    fun `the fade window is injectable so tests and future settings can change it`() {
        val fade = SleepFadeController(fadeOutMs = 4_000L)
        assertThat(fade.onTick(4_000L)).isFalse()
        assertThat(fade.gain).isEqualTo(1f)
        assertThat(fade.onTick(2_000L)).isTrue()
        assertThat(fade.gain).isWithin(TOLERANCE).of(0.5f)
        assertThat(fade.onTick(0L)).isTrue()
        assertThat(fade.gain).isEqualTo(0f)
    }

    @Test
    fun `the controller only reports changes when the output level actually moves`() {
        val fade = SleepFadeController()
        assertThat(fade.gain).isEqualTo(1f)
        assertThat(fade.isFading).isFalse()
        assertThat(fade.onTick(60_000L)).isFalse()
        assertThat(fade.onTick(10_000L)).isFalse()
        assertThat(fade.onTick(5_000L)).isTrue()
        assertThat(fade.gain).isWithin(TOLERANCE).of(0.5f)
        assertThat(fade.isFading).isTrue()
        // Same remaining time: the player must not re-apply the same step.
        assertThat(fade.onTick(5_000L)).isFalse()
        assertThat(fade.onTick(0L)).isTrue()
        assertThat(fade.gain).isEqualTo(0f)
    }

    @Test
    fun `cancelling the countdown restores the pre-fade volume immediately`() {
        val fade = SleepFadeController()
        fade.onTick(2_000L)
        assertThat(fade.gain).isWithin(TOLERANCE).of(0.2f)

        assertThat(fade.onTimerChanged(countdown, null)).isTrue()
        assertThat(fade.gain).isEqualTo(1f)
        assertThat(fade.isFading).isFalse()
        // Nothing changed, so no volume write is needed.
        assertThat(fade.onTimerChanged(null, null)).isFalse()
    }

    @Test
    fun `switching to queue-end or replacing the countdown restores the volume`() {
        val fade = SleepFadeController()
        fade.onTick(4_000L)
        assertThat(fade.gain).isWithin(TOLERANCE).of(0.4f)
        assertThat(fade.onTimerChanged(countdown, SleepTimer.QueueEnd)).isTrue()
        assertThat(fade.gain).isEqualTo(1f)

        fade.onTick(4_000L)
        assertThat(fade.gain).isWithin(TOLERANCE).of(0.4f)
        assertThat(fade.onTimerChanged(countdown, replacement)).isTrue()
        assertThat(fade.gain).isEqualTo(1f)

        // Queue-end never fades; leaving it leaves unity untouched.
        assertThat(fade.onTimerChanged(SleepTimer.QueueEnd, null)).isFalse()
        assertThat(fade.gain).isEqualTo(1f)
    }

    @Test
    fun `switching to stop-after-track restores the volume and never fades`() {
        val fade = SleepFadeController()
        fade.onTick(3_000L)
        assertThat(fade.gain).isWithin(TOLERANCE).of(0.3f)

        assertThat(fade.onTimerChanged(countdown, SleepTimer.StopAfterTrack)).isTrue()
        assertThat(fade.gain).isEqualTo(1f)

        // Stop-after-track pauses at the item boundary; it has no fade window.
        assertThat(fade.onTimerChanged(SleepTimer.StopAfterTrack, null)).isFalse()
        assertThat(fade.gain).isEqualTo(1f)
    }

    @Test
    fun `audio focus ducking and the sleep fade multiply instead of overriding each other`() {
        assertThat(localPlaybackGain(0.8f, focusDucked = false, sleepFadeGain = 1f))
            .isWithin(TOLERANCE).of(0.8f)
        assertThat(localPlaybackGain(0.8f, focusDucked = true, sleepFadeGain = 1f))
            .isWithin(TOLERANCE).of(0.2f)
        assertThat(localPlaybackGain(0.8f, focusDucked = true, sleepFadeGain = 0.5f))
            .isWithin(TOLERANCE).of(0.1f)
        // A focus regain mid-fade drops only the duck; the fade keeps running.
        assertThat(localPlaybackGain(0.8f, focusDucked = false, sleepFadeGain = 0.5f))
            .isWithin(TOLERANCE).of(0.4f)
    }

    @Test
    fun `the sleep fade scales both crossfade decks and leaves the blend balanced`() {
        val fadeGain = 0.5f
        for (progress in listOf(0f, 0.25f, 0.5f, 0.75f, 1f)) {
            val base = localPlaybackGain(1f, focusDucked = false, sleepFadeGain = fadeGain)
            val incoming = CrossfadeCurve.incomingGain(progress) * base
            val outgoing = CrossfadeCurve.outgoingGain(progress) * base
            // Equal power still holds; the whole blend simply sits lower.
            assertThat(incoming * incoming + outgoing * outgoing)
                .isWithin(TOLERANCE).of(fadeGain * fadeGain)
        }
    }

    private companion object {
        const val TOLERANCE = 1e-5f
    }
}
