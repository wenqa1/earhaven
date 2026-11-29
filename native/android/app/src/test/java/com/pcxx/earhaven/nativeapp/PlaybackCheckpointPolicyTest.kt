package com.pcxx.earhaven.nativeapp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackCheckpointPolicyTest {
    private val queue = listOf("first", "second")

    @Test
    fun manualTransitionKeepsTheLastSecondsOfThePreviousTrack() {
        val policy = PlaybackCheckpointPolicy()
        policy.current("first", 0L, 30_000L, queue, CheckpointPlaybackState.READY)

        assertEquals(PlaybackCheckpoint("first", 3_000L, 30_000L), policy.departed("first", "second", 3_000L, false))
        assertEquals(PlaybackCheckpoint("second", 8_000L, 40_000L, queue),
            policy.current("second", 8_000L, 40_000L, queue, CheckpointPlaybackState.READY))
    }

    @Test
    fun automaticAdvancementAndFinishedQueueRestartFromTheBeginning() {
        val policy = PlaybackCheckpointPolicy()
        policy.current("first", 28_000L, 30_000L, queue, CheckpointPlaybackState.READY)
        assertEquals(0L, policy.departed("first", "second", 30_000L, true)?.positionMs)

        val ended = policy.current("second", 40_000L, 40_000L, queue, CheckpointPlaybackState.ENDED)
        assertEquals(0L, ended?.positionMs)
        assertEquals(0L, policy.departed("second", "first", 40_000L, false)?.positionMs)
    }

    @Test
    fun playbackErrorAndSameTrackSeekDoNotWriteOutgoingProgress() {
        val policy = PlaybackCheckpointPolicy()
        policy.current("first", 12_000L, 30_000L, queue, CheckpointPlaybackState.READY)
        assertNull(policy.departed("first", "first", 12_000L, false))
        assertNull(policy.current("first", 0L, 0L, queue, CheckpointPlaybackState.FAILED))
        assertNull(policy.departed("first", "second", 0L, false))
    }

    @Test
    fun endingNeedsAnActualKnownEndPosition() {
        assertFalse(isVerifiedPlaybackEnd(0L, 0L))
        assertFalse(isVerifiedPlaybackEnd(0L, 30_000L))
        assertFalse(isVerifiedPlaybackEnd(23_000L, 30_000L))
        assertTrue(isVerifiedPlaybackEnd(30_000L, 30_000L))
    }

    @Test
    fun bufferingThenFailingDoesNotReplaceTheLastPlayableTrack() {
        val policy = PlaybackCheckpointPolicy()
        val ready = CheckpointPlaybackState.READY
        val fullQueue = queue + "third"
        assertEquals(PlaybackCheckpoint("first", 12_000L, 30_000L, fullQueue),
            policy.current("first", 12_000L, 30_000L, fullQueue, ready))
        assertEquals(PlaybackCheckpoint("first", 13_000L, 30_000L),
            policy.departed("first", "second", 13_000L, false))
        assertNull(policy.current("second", 0L, 40_000L, fullQueue, CheckpointPlaybackState.WAITING))
        assertNull(policy.current("second", 0L, 40_000L, fullQueue, CheckpointPlaybackState.FAILED))
        assertNull(policy.departed("second", "third", 0L, false))
        assertEquals(PlaybackCheckpoint("third", 6_000L, 45_000L, fullQueue),
            policy.current("third", 6_000L, 45_000L, fullQueue, ready))
    }
}
