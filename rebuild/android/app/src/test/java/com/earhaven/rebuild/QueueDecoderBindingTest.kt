package com.earhaven.rebuild

import org.junit.Assert.*
import org.junit.Test

class QueueDecoderBindingTest {
    private fun queue(vararg ids: String, at: String = ids.first()) = checkNotNull(PlaybackQueue.from(ids.toList(), at))
    private fun arm(q: PlaybackQueue<String>, opening: QueueDecoderBinding<String>, ready: Long): FinishQueueTimer? =
        if (opening.confirms(q, ready)) FinishQueueTimer.arm(q, ready) else null

    @Test fun aRealReadyGenerationIsRequiredEvenWhenTheTitleHasNotChanged() {
        val first = queue("first", "last")
        val opening = QueueDecoderBinding(first, 5)
        assertNull(arm(first, opening, 0))
        assertNull(arm(first, opening, 4))
        assertNull(arm(first, opening, 6))
        assertFalse(QueueDecoderBinding(first, 0).confirms(first, 0))
        val original = checkNotNull(arm(first, opening, 5))
        val replacement = queue("first", "last")
        assertFalse(opening.confirms(replacement, 5))
        assertNull(arm(replacement, opening, 5))
        assertNull(original.keepFor(replacement))
        val newOpening = QueueDecoderBinding(replacement, 6)
        val current = checkNotNull(arm(replacement, newOpening, 6))
        assertEquals(FinishQueueDecision.Ignore, current.observe(replacement, opening.naturalEof()))
        assertTrue(current.observe(replacement, newOpening.naturalEof()) is FinishQueueDecision.Advance)
    }

    @Test fun editedQueueKeepsIdentityButManualSkipRebindsOnlyAfterOpen() {
        val first = queue("one", "removed", "last")
        val original = QueueDecoderBinding(first, 10)
        val edited = first.removeUpcoming("removed")
        val timer = checkNotNull(arm(first, original, 10))
        assertTrue(original.confirms(edited, 10))
        val last = checkNotNull(edited.step(1, timer.manualMode(edited, PlaybackMode.RepeatQueue)))
        val pending = QueueDecoderBinding(last, 11)
        assertFalse(original.confirms(last, 10))
        assertFalse(pending.confirms(last, 10))
        assertEquals(FinishQueueDecision.Ignore, timer.observe(last, original.naturalEof()))
        assertEquals(FinishQueueDecision.Ignore, timer.observe(last, pending.naturalEof()))
        assertTrue(pending.confirms(last, 11))
        val rebound = checkNotNull(timer.retarget(last, pending.generation))
        assertEquals(FinishQueueDecision.Ignore, rebound.observe(last, original.naturalEof()))
        assertNull(last.step(1, rebound.manualMode(last, PlaybackMode.RepeatQueue)))
        assertEquals(FinishQueueDecision.Ignore, rebound.observe(last, pending.naturalEof().copy(kind = QueueEndEventKind.Seek)))
        assertEquals(FinishQueueDecision.Pause, rebound.observe(last, pending.naturalEof()))
    }

    @Test fun runsActualRemainingOrderOnceAcrossAllFourModes() {
        for (mode in PlaybackMode.entries) {
            val fresh = queue("a", "b", "c", "d")
            val selected = if (mode == PlaybackMode.Shuffle) fresh.shuffledUpcoming { 0 } else fresh
            var committed = selected.moveUpcoming("d", -1)
            val expected = committed.orderedIds
            var generation = 17L
            var decoder = QueueDecoderBinding(committed, generation)
            var timer = checkNotNull(arm(committed, decoder, generation))
            val actual = mutableListOf(committed.current)
            for (ignored in expected.drop(1)) {
                val result = timer.observe(committed, decoder.naturalEof()) as FinishQueueDecision.Advance
                committed = result.target
                actual += committed.current
                val next = QueueDecoderBinding(committed, ++generation)
                assertTrue(next.confirms(committed, generation))
                timer = checkNotNull(timer.retarget(committed, next.generation))
                assertEquals(FinishQueueDecision.Ignore, timer.observe(committed, decoder.naturalEof()))
                decoder = next
            }
            assertEquals(expected, actual)
            assertEquals(FinishQueueDecision.Pause, timer.observe(committed, decoder.naturalEof()))
            assertEquals(if (mode == PlaybackMode.RepeatOne) expected.last() else if (mode == PlaybackMode.RepeatQueue)
                expected.first() else null, committed.afterNaturalEnd(mode)?.current)
        }
    }

    @Test fun monotonicAndSingleTrackReducerCannotConsumeOrRetargetQueueSleep() {
        val first = queue("a", "b")
        val decoder = QueueDecoderBinding(first, 1)
        val timer = SleepTimerPlan.FinishQueue(checkNotNull(arm(first, decoder, 1)))
        assertSame(timer, SleepTimerReducer.retarget(timer, 2))
        assertSame(timer, SleepTimerReducer.observe(timer, 600_000, naturalEofGeneration = 1).plan)
        assertFalse(SleepTimerReducer.observe(timer, 600_000, naturalEofGeneration = 1).pause)
    }
}
