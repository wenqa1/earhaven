package com.lastwave.app.ui.player

import com.lastwave.app.R
import com.lastwave.app.playback.SleepTimerEvent

/**
 * Builds the TalkBack announcement for a sleep-timer change. [resolve] gets a string
 * resource id plus its format arguments, which keeps the selection logic testable
 * without loading Android resources. [stopAfterTrack] disambiguates the two
 * minute-less modes.
 */
internal fun SleepTimerEvent.announcementText(
    stopAfterTrack: Boolean = false,
    resolve: (resId: Int, formatArgs: List<Any>) -> String,
): String = when (this) {
    is SleepTimerEvent.Set -> {
        val detail = if (minutes != null) {
            resolve(R.string.menu_timer_minutes, listOf(minutes))
        } else {
            // Null minutes: an end-of-playback timer. Queue end announces
            // its own status; stop-after-track has no minutes to speak, so it
            // falls back to the panel's "set to stop after the current track"
            // line rather than claiming the queue-end mode.
            resolve(
                if (stopAfterTrack) R.string.earhaven_timer_stop_after_track_active else R.string.earhaven_timer_queue_active,
                emptyList(),
            )
        }
        resolve(R.string.earhaven_timer_set_announce, listOf(detail))
    }
    SleepTimerEvent.Cancelled -> resolve(R.string.earhaven_timer_cancelled_announce, emptyList())
    SleepTimerEvent.Expired -> resolve(R.string.earhaven_timer_finished_announce, emptyList())
}