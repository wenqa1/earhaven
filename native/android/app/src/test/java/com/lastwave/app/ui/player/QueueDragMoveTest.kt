package com.lastwave.app.ui.player

import com.lastwave.app.playback.PlayableTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QueueDragMoveTest {
    private val trackA = PlayableTrack("A", "Artist")
    private val trackB = PlayableTrack("B", "Artist")
    private val trackC = PlayableTrack("C", "Artist")

    @Test
    fun adjacentIdenticalTracksCanBeSkippedDuringDrag() {
        val queue = listOf(trackB, trackA, trackA, trackC)
        val keys = listOf("B#0", "A#0", "A#1", "C#0")

        assertNull(queueDragMove(queue, keys, currentIndex = 0, source = 1, target = 2))

        val moved = requireNotNull(queueDragMove(queue, keys, currentIndex = 0, source = 1, target = 3))
        assertEquals(listOf(trackB, trackA, trackC, trackA), moved.queue)
        assertEquals(listOf("B#0", "A#1", "C#0", "A#0"), moved.keys)
    }

    @Test
    fun draggingAcrossNonAdjacentIdenticalTrackPreservesOccurrence() {
        val queue = listOf(trackA, trackB, trackA, trackC)
        val keys = listOf("A#0", "B#0", "A#1", "C#0")
        val moved = requireNotNull(queueDragMove(queue, keys, currentIndex = 3, source = 0, target = 2))

        assertEquals(listOf(trackB, trackA, trackA, trackC), moved.queue)
        assertEquals(listOf("B#0", "A#1", "A#0", "C#0"), moved.keys)

        val next = requireNotNull(queueDragMove(moved.queue, moved.keys, moved.currentIndex, source = 2, target = 3))
        assertEquals(listOf(trackB, trackA, trackC, trackA), next.queue)
        assertEquals(listOf("B#0", "A#1", "C#0", "A#0"), next.keys)
        assertEquals(2, next.currentIndex)
    }

    @Test
    fun movingThePlayingDuplicateWaitsForItsNewIndex() {
        val queue = listOf(trackA, trackA, trackB)
        val keys = listOf("A#0", "A#1", "B#0")
        val moved = requireNotNull(queueDragMove(queue, keys, currentIndex = 0, source = 0, target = 1))

        assertEquals(listOf("A#1", "A#0", "B#0"), moved.keys)
        assertFalse(moved.matches(queue, currentIndex = 0))
        assertFalse(moved.matches(listOf(trackA, trackB, trackA), currentIndex = 1))
        assertTrue(moved.matches(queue, currentIndex = 1))
        assertEquals(trackB, moved.queue[moved.currentIndex + 1])
    }

    @Test
    fun movingAnEqualNeighborPreservesThePlayingOccurrence() {
        val queue = listOf(trackA, trackA, trackB)
        val keys = listOf("A#0", "A#1", "B#0")
        val moved = requireNotNull(queueDragMove(queue, keys, currentIndex = 0, source = 1, target = 0))

        assertTrue(moved.matches(queue, currentIndex = 1))
        assertEquals("A#0", moved.keys[moved.currentIndex])
    }

    @Test
    fun removalUndoRequiresTheSameRemainingQueueAndPlaybackRequest() {
        val remaining = listOf(trackA, trackC)
        val undo = QueueRemovalUndo(trackB, 1, remaining, playbackGeneration = 8L, isCasting = false)

        assertTrue(undo.canRestore(remaining, generation = 8L, casting = false))
        assertFalse(undo.canRestore(emptyList(), generation = 8L, casting = false))
        assertFalse(undo.canRestore(listOf(trackA), generation = 8L, casting = false))
        assertFalse(undo.canRestore(listOf(trackC, trackA), generation = 8L, casting = false))
        assertFalse(undo.canRestore(remaining, generation = 9L, casting = false))
        assertFalse(undo.canRestore(remaining, generation = 8L, casting = true))
    }
}
