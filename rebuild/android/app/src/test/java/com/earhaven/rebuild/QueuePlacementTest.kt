package com.earhaven.rebuild

import org.junit.Assert.*
import org.junit.Test

class QueuePlacementTest {
    private val order = listOf("played", "current", "first", "middle", "last")
    private val queue = checkNotNull(PlaybackQueue.from(order, "current"))
    private fun PlaybackQueue<String>.placed(id: String, placement: QueuePlacement) =
        checkNotNull(placeUpcoming(id, placement, emptySet(), MAX_LOCAL_TRACKS))

    @Test fun explicitPlacementPreservesTheOriginalSnapshotAndCursor() {
        val next = queue.placed("new", QueuePlacement.Next)
        val end = next.placed("another", QueuePlacement.End)
        assertEquals(order, queue.orderedIds)
        assertEquals(listOf("new", "first", "middle", "last", "another"), end.upcoming)
        assertEquals("current", end.current)
        assertEquals("played", end.previous)
        assertSame(queue.identity, end.identity)
        assertEquals("new", end.step(1)?.current)
    }

    @Test fun repositionExistingIdsOnceAndDoNotReorderTheOthers() {
        val next = queue.placed("last", QueuePlacement.Next)
        assertEquals(listOf("last", "first", "middle"), next.upcoming)
        assertSame(next, next.placed("last", QueuePlacement.Next))
        val end = next.placed("first", QueuePlacement.End)
        assertEquals(listOf("last", "middle", "first"), end.upcoming)
        assertSame(end, end.placed("first", QueuePlacement.End))
        assertEquals(order.size, end.orderedIds.size)
    }

    @Test fun existingHistoryCurrentAndAStaleActionAfterSkipAreProtected() {
        val advanced = checkNotNull(queue.step(1))
        for (id in listOf("played", "current", "first")) {
            assertFalse(advanced.canPlaceUpcoming(id))
            for (position in QueuePlacement.entries) assertSame(advanced, advanced.placed(id, position))
        }
        assertTrue(advanced.canPlaceUpcoming("middle"))
        assertTrue(advanced.canPlaceUpcoming("new"))
    }

    @Test fun fullQueueCanReorderOrReactivateAParkedIdButNotDisplaceOne() {
        val parked = setOf("offline")
        val full = order.size + 1
        assertNull(queue.placeUpcoming("new", QueuePlacement.Next, parked, full))
        assertEquals("last", queue.placeUpcoming("last", QueuePlacement.Next, parked, full)?.next)
        val restored = checkNotNull(queue.placeUpcoming("offline", QueuePlacement.End, parked, full))
        assertEquals(order + "offline", restored.orderedIds)
        assertNull(restored.placeUpcoming("extra", QueuePlacement.End, emptySet(), full))
    }

    @Test fun shuffleAndRepeatModesStillApplyToTheSameActiveItem() {
        val shuffled = queue.shuffledUpcoming { 0 }
        val edited = shuffled.placed("new", QueuePlacement.Next)
        assertEquals(shuffled.upcoming, edited.upcoming.drop(1))
        for (mode in PlaybackMode.entries) {
            assertEquals("new", edited.manualNeighbor(1, mode))
            val expected = if (mode == PlaybackMode.RepeatOne) "current" else "new"
            assertEquals(expected, edited.afterNaturalEnd(mode)?.current)
        }
    }

    @Test fun armedQueueSleepFollowsANewTailWithoutReopeningTheDecoder() {
        val single = checkNotNull(PlaybackQueue.from(listOf("a"), "a"))
        val decoder = QueueDecoderBinding(single, 1)
        val timer = checkNotNull(FinishQueueTimer.arm(single, 1))
        val edited = single.placed("b", QueuePlacement.End)
        assertTrue(decoder.confirms(edited, 1))
        assertSame(timer, timer.keepFor(edited))
        val decision = timer.observe(edited, decoder.naturalEof()) as FinishQueueDecision.Advance
        assertEquals("b", decision.target.current)
        val rebound = checkNotNull(timer.retarget(decision.target, 2))
        assertEquals(FinishQueueDecision.Pause, rebound.observe(decision.target,
            QueueDecoderBinding(decision.target, 2).naturalEof()))
    }

    @Test fun checkpointKeepsStableIdsAndParkedSlotsWithoutDuplicatingRegrantedTracks() {
        val ids = List(4) { LocalTrackId.create() }
        val original = LocalPlaybackCheckpoint(ids, ids[1], 17_000L, 45_000L)
        val parked = setOf(ids[2])
        val available = checkNotNull(original.forAvailable(ids.toSet() - parked))
        val active = checkNotNull(PlaybackQueue.from(available.orderedIds, available.currentId))
        val newId = LocalTrackId.create()
        val edited = checkNotNull(active.placeUpcoming(newId, QueuePlacement.Next, parked, MAX_LOCAL_TRACKS))
        val saved = original.copy(orderedIds = original.mergingParked(edited.orderedIds, parked))
        assertTrue(saved.valid())
        assertEquals(listOf(ids[0], ids[1], ids[2], newId, ids[3]), saved.orderedIds)
        assertEquals(available.copy(orderedIds = edited.orderedIds), saved.forAvailable(edited.orderedIds.toSet()))
        val regranted = checkNotNull(edited.placeUpcoming(ids[2], QueuePlacement.End, parked, MAX_LOCAL_TRACKS))
        assertEquals(edited.orderedIds + ids[2], original.mergingParked(regranted.orderedIds, parked - ids[2]))
    }
}
