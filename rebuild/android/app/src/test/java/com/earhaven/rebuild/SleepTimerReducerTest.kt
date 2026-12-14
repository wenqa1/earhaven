package com.earhaven.rebuild

import org.junit.Assert.*
import org.junit.Test

class SleepTimerReducerTest {
    @Test fun elapsedDeadlinePausesOnceEvenWithoutIntermediateTicks() {
        val timer = checkNotNull(SleepTimerReducer.countdown(100_000, 1))
        assertEquals(160_000L, timer.deadlineMs)
        assertEquals(55_000L, SleepTimerReducer.remainingMs(timer, 105_000))
        assertFalse(SleepTimerReducer.observe(timer, 159_999).pause)
        val expired = SleepTimerReducer.observe(timer, 160_000)
        assertTrue(expired.pause)
        assertNull(expired.plan)
        assertFalse(SleepTimerReducer.observe(expired.plan, 320_000).pause)
        assertTrue(SleepTimerReducer.observe(timer, 220_000).pause)
    }

    @Test fun durationValidatesEndpointsAndOverflow() {
        assertNull(SleepTimerReducer.countdown(5, 0))
        assertNull(SleepTimerReducer.countdown(5, 181))
        assertNull(SleepTimerReducer.countdown(-1, 1))
        assertNull(SleepTimerReducer.countdown(Long.MAX_VALUE, 180))
        assertEquals(10_800_000L, SleepTimerReducer.remainingMs(checkNotNull(SleepTimerReducer.countdown(5, 180)), 5))
    }

    @Test fun replacementAndCancellationCannotUseThePreviousDeadline() {
        val first = checkNotNull(SleepTimerReducer.countdown(100_000, 1))
        val replacement = checkNotNull(SleepTimerReducer.countdown(125_000, 2))
        assertTrue(SleepTimerReducer.observe(first, 160_000).pause)
        assertFalse(SleepTimerReducer.observe(replacement, 160_000).pause)
        assertFalse(SleepTimerReducer.observe(null, 245_000, 8).pause)
    }

    @Test fun manualRetargetWaitsForTheNewTracksNaturalEnd() {
        val first = SleepTimerPlan.FinishTrack(17)
        val next = SleepTimerReducer.retarget(first, 18)
        assertFalse(SleepTimerReducer.observe(next, 2).pause)
        assertFalse(SleepTimerReducer.observe(next, 3, 17).pause)
        assertTrue(SleepTimerReducer.observe(next, 4, 18).pause)
        assertFalse(SleepTimerReducer.observe(null, 4, 18).pause)
    }

    @Test fun gateBlocksPreparedAndQueuedPlayUntilFreshIntentAfterExpiry() {
        var now = 0L
        val gate = SleepPlaybackGate { now }
        gate.setDeadline(100)
        val stale = gate.tokenForDeliberateStart()
        assertTrue(gate.permitsAudio())
        now = 100
        assertFalse(gate.permitsAudio())
        val beforeMainConsume = gate.tokenForDeliberateStart()
        gate.consumeDeadline(100)
        gate.permitDeliberateStart(stale)
        assertFalse(gate.permitsAudio())
        gate.permitDeliberateStart(beforeMainConsume)
        assertFalse(gate.permitsAudio())
        gate.permitDeliberateStart(gate.tokenForDeliberateStart())
        assertTrue(gate.permitsAudio())
    }

    @Test fun cancelBeforeExpiryDoesNotBlockButDoesNotReopenAnExpiredGate() {
        var now = 10L
        val gate = SleepPlaybackGate { now }
        gate.setDeadline(20)
        gate.setDeadline(null)
        now = 25
        assertTrue(gate.permitsAudio())
        gate.setDeadline(30)
        now = 30
        gate.consumeDeadline(30)
        gate.setDeadline(100)
        assertFalse(gate.permitsAudio())
        gate.setDeadline(null)
        assertFalse(gate.permitsAudio())
        gate.permitDeliberateStart(gate.tokenForDeliberateStart())
        assertTrue(gate.permitsAudio())
    }

    @Test fun customMinutesAcceptsLimitsAndFullwidth() {
        assertEquals(1, parseCustomSleepTimerMinutes("1"))
        assertEquals(180, parseCustomSleepTimerMinutes("180"))
        assertEquals(27, parseCustomSleepTimerMinutes("　２7\n"))
        assertEquals(7, parseCustomSleepTimerMinutes("007"))
    }

    @Test fun customMinutesRejectsInvalidAndOversizedInput() {
        listOf("", " ", "0", "181", "0001", "-1", "+1", "1.5", "1e2", "1 0", "٢", "1\n2",
            "1\u200B0", "1" + " ".repeat(64), "1" + "　".repeat(22)).forEach { input ->
            assertNull(parseCustomSleepTimerMinutes(input))
        }
    }
}
