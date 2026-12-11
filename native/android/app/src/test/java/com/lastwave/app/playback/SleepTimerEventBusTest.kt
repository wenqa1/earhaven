package com.lastwave.app.playback

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SleepTimerEventBusTest {
    @Test
    fun `every timer change reaches the collector in order`() = runTest {
        val bus = SleepTimerEventBus()
        val received = mutableListOf<SleepTimerEvent>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { bus.events.toList(received) }

        bus.emit(SleepTimerEvent.Set(10))
        bus.emit(SleepTimerEvent.Set(minutes = null))
        bus.emit(SleepTimerEvent.Cancelled)
        bus.emit(SleepTimerEvent.Expired)
        runCurrent()

        assertThat(received).containsExactly(
            SleepTimerEvent.Set(10),
            SleepTimerEvent.Set(minutes = null),
            SleepTimerEvent.Cancelled,
            SleepTimerEvent.Expired,
        ).inOrder()
    }
}