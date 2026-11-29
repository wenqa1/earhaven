package com.pcxx.earhaven.nativeapp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SleepTimerTest {
    @Test
    fun acceptsOnlySupportedDurations() {
        assertEquals(900_000L, sleepTimerDurationMs(15))
        assertEquals(1_800_000L, sleepTimerDurationMs(30))
        assertEquals(3_600_000L, sleepTimerDurationMs(60))
        assertNull(sleepTimerDurationMs(0))
        assertNull(sleepTimerDurationMs(1))
        assertNull(sleepTimerDurationMs(120))
    }
}
