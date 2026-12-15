package com.earhaven.rebuild

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ListeningGainTest {
    private fun stereo(gain: ListeningGain, permitted: Boolean = true): Pair<Float, Float> {
        val writes = mutableListOf<Pair<Float, Float>>()
        gain.apply(active = true, permitted = permitted) { left, right -> writes += left to right }
        return writes.single()
    }

    @Test fun firstInstallKeepsOriginalLevelButCorruptPreferencesFailQuietly() {
        assertEquals(1f to 1f, stereo(ListeningGain()))
        for (stored in listOf(Int.MIN_VALUE, -1, 101, Int.MAX_VALUE)) {
            assertEquals(0f to 0f, stereo(ListeningGain(stored)))
        }
    }

    @Test fun allPercentagesRoundTripInStereoWithoutBoost() {
        val gain = ListeningGain()
        for (p in 0..100) {
            val fraction = p / 100f
            assertTrue(gain.preview(fraction))
            assertEquals(p, gain.percent)
            assertEquals(fraction to fraction, stereo(gain))
            assertEquals(stereo(gain), stereo(ListeningGain(gain.percent)))
        }
    }

    @Test fun invalidAndDuplicateGesturesDoNotChangeOutput() {
        val gain = ListeningGain(24)
        for (value in listOf(-1f, 1.01f, Float.NaN, Float.NEGATIVE_INFINITY, Float.POSITIVE_INFINITY, .241f)) {
            assertFalse(gain.preview(value))
        }
        assertEquals(.24f to .24f, stereo(gain))
        assertTrue(gain.preview(.246f))
        assertEquals(25, gain.percent)
    }

    @Test fun preparingPausedAndFocusLostProduceNoPlayerWrites() {
        val gain = ListeningGain()
        gain.preview(.32f)
        gain.apply(active = false, permitted = true) { _, _ -> error("inactive player touched") }
        gain.apply(active = false, permitted = false) { _, _ -> error("inactive player touched") }
        assertEquals(.32f to .32f, stereo(gain))
    }

    @Test fun pendingWritesUseLatestLevelAndCannotOverrideSleep() {
        val gain = ListeningGain(70)
        val delayedWrite = { stereo(gain) }
        gain.preview(0f)
        assertEquals(0f to 0f, delayedWrite())
        gain.preview(.42f)
        assertEquals(0f to 0f, stereo(gain, permitted = false))
        assertEquals(42, gain.percent)
        assertEquals(.42f to .42f, delayedWrite())
    }
}
