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

    @Test fun naturalEndNotifiesOncePerPlayEvenIfTheClockAlreadyReachedTheEnd() {
        val plan = PlaybackPlan()
        assertFalse(plan.complete())
        plan.prepared(800)
        val first = plan.revision
        plan.progress(800)
        assertTrue(plan.complete(first))
        assertFalse(plan.complete(first))
        assertFalse(plan.complete())
        plan.toggle()
        assertFalse(plan.complete(first))
        assertTrue(plan.isPlaying)
        assertTrue(plan.complete())
    }

    @Test fun intentionalEndSeeksParkWithoutAdvancingAndReplayFromZero() {
        for (initiallyPaused in listOf(false, true)) {
            val plan = PlaybackPlan()
            plan.prepared(1000)
            if (initiallyPaused) plan.pause()
            plan.seek(1000)
            assertFalse(plan.isPlaying)
            assertFalse(plan.complete())
            plan.progress(123) // Stale seek-complete callback.
            assertEquals(1000L, plan.positionMs)
            plan.toggle()
            assertTrue(plan.isPlaying)
            assertEquals(0L, plan.positionMs)
            assertTrue(plan.complete())
        }
    }

    @Test fun pendingSeekBeyondDurationSuppressesAutoplayOncePrepared() {
        val plan = PlaybackPlan()
        plan.seek(Long.MAX_VALUE)
        plan.prepared(100)
        assertFalse(plan.isPlaying)
        assertFalse(plan.complete())
        plan.seek(25)
        plan.toggle()
        assertEquals(25L, plan.positionMs)
        assertTrue(plan.complete())
    }

    @Test fun pauseAndSeekInvalidateQueuedCompletionEvenAfterResume() {
        val plan = PlaybackPlan()
        plan.prepared(400)
        val beforePause = plan.revision
        plan.pause()
        assertFalse(plan.complete())
        plan.toggle()
        assertFalse(plan.complete(beforePause))
        val beforeSeek = plan.revision
        plan.seek(180)
        assertFalse(plan.complete(beforeSeek))
        assertTrue(plan.isPlaying)
        assertEquals(180L, plan.positionMs)
        assertTrue(plan.complete())
    }

    @Test fun systemPlayIsIdempotentDuringPreparationAndActivePlayback() {
        val plan = PlaybackPlan()
        assertFalse(plan.play())
        plan.pause()
        assertTrue(plan.play())
        assertFalse(plan.play())
        plan.prepared(800)
        plan.progress(310)
        val revision = plan.revision
        assertFalse(plan.play())
        assertEquals(revision, plan.revision)
        assertEquals(310L, plan.positionMs)
        assertTrue(plan.isPlaying)
    }

    @Test fun resumeKeepsProgressButExplicitReplayStartsAtZero() {
        val plan = PlaybackPlan()
        plan.prepared(800)
        plan.progress(310)
        plan.pause()
        assertTrue(plan.play())
        assertEquals(310L, plan.positionMs)
        assertTrue(plan.complete())
        assertTrue(plan.play())
        assertEquals(0L, plan.positionMs)
        assertFalse(plan.play())
        assertTrue(plan.isPlaying)
    }
}
