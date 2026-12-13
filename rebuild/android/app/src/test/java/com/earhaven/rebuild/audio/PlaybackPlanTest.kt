package com.earhaven.rebuild.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackPlanTest {
    @Test fun autoplayWaitsForReadinessAndCanBeCancelledByLifecycle() {
        val plan = PlaybackPlan()
        assertFalse(plan.isPlaying)
        plan.pause()
        plan.pause()
        plan.prepared(900)
        assertFalse(plan.isPlaying)
        plan.toggle()
        assertTrue(plan.isPlaying)
    }

    @Test fun toggleDuringPreparationCancelsAutoplay() {
        val plan = PlaybackPlan()
        plan.toggle()
        plan.prepared(800)
        assertFalse(plan.isPlaying)
    }

    @Test fun lastPendingSeekWinsAndIsClampedOnPrepare() {
        val plan = PlaybackPlan()
        plan.seek(10)
        plan.seek(Long.MAX_VALUE)
        plan.prepared(50)
        assertEquals(50L, plan.positionMs)
        plan.seek(Long.MIN_VALUE)
        assertEquals(0L, plan.positionMs)
        plan.progress(72)
        assertEquals(50L, plan.positionMs)
    }

    @Test fun unknownDurationStillReportsProgressButRejectsSeeking() {
        val plan = PlaybackPlan()
        plan.seek(400)
        plan.prepared(-1)
        assertEquals(0L, plan.durationMs)
        assertEquals(0L, plan.positionMs)
        plan.progress(850)
        plan.seek(500)
        assertEquals(850L, plan.positionMs)
        plan.progress(-1)
        assertEquals(0L, plan.positionMs)
    }

    @Test fun completionStopsAndReplayStartsAtBeginning() {
        val plan = PlaybackPlan()
        plan.prepared(800)
        assertTrue(plan.isPlaying)
        plan.complete()
        assertFalse(plan.isPlaying)
        assertEquals(800L, plan.positionMs)
        plan.toggle()
        assertTrue(plan.isPlaying)
        assertEquals(0L, plan.positionMs)
    }

    @Test fun seekingAfterCompletionKeepsUserPositionOnResume() {
        val plan = PlaybackPlan()
        plan.prepared(800)
        plan.complete()
        plan.seek(250)
        plan.toggle()
        assertEquals(250L, plan.positionMs)
        assertTrue(plan.isPlaying)
    }
}
