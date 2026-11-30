package com.pcxx.earhaven.nativeapp

import com.pcxx.earhaven.nativeapp.domain.SleepTimerState

internal const val SET_SLEEP_TIMER_ACTION = "com.pcxx.earhaven.nativeapp.SET_SLEEP_TIMER"
internal const val CANCEL_SLEEP_TIMER_ACTION = "com.pcxx.earhaven.nativeapp.CANCEL_SLEEP_TIMER"
internal const val EXTRA_SLEEP_TIMER_MINUTES = "sleep_timer_minutes"
internal const val EXTRA_SLEEP_TIMER_END = "sleep_timer_end"
internal const val SLEEP_TIMER_END_CURRENT = "current"
internal const val SLEEP_TIMER_END_QUEUE = "queue"

internal fun sleepTimerDurationMs(minutes: Int): Long? = minutes.takeIf { it in 1..180 }?.times(60_000L)

internal data class SleepCountdown(val deadlineMs: Long, val minutes: Int?)

/** The playback service owns the timer and all changes occur on its player thread. */
internal class SleepTimer(
    private val nowMs: () -> Long,
    private val schedule: (delayMs: Long, tick: () -> Unit) -> (() -> Unit),
    private val readCountdown: () -> SleepCountdown?,
    private val writeCountdown: (SleepCountdown?) -> Boolean,
    private val readVolume: () -> Float,
    private val writeVolume: (Float) -> Unit,
    private val publishState: (SleepTimerState) -> Unit,
    private val pausePlayback: () -> Unit,
) {
    companion object {
        const val PREFERENCES_NAME = "earhaven_sleep_timer"
        const val KEY_DEADLINE_MS = "deadline_ms"
        const val KEY_MINUTES = "minutes"
        private const val FADE_DURATION_MS = 10_000L
        private const val FADE_TICK_MS = 250L
        private const val DISPLAY_TICK_MS = 1_000L
    }

    private var countdown: SleepCountdown? = null
    private var mayHaveSavedCountdown = false
    private var cancelTick: (() -> Unit)? = null
    private var revision = 0L
    private var originalVolume: Float? = null
    var state: SleepTimerState = SleepTimerState.Off
        private set
    val endOfQueueRevision: Long?
        get() = revision.takeIf { state == SleepTimerState.EndOfQueue }

    fun cancelEndOfQueue(expectedRevision: Long?) {
        if (expectedRevision != null && expectedRevision == endOfQueueRevision) cancel()
    }

    fun startCountdown(minutes: Int): Boolean {
        val duration = sleepTimerDurationMs(minutes) ?: return false
        val selected = SleepCountdown(nowMs() + duration, minutes)
        // A failed write may still change the preferences cache. Force a later clear if needed.
        mayHaveSavedCountdown = true
        if (!writeCountdown(selected)) return false
        resetCountdown()
        countdown = selected
        tick(selected)
        return true
    }

    fun setEndMode(mode: SleepTimerState): Boolean {
        require(mode == SleepTimerState.EndOfCurrent || mode == SleepTimerState.EndOfQueue)
        if (!clearSavedCountdown()) return false
        resetCountdown()
        publish(mode)
        return true
    }

    fun restore() {
        resetCountdown()
        val saved = readCountdown()
        mayHaveSavedCountdown = saved != null
        countdown = saved
        if (saved == null) publish(SleepTimerState.Off) else tick(saved)
    }

    fun cancel(): Boolean {
        if (!clearSavedCountdown()) return false
        turnOff()
        return true
    }

    private fun clearSavedCountdown(): Boolean {
        if (!mayHaveSavedCountdown) return true
        if (!writeCountdown(null)) return false
        mayHaveSavedCountdown = false
        return true
    }

    fun close() = resetCountdown()

    /** Check the wall clock again before accepting playback or an automatic continuation. */
    fun expireIfDue(): Boolean {
        val selected = countdown ?: return false
        if (nowMs() < selected.deadlineMs) return false
        finishCountdown()
        return true
    }

    private fun tick(selected: SleepCountdown) {
        val remaining = selected.deadlineMs - nowMs()
        if (remaining <= 0L) {
            finishCountdown()
            return
        }
        val beforeFade = remaining - FADE_DURATION_MS
        val delay = if (beforeFade > 0L) {
            restoreVolume()
            minOf(DISPLAY_TICK_MS, beforeFade)
        } else {
            val base = originalVolume ?: readVolume().also { originalVolume = it }
            writeVolume(base * (remaining.toFloat() / FADE_DURATION_MS))
            minOf(FADE_TICK_MS, remaining)
        }
        publish(SleepTimerState.Countdown(remaining, selected.minutes))
        val scheduledRevision = revision
        cancelTick = schedule(delay) {
            if (scheduledRevision == revision) tick(selected)
        }
    }

    private fun finishCountdown() {
        if (originalVolume != null) writeVolume(0f)
        // Clear first because pausing can synchronously dispatch player events.
        countdown = null
        pausePlayback()
        turnOff()
        clearSavedCountdown()
    }

    private fun turnOff() {
        resetCountdown()
        publish(SleepTimerState.Off)
    }

    private fun resetCountdown() {
        revision++
        cancelTick?.invoke()
        cancelTick = null
        countdown = null
        restoreVolume()
    }

    private fun restoreVolume() {
        val base = originalVolume ?: return
        originalVolume = null
        writeVolume(base)
    }

    private fun publish(value: SleepTimerState) {
        state = value
        publishState(value)
    }
}
