package com.lastwave.app.ui.player

import com.google.common.truth.Truth.assertThat
import com.lastwave.app.R
import com.lastwave.app.playback.SleepTimerEvent
import org.junit.Test

class SleepTimerAnnouncementTest {
    @Test
    fun `a countdown announces the chosen duration`() {
        val calls = mutableListOf<Pair<Int, List<Any>>>()

        val text = SleepTimerEvent.Set(10).announcementText(resolve = resolver(calls))

        assertThat(calls).containsExactly(
            R.string.menu_timer_minutes to listOf<Any>(10),
            R.string.earhaven_timer_set_announce to listOf<Any>("10 minutes"),
        ).inOrder()
        assertThat(text).isEqualTo("Sleep timer set: 10 minutes")
    }

    @Test
    fun `a queue-end timer announces the queue mode instead of a duration`() {
        val calls = mutableListOf<Pair<Int, List<Any>>>()

        val text = SleepTimerEvent.Set(minutes = null).announcementText(resolve = resolver(calls))

        assertThat(calls).containsExactly(
            R.string.earhaven_timer_queue_active to emptyList<Any>(),
            R.string.earhaven_timer_set_announce to listOf<Any>("Stop when the queue ends"),
        ).inOrder()
        assertThat(text).isEqualTo("Sleep timer set: Stop when the queue ends")
    }

    @Test
    fun `a stop-after-track timer announces its own mode instead of the queue mode`() {
        val calls = mutableListOf<Pair<Int, List<Any>>>()

        val text = SleepTimerEvent.Set(minutes = null)
            .announcementText(stopAfterTrack = true, resolve = resolver(calls))

        assertThat(calls).containsExactly(
            R.string.earhaven_timer_stop_after_track_active to emptyList<Any>(),
            R.string.earhaven_timer_set_announce to listOf<Any>("Stop after the current track"),
        ).inOrder()
        assertThat(text).isEqualTo("Sleep timer set: Stop after the current track")
    }

    @Test
    fun `cancellation and expiry use their own announcements`() {
        val cancelCalls = mutableListOf<Pair<Int, List<Any>>>()
        assertThat(SleepTimerEvent.Cancelled.announcementText(resolve = resolver(cancelCalls)))
            .isEqualTo("Sleep timer cancelled")
        assertThat(cancelCalls).containsExactly(
            R.string.earhaven_timer_cancelled_announce to emptyList<Any>(),
        )

        val expiredCalls = mutableListOf<Pair<Int, List<Any>>>()
        assertThat(SleepTimerEvent.Expired.announcementText(resolve = resolver(expiredCalls)))
            .isEqualTo("Sleep timer finished, playback paused")
        assertThat(expiredCalls).containsExactly(
            R.string.earhaven_timer_finished_announce to emptyList<Any>(),
        )
    }

    private fun resolver(
        calls: MutableList<Pair<Int, List<Any>>>,
    ): (Int, List<Any>) -> String = { resId, formatArgs ->
        calls += resId to formatArgs
        when (resId) {
            R.string.menu_timer_minutes -> "${formatArgs.single()} minutes"
            R.string.earhaven_timer_queue_active -> "Stop when the queue ends"
            R.string.earhaven_timer_stop_after_track_active -> "Stop after the current track"
            R.string.earhaven_timer_set_announce -> "Sleep timer set: ${formatArgs.single()}"
            R.string.earhaven_timer_cancelled_announce -> "Sleep timer cancelled"
            R.string.earhaven_timer_finished_announce -> "Sleep timer finished, playback paused"
            else -> error("Unexpected string resource id $resId")
        }
    }
}