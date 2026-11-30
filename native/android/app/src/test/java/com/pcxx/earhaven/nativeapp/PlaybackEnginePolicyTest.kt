package com.pcxx.earhaven.nativeapp

import com.pcxx.earhaven.nativeapp.domain.PlaybackMode
import com.pcxx.earhaven.nativeapp.domain.SleepTimerState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackEnginePolicyTest {
    @Test
    fun obsoleteLoadsAndEventsCannotReplaceTheSessionEvenForTheSameTrack() {
        val policy = PlaybackEnginePolicy()
        val original = policy.begin("track", playWhenReady = true)
        val active = checkNotNull(policy.install(original, "track", "location-1"))
        val canceled = policy.begin("track", playWhenReady = true)
        val replacement = policy.begin("track", playWhenReady = true)
        assertNotEquals(canceled.sessionId, replacement.sessionId)
        assertNull(policy.install(canceled, "track", "location-1"))
        assertFalse(policy.discard(canceled))
        assertNull(policy.install(replacement, "other-track", "location-2"))
        val installed = checkNotNull(policy.install(replacement, "track", "location-2"))
        assertEquals("location-2", installed.locationId)
        assertNull(policy.naturalEnd(active, PlaybackMode.CONTINUOUS, hasNext = true))
        assertEquals(installed, policy.active)
    }

    @Test
    fun interruptionCancelsPendingSelectionAndAutomaticPlayback() {
        val policy = PlaybackEnginePolicy()
        val active = policy.playingTrack()
        val interrupted = policy.begin("next-track", playWhenReady = true)
        policy.interrupt()
        assertNull(policy.install(interrupted, "next-track", "next-location"))
        assertEquals(active, policy.active)

        policy.play()
        val repeat = checkNotNull(policy.naturalEnd(active, PlaybackMode.REPEAT_ONE, hasNext = true))
        policy.interrupt()
        assertFalse(policy.claimContinuation(repeat))
        assertFalse(policy.continuing)
        assertTrue(policy.completed)
    }

    @Test
    fun interruptedPlaybackCannotContinueWhenTheNaturalEndCallbackArrivesLater() {
        val policy = PlaybackEnginePolicy()
        val current = policy.playingTrack()
        policy.interrupt()
        assertFalse(policy.completed)
        val end = checkNotNull(policy.naturalEnd(current, PlaybackMode.CONTINUOUS, hasNext = true))
        assertEquals(EndAction.PAUSE, end.action)
        assertTrue(policy.completed)
        assertFalse(policy.claimContinuation(end))
    }

    @Test
    fun naturalEndPausesByDefaultButMayContinueOrRepeat() {
        val cases = listOf(
            Triple(PlaybackMode.SINGLE, true, EndAction.PAUSE),
            Triple(PlaybackMode.CONTINUOUS, true, EndAction.NEXT),
            Triple(PlaybackMode.CONTINUOUS, false, EndAction.PAUSE),
            Triple(PlaybackMode.REPEAT_ONE, true, EndAction.REPEAT),
            Triple(PlaybackMode.REPEAT_ONE, false, EndAction.REPEAT),
        )
        for ((mode, hasNext, expected) in cases) {
            val policy = PlaybackEnginePolicy()
            val current = policy.playingTrack()
            val end = checkNotNull(policy.naturalEnd(current, mode, hasNext))
            assertEquals(expected, end.action)
            assertTrue(policy.completed)
            assertNull(policy.naturalEnd(current, mode, hasNext))
            assertEquals(expected != EndAction.PAUSE, policy.continuing)
            assertEquals(expected != EndAction.PAUSE, policy.claimContinuation(end))
            assertFalse(policy.continuing)
            assertFalse(policy.claimContinuation(end))
        }
    }

    @Test
    fun naturalEndDuringAManualSelectionKeepsTheRequestedTrack() {
        val policy = PlaybackEnginePolicy()
        val current = policy.playingTrack()
        val pending = policy.begin("manual", playWhenReady = true)
        assertEquals(EndAction.PAUSE, policy.naturalEnd(current, PlaybackMode.REPEAT_ONE, hasNext = true)?.action)
        assertTrue(policy.completed)
        assertEquals(pending, policy.pending)
        assertEquals("manual", policy.install(pending, "manual", "other-location")?.audioId)
        assertFalse(policy.completed)
    }

    @Test
    fun seekingToTheEndDoesNotCountAsFinishingAndReplayClearsCompletion() {
        val policy = PlaybackEnginePolicy()
        val current = policy.playingTrack()
        policy.seek(30_000L, 30_000L)
        assertNull(policy.naturalEnd(current, PlaybackMode.REPEAT_ONE, hasNext = true))
        assertFalse(policy.completed)
        policy.seek(29_000L, 30_000L)
        val end = checkNotNull(policy.naturalEnd(current, PlaybackMode.REPEAT_ONE, hasNext = true))
        assertTrue(policy.completed)
        policy.seek(0L, 30_000L)
        assertFalse(policy.claimContinuation(end))
        assertFalse(policy.completed)
        policy.play()
        assertEquals(EndAction.REPEAT, policy.naturalEnd(current, PlaybackMode.REPEAT_ONE, hasNext = true)?.action)
    }

    @Test
    fun endOfCurrentOverridesEveryPlaybackMode() {
        for (mode in PlaybackMode.entries) {
            val policy = PlaybackEnginePolicy()
            val item = policy.playingTrack()
            val end = checkNotNull(policy.naturalEnd(item, mode, hasNext = true, timer = SleepTimerState.EndOfCurrent))
            assertEquals(EndAction.PAUSE, end.action)
            assertTrue(end.finishesTimer)
            assertFalse(policy.continuing)
        }
    }

    @Test
    fun endOfQueueAdvancesInEveryModeUntilTheActualLastItem() {
        for (mode in PlaybackMode.entries) {
            val policy = PlaybackEnginePolicy()
            val first = policy.playingTrack()
            val advance = checkNotNull(policy.naturalEnd(first, mode, hasNext = true, timer = SleepTimerState.EndOfQueue))
            assertEquals(EndAction.NEXT, advance.action)
            assertTrue(advance.continuesTimer)
            assertFalse(advance.finishesTimer)
            assertTrue(policy.claimContinuation(advance))
            val last = checkNotNull(policy.install(policy.begin("last", playWhenReady = true), "last", "last-location"))
            val finish = checkNotNull(policy.naturalEnd(last, mode, hasNext = false, timer = SleepTimerState.EndOfQueue))
            assertEquals(EndAction.PAUSE, finish.action)
            assertTrue(finish.finishesTimer)
            assertFalse(finish.continuesTimer)
        }
    }

    @Test
    fun aSeekToTheEndAndAnOldCompletionDuringManualSelectionKeepTheTimerArmed() {
        val policy = PlaybackEnginePolicy()
        val old = policy.playingTrack()
        policy.seek(60_000L, 60_000L)
        assertNull(policy.naturalEnd(old, PlaybackMode.REPEAT_ONE, hasNext = true, timer = SleepTimerState.EndOfCurrent))
        policy.seek(59_000L, 60_000L)
        val request = policy.begin("manual", playWhenReady = true)
        val oldEnd = checkNotNull(policy.naturalEnd(old, PlaybackMode.REPEAT_ONE, hasNext = true, timer = SleepTimerState.EndOfCurrent))
        assertFalse(oldEnd.finishesTimer)
        val current = checkNotNull(policy.install(request, "manual", "other-location"))
        assertNull(policy.naturalEnd(old, PlaybackMode.REPEAT_ONE, hasNext = true, timer = SleepTimerState.EndOfCurrent))
        assertTrue(checkNotNull(policy.naturalEnd(current, PlaybackMode.REPEAT_ONE, hasNext = true, timer = SleepTimerState.EndOfCurrent)).finishesTimer)
    }

    @Test
    fun reorderingKeepsTheTimerScopeWhileAddingOrReplacingAMemberChangesIt() {
        val queue = listOf("first", "second")
        assertFalse(replacesPlaybackQueue(queue, listOf("second", "first")))
        assertTrue(replacesPlaybackQueue(queue, listOf("first", "second", "third")))
        assertTrue(replacesPlaybackQueue(queue, listOf("first", "third")))
        assertTrue(replacesPlaybackQueue(queue, emptyList()))
    }

    private fun PlaybackEnginePolicy.playingTrack(): PlaybackIdentity =
        checkNotNull(install(begin("track", playWhenReady = true), "track", "location"))
}
