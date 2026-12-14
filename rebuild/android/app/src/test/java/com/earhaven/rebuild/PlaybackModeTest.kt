package com.earhaven.rebuild

import org.junit.Assert.*
import org.junit.Test

class PlaybackModeTest {
    private val order = listOf("a", "b", "c", "d", "e")
    private fun queue(now: String, ids: List<String> = order) = checkNotNull(PlaybackQueue.from(ids, now))

    @Test fun repeatOneIsOnlyForNaturalCompletion() {
        val q = queue("b")
        assertSame(q, q.afterNaturalEnd(PlaybackMode.RepeatOne))
        assertEquals("c", q.step(1, PlaybackMode.RepeatOne)?.current)
        assertEquals("a", q.manualNeighbor(-1, PlaybackMode.RepeatOne))
        assertNull(queue("e").step(1, PlaybackMode.RepeatOne))
        assertNull(queue("a").step(-1, PlaybackMode.RepeatOne))
        assertNull(queue("e").afterNaturalEnd(PlaybackMode.InOrder))
    }

    @Test fun repeatQueueWrapsInsideSnapshotOnly() {
        assertEquals("a", queue("e").afterNaturalEnd(PlaybackMode.RepeatQueue)?.current)
        assertEquals("a", queue("e").step(1, PlaybackMode.RepeatQueue)?.current)
        assertEquals("e", queue("a").step(-1, PlaybackMode.RepeatQueue)?.current)
        assertNull(queue("b").step(0, PlaybackMode.RepeatQueue))
        val one = queue("a", listOf("a"))
        assertNull(one.step(-1, PlaybackMode.RepeatQueue))
        assertNull(one.step(1, PlaybackMode.RepeatQueue))
        assertEquals("a", one.afterNaturalEnd(PlaybackMode.RepeatQueue)?.current)
    }

    @Test fun shufflePermutesOnlyUpcomingTracks() {
        val q = queue("b")
        val seen = mutableListOf<Int>()
        val shuffled = q.shuffledUpcoming { count -> seen += count; 0 }
        assertEquals(listOf(3, 2), seen)
        assertEquals(listOf("a", "b", "d", "e", "c"), shuffled.orderedIds)
        assertEquals("b", shuffled.current)
        assertEquals("a", shuffled.previous)
        assertEquals(order, q.orderedIds)
        assertEquals(q.shuffledUpcoming(9L).orderedIds, q.shuffledUpcoming(9L).orderedIds)
        val last = queue("d")
        assertSame(last, last.shuffledUpcoming { error("No shuffle for one upcoming track") })
    }

    @Test fun shuffleUsesEditsAndStopsAfterOnePass() {
        val edited = queue("b").shuffledUpcoming { 0 }.moveUpcoming("c", -1).removeUpcoming("e")
        val next = checkNotNull(edited.afterNaturalEnd(PlaybackMode.Shuffle))
        assertEquals("d", next.current)
        val end = checkNotNull(next.afterNaturalEnd(PlaybackMode.Shuffle))
        assertEquals("c", end.current)
        assertNull(end.afterNaturalEnd(PlaybackMode.Shuffle))
        assertEquals("d", end.step(-1, PlaybackMode.Shuffle)?.current)
        assertEquals(listOf("a", "b", "d", "c"), end.orderedIds)
    }

    @Test fun anEffectiveOrderRestoresWithoutGuessingMode() {
        val saved = queue("b").shuffledUpcoming { 0 }.orderedIds
        val restored = queue("b", saved)
        assertEquals(saved, restored.orderedIds)
        assertEquals("d", restored.afterNaturalEnd(PlaybackMode.InOrder)?.current)
    }
}
