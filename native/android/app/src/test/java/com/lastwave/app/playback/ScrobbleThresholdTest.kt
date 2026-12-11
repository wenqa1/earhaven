package com.lastwave.app.playback

import com.lastwave.app.data.local.ScrobblerSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class ScrobbleThresholdTest {
    private fun settings(percent: Int) = ScrobblerSettings(scrobblePercent = percent)

    @Test
    fun thresholdUsesConfiguredPercentOfTrack() {
        // 4-minute song at the default 50%: the review's 35-second skip must not qualify.
        assertEquals(120_000L, scrobbleThresholdMs(240_000L, settings(50)))
        assertEquals(132_000L, scrobbleThresholdMs(240_000L, settings(55)))
    }

    @Test
    fun thresholdFallsBackAndIsClamped() {
        // Unknown duration falls back to 3 minutes.
        assertEquals(90_000L, scrobbleThresholdMs(0L, settings(50)))
        assertEquals(162_000L, scrobbleThresholdMs(0L, settings(90)))
        // Never below 30s...
        assertEquals(30_000L, scrobbleThresholdMs(20_000L, settings(50)))
        // ...and never above 4 minutes.
        assertEquals(240_000L, scrobbleThresholdMs(20 * 60_000L, settings(90)))
        // Out-of-range percentages fall back to 50.
        assertEquals(120_000L, scrobbleThresholdMs(240_000L, settings(100)))
    }

    @Test
    fun queuedListenMatchesOnlyItsOwnPlay() {
        val queued = ScrobbleListen("artist", "track", "album", 1_700_000_000L)
        // The detector's retry of the same play is the queued listen: no resubmit.
        assertEquals(queued, ScrobbleListen("artist", "track", "album", 1_700_000_000L))
        // A replay of the same track is a different listen and may be submitted.
        assertNotEquals(queued, ScrobbleListen("artist", "track", "album", 1_700_000_100L))
    }
}
