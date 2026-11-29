package com.pcxx.earhaven.nativeapp

import android.content.SharedPreferences
import android.os.Handler

internal const val SET_SLEEP_TIMER_ACTION = "com.pcxx.earhaven.nativeapp.SET_SLEEP_TIMER"
internal const val CANCEL_SLEEP_TIMER_ACTION = "com.pcxx.earhaven.nativeapp.CANCEL_SLEEP_TIMER"
internal const val EXTRA_SLEEP_TIMER_MINUTES = "sleep_timer_minutes"

internal fun sleepTimerDurationMs(minutes: Int): Long? = when (minutes) {
    15, 30, 60 -> minutes * 60_000L
    else -> null
}

/**
 * A persisted wall-clock countdown. Each owner drives its own display or playback callback.
 * The playback service owns the callback that pauses audio, while the model updates the UI.
 */
internal class SleepTimer(
    private val preferences: SharedPreferences,
    private val handler: Handler,
    private val nowMs: () -> Long = { System.currentTimeMillis() },
    private val onTick: (Long) -> Unit,
    private val onFinished: () -> Unit,
) {
    companion object {
        const val PREFERENCES_NAME = "earhaven_sleep_timer"

        private const val KEY_DEADLINE_MS = "deadline_ms"
        private const val TICK_INTERVAL_MS = 1_000L
    }

    private var deadlineMs = 0L

    private val ticker = object : Runnable {
        override fun run() {
            publishRemaining()
        }
    }

    val remainingMs: Long
        get() = if (deadlineMs == 0L) 0L else (deadlineMs - nowMs()).coerceAtLeast(0L)

    fun start(durationMs: Long) {
        if (durationMs <= 0L) {
            cancel()
            return
        }
        handler.removeCallbacks(ticker)
        deadlineMs = nowMs() + durationMs
        preferences.edit().putLong(KEY_DEADLINE_MS, deadlineMs).apply()
        publishRemaining()
    }

    fun restore() {
        handler.removeCallbacks(ticker)
        deadlineMs = preferences.getLong(KEY_DEADLINE_MS, 0L)
        if (deadlineMs == 0L) {
            onTick(0L)
            return
        }
        publishRemaining()
    }

    fun cancel() {
        handler.removeCallbacks(ticker)
        deadlineMs = 0L
        preferences.edit().remove(KEY_DEADLINE_MS).apply()
        onTick(0L)
    }

    fun close() {
        handler.removeCallbacks(ticker)
    }

    private fun publishRemaining() {
        val remaining = remainingMs
        if (remaining == 0L) {
            val wasActive = deadlineMs != 0L
            deadlineMs = 0L
            preferences.edit().remove(KEY_DEADLINE_MS).apply()
            onTick(0L)
            if (wasActive) onFinished()
            return
        }
        onTick(remaining)
        handler.postDelayed(ticker, minOf(TICK_INTERVAL_MS, remaining))
    }
}
