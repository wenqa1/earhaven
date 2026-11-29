package com.pcxx.earhaven.nativeapp

import com.pcxx.earhaven.nativeapp.domain.playNextDestination
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class QueueOrderTest {
    @Test
    fun movesAnEarlierItemAfterCurrentAndPreservesNeighborOrder() {
        val queue = mutableListOf("requested", "before", "current", "next", "after")
        val currentIndex = queue.indexOf("current")
        val requestedIndex = queue.indexOf("requested")
        val destination = checkNotNull(playNextDestination(currentIndex, requestedIndex, queue.size))

        queue.add(destination, queue.removeAt(requestedIndex))

        assertEquals(listOf("before", "current", "requested", "next", "after"), queue)
    }

    @Test
    fun movesALaterItemAfterCurrentAndPreservesNeighborOrder() {
        val queue = mutableListOf("before", "current", "next", "between", "requested", "after")
        val currentIndex = queue.indexOf("current")
        val requestedIndex = queue.indexOf("requested")
        val destination = checkNotNull(playNextDestination(currentIndex, requestedIndex, queue.size))

        queue.add(destination, queue.removeAt(requestedIndex))

        assertEquals(listOf("before", "current", "requested", "next", "between", "after"), queue)
    }

    @Test
    fun appendsAfterCurrentWhenCurrentIsLast() {
        val queue = mutableListOf("before", "requested", "current")
        val currentIndex = queue.indexOf("current")
        val requestedIndex = queue.indexOf("requested")
        val destination = checkNotNull(playNextDestination(currentIndex, requestedIndex, queue.size))

        queue.add(destination, queue.removeAt(requestedIndex))

        assertEquals(listOf("before", "current", "requested"), queue)
    }

    @Test
    fun skipsCurrentAndAlreadyNextItems() {
        assertNull(playNextDestination(currentIndex = 1, itemIndex = 1, itemCount = 3))
        assertNull(playNextDestination(currentIndex = 1, itemIndex = 2, itemCount = 3))
    }

    @Test
    fun rejectsInvalidIndicesAndEmptyQueues() {
        assertNull(playNextDestination(currentIndex = -1, itemIndex = 1, itemCount = 3))
        assertNull(playNextDestination(currentIndex = 3, itemIndex = 1, itemCount = 3))
        assertNull(playNextDestination(currentIndex = 1, itemIndex = -1, itemCount = 3))
        assertNull(playNextDestination(currentIndex = 1, itemIndex = 3, itemCount = 3))
        assertNull(playNextDestination(currentIndex = 0, itemIndex = 0, itemCount = 0))
    }
}
