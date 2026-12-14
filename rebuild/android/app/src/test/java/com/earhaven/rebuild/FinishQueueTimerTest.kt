package com.earhaven.rebuild

import org.junit.Assert.*
import org.junit.Test

class FinishQueueTimerTest {
    private fun queue(vararg ids: String, at: String = ids.first()) = checkNotNull(PlaybackQueue.from(ids.toList(), at))
    private fun eof(q: PlaybackQueue<String>, generation: Long) =
        QueueEndEvent(QueueEndEventKind.NaturalEof, q.identity, generation, q.current)
    private fun advance(d: FinishQueueDecision<String>): PlaybackQueue<String> = (d as FinishQueueDecision.Advance).target
    private fun timer(q: PlaybackQueue<String>, n: Long) = checkNotNull(FinishQueueTimer.arm(q, n))

    @Test fun committedEditsPlayOnceWhileEitherRepeatModeRemainsSelected() {
        for (mode in listOf(PlaybackMode.RepeatOne, PlaybackMode.RepeatQueue)) {
            val q = queue("a", "b", "c", "d", "e", at = "b")
            val armed = timer(q, 7)
            val edited = q.moveUpcoming("e", -1).removeUpcoming("c")
            assertSame(q.identity, edited.identity)
            assertSame(armed, armed.keepFor(edited))
            assertEquals(PlaybackMode.InOrder, armed.manualMode(edited, mode))
            val first = advance(armed.observe(edited, eof(q, 7)))
            assertEquals("e", first.current)
            val second = checkNotNull(armed.retarget(first, 8))
            val final = advance(second.observe(first, eof(first, 8)))
            assertEquals("d", final.current)
            assertEquals(FinishQueueDecision.Pause, checkNotNull(second.retarget(final, 9)).observe(final, eof(final, 9)))
            assertEquals(listOf("a", "b", "c", "d", "e"), q.orderedIds)
        }
    }

    @Test fun singletonAndFinalTrackDoNotWrap() {
        for (q in listOf(queue("a"), queue("a", "b", at = "b"))) {
            val armed = timer(q, 3)
            assertNull(q.step(1, armed.manualMode(q, PlaybackMode.RepeatQueue)))
            assertEquals(FinishQueueDecision.Pause, armed.observe(q, eof(q, 3)))
        }
    }

    @Test fun staleDecoderSeekAndManualSkipCannotComplete() {
        val a = queue("a", "b")
        val armed = timer(a, 1)
        assertEquals(FinishQueueDecision.Ignore, armed.observe(a, eof(a, 1).copy(kind = QueueEndEventKind.Seek)))
        assertEquals(FinishQueueDecision.Ignore, armed.observe(a, eof(a, 1).copy(kind = QueueEndEventKind.ManualSkip)))
        val b = checkNotNull(a.step(1, armed.manualMode(a, PlaybackMode.RepeatQueue)))
        assertEquals(FinishQueueDecision.Ignore, armed.observe(b, eof(a, 1)))
        val moved = checkNotNull(armed.retarget(b, 2))
        assertSame(moved, moved.retarget(b, 1))
        assertEquals(FinishQueueDecision.Ignore, moved.observe(b, eof(a, 1)))
        assertEquals(FinishQueueDecision.Ignore, moved.observe(b, eof(b, 1)))
        assertEquals(FinishQueueDecision.Ignore, moved.observe(b, eof(b, 2).copy(trackId = "a")))
        assertEquals(FinishQueueDecision.Pause, moved.observe(b, eof(b, 2)))
    }

    @Test fun equivalentReplacementCancelsAndOldLineageCannotConfuseNewTimer() {
        val before = queue("a", "b", at = "b")
        val after = queue("a", "b", at = "b")
        val old = timer(before, 3)
        assertNotSame(before.identity, after.identity)
        assertNull(old.keepFor(after))
        assertNull(old.keepFor(null))
        assertNull(old.retarget(after, 4))
        assertEquals(PlaybackMode.RepeatQueue, old.manualMode(after, PlaybackMode.RepeatQueue))
        assertEquals(FinishQueueDecision.Ignore, old.observe(after, eof(before, 3)))
        val fresh = timer(after, 3)
        assertEquals(FinishQueueDecision.Ignore, fresh.observe(after, eof(before, 3)))
        assertEquals(FinishQueueDecision.Pause, fresh.observe(after, eof(after, 3)))
    }

    @Test fun removingFinalPendingTrackStillWaitsForNaturalCompletion() {
        val before = queue("a", "b")
        val armed = timer(before, 6)
        val edited = before.removeUpcoming("b")
        assertSame(armed, armed.keepFor(edited))
        assertEquals(FinishQueueDecision.Ignore, armed.observe(edited, eof(before, 6).copy(kind = QueueEndEventKind.Seek)))
        assertEquals(FinishQueueDecision.Pause, armed.observe(edited, eof(before, 6)))
        assertNull(FinishQueueTimer.arm(edited, 0))
    }
}
