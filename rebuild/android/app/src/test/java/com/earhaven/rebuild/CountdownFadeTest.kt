package com.earhaven.rebuild

import org.junit.Assert.*
import org.junit.Test

class CountdownFadeTest {
    @Test fun idleAndDistantTimersDoNotPoll() {
        val fade = CountdownFade()
        assertEquals(CountdownFade.Frame(1f, null), fade.sample(0, null))
        assertEquals(CountdownFade.Frame(1f, 50_000), fade.sample(0, 60_000))
        assertFalse(fade.isDue(49_999))
        assertTrue(fade.isDue(50_000))
        assertEquals(CountdownFade.Frame(1f, 100), fade.sample(50_000, 60_000))
        assertFalse(fade.isDue(50_099))
    }

    @Test fun linearWindowIsBoundedAndCatchesUpAfterSuspension() {
        val fade = CountdownFade()
        var previous = 1f
        for (ms in 50_000L..59_999L) {
            val frame = fade.sample(ms, 60_000)
            assertEquals((60_000L - ms) / 10_000f, frame.factor, .000001f)
            assertTrue(frame.factor in 0f..previous)
            assertEquals(minOf(100L, 60_000L - ms), checkNotNull(frame.delayMs))
            previous = frame.factor
        }
        assertTrue(fade.isDue(75_000))
        assertEquals(CountdownFade.Frame(0f, null), fade.sample(75_000, 60_000))
        assertFalse(fade.isDue(Long.MAX_VALUE))
    }

    @Test fun cancelOrReplaceRampsToUnityWithoutRestartingRecovery() {
        for (replacement in listOf(null, 120_000L)) {
            val fade = CountdownFade()
            assertEquals(.2f, fade.sample(58_000, 60_000).factor, .0001f)
            assertEquals(.2f, fade.sample(58_010, replacement).factor, .0001f)
            assertEquals(.6f, fade.sample(58_260, replacement).factor, .0001f)
            assertEquals(1L, fade.sample(58_509, replacement).delayMs)
            val end = fade.sample(58_510, replacement)
            assertEquals(1f, end.factor, 0f)
            assertEquals(replacement?.minus(68_510L), end.delayMs)
        }
    }

    @Test fun pauseDropsRecoveryAndNewSessionsUseCurrentDeadline() {
        val fade = CountdownFade()
        fade.sample(59_000, 60_000)
        fade.sample(59_010, null)
        fade.reset()
        assertFalse(fade.isDue(59_500))
        assertEquals(CountdownFade.Frame(1f, null), fade.sample(59_500, null))
        assertEquals(.05f, CountdownFade().sample(59_500, 60_000).factor, .0001f)
    }

    @Test fun consumedOrExpiredGateNeverRestoresUntilFreshPlay() {
        var now = 59_900L
        val gate = SleepPlaybackGate { now }
        val fade = CountdownFade()
        gate.setDeadline(60_000)
        val stale = gate.tokenForDeliberateStart()
        assertEquals(.01f, fade.sample(now, gate.gainDeadline).factor, .0001f)
        now = 60_010
        assertFalse(gate.permitsAudio())
        gate.consumeDeadline(60_000)
        gate.permitDeliberateStart(stale)
        assertEquals(CountdownFade.Frame(0f, null), fade.sample(now, gate.gainDeadline))
        assertEquals(CountdownFade.Frame(0f, null), fade.sample(now + 1_000, gate.gainDeadline))
        fade.reset()
        gate.permitDeliberateStart(gate.tokenForDeliberateStart())
        assertTrue(gate.permitsAudio())
        assertEquals(CountdownFade.Frame(1f, null), fade.sample(now, gate.gainDeadline))
    }

    @Test fun fadeMultipliesCurrentUserLevelAndNeverUnmutes() {
        val gain = ListeningGain(40)
        val fade = CountdownFade()
        fun output(now: Long, deadline: Long?): Float {
            var result = -1f
            gain.apply(active = true, permitted = true) { left, right ->
                assertEquals(left, right, 0f)
                result = left * fade.sample(now, deadline).factor
            }
            return result
        }
        assertEquals(.2f, output(55_000, 60_000), .0001f)
        gain.preview(.2f)
        assertEquals(.08f, output(56_000, 60_000), .0001f)
        assertEquals(.08f, output(56_000, null), .0001f)
        assertEquals(.2f, output(56_500, null), .0001f)
        assertEquals(20, gain.percent)
        gain.preview(0f)
        assertEquals(0f, output(58_000, 60_000), 0f)
        assertEquals(0f, output(58_000, null), 0f)
        assertEquals(0f, output(59_000, null), 0f)
    }
}
