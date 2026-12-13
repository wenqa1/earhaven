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
}
