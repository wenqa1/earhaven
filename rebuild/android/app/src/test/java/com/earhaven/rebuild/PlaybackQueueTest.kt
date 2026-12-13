package com.earhaven.rebuild

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class PlaybackQueueTest {
    @Test fun sourceChangesCannotExtendOrReorderVisibleSnapshot() {
        val matches = mutableListOf("c", "a", "e")
        val queue = checkNotNull(PlaybackQueue.from(matches, "a"))
        matches.clear()
        matches.addAll(listOf("a", "b", "c", "d", "e"))
        assertEquals("c", queue.previous)
        assertEquals("e", queue.next)
        assertEquals("a", queue.current)
    }

    @Test fun sameTitlesWithSeparateDocumentIdsRemainDistinct() {
        val first = "content://p1/a.mp3"
        val second = "content://p2/a.mp3"
        val queue = checkNotNull(PlaybackQueue.from(listOf(first, first, second), first))
        assertEquals(second, queue.next)
        assertEquals(first, queue.step(1)?.previous)
    }

    @Test fun skipsNeverWrapAndDoNotMutateAnEarlierSnapshot() {
        val first = checkNotNull(PlaybackQueue.from(listOf("a", "b"), "a"))
        assertNull(first.step(-1))
        assertNull(first.step(0))
        assertNull(first.step(2))
        val last = checkNotNull(first.step(1))
        assertNull(last.next)
        assertNull(last.step(1))
        assertEquals("a", last.step(-1)?.current)
        assertEquals("a", first.current)
    }

    @Test fun removalBeforeOrAfterTheCursorSkipsOnlyRemovedItems() {
        val queue = checkNotNull(PlaybackQueue.from(listOf("a", "b", "c", "d"), "b"))
        val reduced = checkNotNull(queue.without("a")?.without("c"))
        assertNull(reduced.previous)
        assertEquals("b", reduced.current)
        assertEquals("d", reduced.next)
        assertSame(reduced, reduced.without("missing"))
        assertNull(reduced.without("b"))
    }

    @Test fun importsCannotSpillIntoAnotherList() {
        val single = checkNotNull(PlaybackQueue.from(listOf("import"), "import"))
        assertNull(single.previous)
        assertNull(single.next)
        assertNull(PlaybackQueue.from(emptyList(), "missing"))
        assertNull(PlaybackQueue.from(listOf("other"), "missing"))
    }

    @Test fun movingBothWaysOnlyEditsTheTailOfANewSnapshot() {
        val queue = checkNotNull(PlaybackQueue.from(listOf("a", "b", "c", "d", "e"), "b"))
        val moved = queue.moveUpcoming("e", -1).moveUpcoming("c", 1)
        assertEquals(listOf("e", "c", "d"), moved.upcoming)
        assertEquals("a", moved.previous)
        assertEquals("b", moved.current)
        assertEquals("e", moved.next)
        assertEquals(listOf("c", "d", "e"), queue.upcoming)
        assertEquals("e", moved.step(1)?.current)
        assertEquals("c", moved.step(1)?.next)
    }

    @Test fun boundariesUnknownRowsAndInvalidDirectionsAreNoOps() {
        val queue = checkNotNull(PlaybackQueue.from(listOf("a", "b", "c", "d"), "b"))
        for (id in listOf("missing", "a", "b")) {
            assertSame(queue, queue.removeUpcoming(id))
            assertSame(queue, queue.moveUpcoming(id, 1))
            assertSame(queue, queue.moveUpcoming(id, -1))
        }
        assertSame(queue, queue.moveUpcoming("c", -1))
        assertSame(queue, queue.moveUpcoming("d", 1))
        for (direction in listOf(0, -2, 2, Int.MIN_VALUE, Int.MAX_VALUE)) {
            assertSame(queue, queue.moveUpcoming("c", direction))
        }
    }

    @Test fun removingNextSkipsJustThatIdAndRemovingTheLastStopsWithoutWrapping() {
        val first = "content://p1/same.mp3"
        val second = "content://p2/same.mp3"
        val library = listOf("a", "b", first, second)
        val queue = checkNotNull(PlaybackQueue.from(library, "b"))
        val edited = queue.removeUpcoming(first)
        assertEquals(second, edited.step(1)?.current)
        assertSame(edited, edited.removeUpcoming(first))
        val drained = edited.removeUpcoming(second)
        assertEquals(emptyList<String>(), drained.upcoming)
        assertEquals("b", drained.current)
        assertEquals("a", drained.previous)
        assertNull(drained.step(1))
        assertEquals(first, queue.next)
        assertEquals(listOf("a", "b", first, second), library)
    }

    @Test fun aStaleActionCannotAlterTheNowPlayingTrackAfterAnAdvance() {
        val queue = checkNotNull(PlaybackQueue.from(listOf("a", "b", "c", "d"), "a"))
        val advanced = checkNotNull(queue.step(1))
        assertSame(advanced, advanced.removeUpcoming("b"))
        assertSame(advanced, advanced.moveUpcoming("b", 1))
        assertSame(advanced, advanced.moveUpcoming("c", -1))
        val reordered = advanced.moveUpcoming("d", -1)
        assertEquals("d", reordered.step(1)?.current)
        assertEquals("a", reordered.step(-1)?.current)
        assertEquals("b", reordered.step(-1)?.next)
    }
}
