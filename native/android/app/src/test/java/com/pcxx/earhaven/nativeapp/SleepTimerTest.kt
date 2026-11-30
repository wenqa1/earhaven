package com.pcxx.earhaven.nativeapp

import com.pcxx.earhaven.nativeapp.domain.SleepTimerState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SleepTimerTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test
    fun acceptsPresetsAndTheWholeCustomRange() {
        for (minutes in listOf(1, 10, 15, 20, 30, 60, 120, 180)) {
            assertEquals(minutes * 60_000L, sleepTimerDurationMs(minutes))
        }
        assertNull(sleepTimerDurationMs(0))
        assertNull(sleepTimerDurationMs(181))
        assertNull(sleepTimerDurationMs(Int.MAX_VALUE))
    }

    @Test
    fun fadesLinearlyOnlyInTheLastTenSecondsThenPausesBeforeRestoringVolume() {
        val clock = FakeClock()
        val playback = FakePlayback(volume = 0.8f)
        val timer = newTimer(clock, DeadlineStore(), playback)
        assertTrue(timer.startCountdown(1))
        assertEquals(SleepTimerState.Countdown(60_000L, 1), playback.state)
        assertEquals(0.8f, playback.volume, 0.001f)
        clock.advance(50_000L)
        assertEquals(0.8f, playback.volume, 0.001f)
        clock.advance(2_500L)
        assertEquals(0.6f, playback.volume, 0.001f)
        clock.advance(2_500L)
        assertEquals(0.4f, playback.volume, 0.001f)
        clock.advance(4_750L)
        assertEquals(0.02f, playback.volume, 0.001f)
        clock.advance(250L)
        assertEquals(listOf(0f), playback.pauseVolumes)
        assertEquals(0.8f, playback.volume, 0.001f)
        assertEquals(SleepTimerState.Off, playback.state)
        clock.advance(1_000L)
        assertEquals(1, playback.pauseVolumes.size)
    }

    @Test
    fun restoresOriginalVolumeOnCancelOrReplacementAndOnlyOneModeRemainsActive() {
        val clock = FakeClock()
        val store = DeadlineStore()
        val playback = FakePlayback(volume = 0.4f)
        val timer = newTimer(clock, store, playback)
        assertTrue(timer.startCountdown(1))
        clock.advance(55_000L)
        assertEquals(0.2f, playback.volume, 0.001f)
        timer.cancel()
        assertEquals(0.4f, playback.volume, 0.001f)
        assertEquals(SleepTimerState.Off, playback.state)
        assertNull(store.countdown)

        assertTrue(timer.startCountdown(1))
        clock.advance(55_000L)
        timer.setEndMode(SleepTimerState.EndOfCurrent)
        assertEquals(0.4f, playback.volume, 0.001f)
        assertEquals(SleepTimerState.EndOfCurrent, playback.state)
        assertNull(store.countdown)
        timer.setEndMode(SleepTimerState.EndOfQueue)
        assertEquals(SleepTimerState.EndOfQueue, playback.state)
        clock.advance(5_000L)
        assertTrue(playback.pauseVolumes.isEmpty())
        assertFalse(timer.startCountdown(181))
        assertEquals(SleepTimerState.EndOfQueue, playback.state)
        assertTrue(timer.startCountdown(20))
        assertEquals(SleepTimerState.Countdown(1_200_000L, 20), playback.state)
    }

    @Test
    fun aNewInstanceRestoresTheAbsoluteDeadlineAndResumesTheFade() {
        val clock = FakeClock()
        val store = DeadlineStore()
        val oldPlayback = FakePlayback(volume = 0.8f)
        val oldTimer = newTimer(clock, store, oldPlayback)
        assertTrue(oldTimer.startCountdown(1))
        val deadline = store.countdown!!.deadlineMs
        clock.advance(55_000L)
        oldTimer.close()
        assertEquals(0.8f, oldPlayback.volume, 0.001f)
        assertEquals(deadline, store.countdown!!.deadlineMs)
        val playback = FakePlayback(volume = 0.6f)
        newTimer(clock, store, playback).restore()
        assertEquals(SleepTimerState.Countdown(5_000L, 1), playback.state)
        assertEquals(0.3f, playback.volume, 0.001f)
        clock.advance(5_000L)
        assertEquals(listOf(0f), playback.pauseVolumes)
        assertEquals(0.6f, playback.volume, 0.001f)
        assertNull(store.countdown)
    }

    @Test
    fun supersededCallbacksAreIgnoredAndExpiredLegacyDeadlinesAreCleared() {
        val clock = FakeClock()
        val store = DeadlineStore()
        val playback = FakePlayback(volume = 0.9f)
        val timer = newTimer(clock, store, playback)
        assertTrue(timer.startCountdown(1))
        val supersededTick = clock.scheduled!!.callback
        assertTrue(timer.startCountdown(10))
        supersededTick()
        assertEquals(1, clock.schedules.count { !it.cancelled && !it.executed })
        timer.close()

        store.countdown = SleepCountdown(clock.nowMs - 1L, minutes = null)
        val restored = FakePlayback(volume = 0.9f)
        val restoredTimer = newTimer(clock, store, restored)
        restoredTimer.restore()
        assertEquals(SleepTimerState.Off, restored.state)
        assertEquals(0.9f, restored.volume, 0.001f)
        assertEquals(1, restored.pauseVolumes.size)
        assertNull(store.countdown)
        restoredTimer.restore()
        assertEquals(1, restored.pauseVolumes.size)
    }

    @Test
    fun automaticQueueFailureClearsOnlyTheTimerThatRequestedPlayback() {
        val clock = FakeClock()
        val playback = FakePlayback(volume = 0.8f)
        val timer = newTimer(clock, DeadlineStore(), playback)
        val policy = PlaybackEnginePolicy()
        timer.setEndMode(SleepTimerState.EndOfQueue)
        val olderTimer = checkNotNull(timer.endOfQueueRevision)
        val olderLoad = policy.begin("older", playWhenReady = true, sleepQueueRevision = olderTimer)
        val olderSource = checkNotNull(policy.install(olderLoad, "older", "older-location"))
        assertEquals(olderTimer, olderSource.sleepQueueRevision)

        timer.setEndMode(SleepTimerState.EndOfQueue)
        timer.cancelEndOfQueue(olderSource.sleepQueueRevision)
        assertEquals(SleepTimerState.EndOfQueue, playback.state)
        val currentTimer = checkNotNull(timer.endOfQueueRevision)
        val currentLoad = policy.begin("current", playWhenReady = true, sleepQueueRevision = currentTimer)
        val currentSource = checkNotNull(policy.install(currentLoad, "current", "current-location"))
        timer.cancelEndOfQueue(currentSource.sleepQueueRevision)
        assertEquals(SleepTimerState.Off, playback.state)

        assertTrue(timer.startCountdown(1))
        timer.cancelEndOfQueue(currentSource.sleepQueueRevision)
        assertEquals(SleepTimerState.Countdown(60_000L, 1), playback.state)
    }

    @Test
    fun failedPersistencePreservesAnActiveTimerAndCannotPreventExpiry() {
        val clock = FakeClock()
        val store = DeadlineStore()
        val playback = FakePlayback(volume = 0.6f)
        val timer = newTimer(clock, store, playback)
        assertTrue(timer.startCountdown(1))
        val saved = store.countdown
        clock.advance(55_000L)
        assertEquals(1, store.writes)
        store.failWrites = true

        assertFalse(timer.startCountdown(10))
        assertFalse(timer.setEndMode(SleepTimerState.EndOfCurrent))
        assertFalse(timer.cancel())
        assertEquals(SleepTimerState.Countdown(5_000L, 1), playback.state)
        assertEquals(saved, store.countdown)
        assertEquals(0.3f, playback.volume, 0.001f)

        clock.advance(5_000L)
        assertEquals(listOf(0f), playback.pauseVolumes)
        assertEquals(0.6f, playback.volume, 0.001f)
        assertEquals(SleepTimerState.Off, playback.state)
        assertEquals(saved, store.countdown)
        assertFalse(timer.cancel())
        store.failWrites = false
        assertTrue(timer.cancel())
        assertNull(store.countdown)
        val writesAfterCleanup = store.writes
        assertTrue(timer.cancel())
        assertEquals(writesAfterCleanup, store.writes)
    }

    @Test
    fun privateDeadlineFileSurvivesReopenAndAnEmptyRecordOverridesLegacyPreferences() {
        val path = temporary.root.resolve("sleep_timer_deadline").toPath()
        val legacy = SleepCountdown(1_900_000_000_000L, minutes = null)
        val active = SleepCountdown(2_000_000_000_000L, minutes = 20)
        val store = SleepTimerDeadlineFile(path)
        assertEquals(legacy, store.load { legacy })
        assertTrue(store.save(active))
        assertEquals(active, SleepTimerDeadlineFile(path).load { error("The private record must be authoritative") })
        assertTrue(store.save(null))
        assertNull(SleepTimerDeadlineFile(path).load { error("Cancellation must take precedence over legacy values") })

        val directory = temporary.newFolder("unreplaceable")
        directory.resolve("existing").writeText("preserve")
        assertFalse(SleepTimerDeadlineFile(directory.toPath()).save(active))
        assertEquals("preserve", directory.resolve("existing").readText())
        assertEquals(setOf("sleep_timer_deadline", "unreplaceable"), temporary.root.list()!!.toSet())
    }

    private fun newTimer(clock: FakeClock, store: DeadlineStore, output: FakePlayback) = SleepTimer(
        nowMs = { clock.nowMs },
        schedule = clock::schedule,
        readCountdown = { store.countdown },
        writeCountdown = store::write,
        readVolume = { output.volume },
        writeVolume = { output.volume = it },
        publishState = { output.state = it },
        pausePlayback = { output.pauseVolumes.add(output.volume) },
    )

    private class DeadlineStore(var countdown: SleepCountdown? = null) {
        var failWrites = false
        var writes = 0
            private set

        fun write(value: SleepCountdown?): Boolean {
            writes++
            if (failWrites) return false
            countdown = value
            return true
        }
    }

    private class FakePlayback(var volume: Float) {
        var state: SleepTimerState = SleepTimerState.Off
        val pauseVolumes = mutableListOf<Float>()
    }

    private class FakeClock {
        data class Pending(val deadline: Long, val callback: () -> Unit) {
            var cancelled = false
            var executed = false
        }

        var nowMs = 2_000_000_000_000L
            private set
        val schedules = mutableListOf<Pending>()
        val scheduled get() = schedules.singleOrNull { !it.executed && !it.cancelled }

        fun schedule(delayMs: Long, work: () -> Unit): () -> Unit {
            val item = Pending(nowMs + delayMs, work)
            schedules.add(item)
            return { item.cancelled = true }
        }

        fun advance(deltaMs: Long) {
            val until = nowMs + deltaMs
            while (true) {
                val next = scheduled?.takeIf { it.deadline <= until } ?: break
                nowMs = next.deadline
                next.executed = true
                next.callback()
            }
            nowMs = until
        }
    }
}
