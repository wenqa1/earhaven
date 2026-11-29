package com.pcxx.earhaven.nativeapp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlaybackCheckpointPolicyTest {
    private val track = PlaybackIdentity("session", "first", "chosen-location")
    private val queue = listOf("first", "second")

    @Test
    fun manualTransitionKeepsThePreviousPositionAtTheSelectedLocation() {
        assertEquals(
            PlaybackCheckpoint("first", 29_000L, 30_000L, queue, "chosen-location"),
            playbackCheckpoint(track, 29_000L, 30_000L, queue, CheckpointPlaybackState.READY),
        )
    }

    @Test
    fun naturalEndStoresZeroForTheSameLocation() {
        assertEquals(
            PlaybackCheckpoint("first", 0L, 30_000L, queue, "chosen-location"),
            playbackCheckpoint(track, 30_000L, 30_000L, queue, CheckpointPlaybackState.ENDED),
        )
    }

    @Test
    fun bufferedAndFailedLoadsDoNotOverwriteTheLastPlayableCheckpoint() {
        assertNull(playbackCheckpoint(track, 0L, 0L, queue, CheckpointPlaybackState.WAITING))
        assertNull(playbackCheckpoint(track, 0L, 30_000L, queue, CheckpointPlaybackState.FAILED))
    }
}
