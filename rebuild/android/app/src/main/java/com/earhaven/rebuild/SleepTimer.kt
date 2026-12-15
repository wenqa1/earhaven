package com.earhaven.rebuild

import java.util.concurrent.atomic.AtomicReference

internal val SLEEP_TIMER_PRESETS = listOf(10, 15, 20, 30, 60)
internal const val MAX_SLEEP_TIMER_MINUTES = 180

/** Bounded whole-minute entry. Same ASCII/fullwidth and whitespace policy on both platforms. */
internal fun parseCustomSleepTimerMinutes(raw: String): Int? {
    if (raw.length > 64 || raw.toByteArray(Charsets.UTF_8).size > 64) return null
    val input = raw.trim { it in " \t\r\n\u3000" }
    if (input.length !in 1..3) return null
    var minutes = 0
    for (character in input) {
        val digit = when (character) {
            in '0'..'9' -> character - '0'
            in '０'..'９' -> character - '０'
            else -> return null
        }
        minutes = minutes * 10 + digit
    }
    return minutes.takeIf { it in 1..MAX_SLEEP_TIMER_MINUTES }
}

internal sealed interface SleepTimerPlan {
    data class Countdown(val deadlineMs: Long) : SleepTimerPlan
    data class FinishTrack(val generation: Long) : SleepTimerPlan
    data class FinishQueue(val timer: FinishQueueTimer) : SleepTimerPlan
}

internal data class SleepTimerDecision(val plan: SleepTimerPlan?, val pause: Boolean = false)

internal object SleepTimerReducer {
    fun countdown(nowMs: Long, minutes: Int): SleepTimerPlan.Countdown? {
        if (minutes !in 1..MAX_SLEEP_TIMER_MINUTES || nowMs < 0L) return null
        val duration = minutes * 60_000L
        if (nowMs > Long.MAX_VALUE - duration) return null
        return SleepTimerPlan.Countdown(nowMs + duration)
    }

    fun remainingMs(plan: SleepTimerPlan.Countdown, nowMs: Long): Long =
        (plan.deadlineMs - nowMs.coerceAtLeast(0L)).coerceAtLeast(0L)

    fun retarget(plan: SleepTimerPlan?, generation: Long): SleepTimerPlan? =
        if (plan is SleepTimerPlan.FinishTrack) SleepTimerPlan.FinishTrack(generation) else plan

    /** Pass a generation only for a validated decoder completion, never for a seek or skip. */
    fun observe(plan: SleepTimerPlan?, nowMs: Long, naturalEofGeneration: Long? = null): SleepTimerDecision {
        val ended = when (plan) {
            is SleepTimerPlan.Countdown -> remainingMs(plan, nowMs) == 0L
            is SleepTimerPlan.FinishTrack -> naturalEofGeneration == plan.generation
            is SleepTimerPlan.FinishQueue, null -> false
        }
        return if (ended) SleepTimerDecision(null, pause = true) else SleepTimerDecision(plan)
    }
}

/** A play dispatched before expiry cannot open the gate when its worker turn comes later. */
internal class SleepPlaybackGate(private val elapsedMs: () -> Long) {
    private data class State(val deadline: Long? = null, val blocked: Boolean = false, val revision: Long = 0)
    private val state = AtomicReference(State())

    private fun catchDue(s: State): State =
        if (!s.blocked && s.deadline?.let { elapsedMs() >= it } == true)
            s.copy(blocked = true, revision = s.revision + 1)
        else s

    fun setDeadline(deadline: Long?) {
        state.updateAndGet { catchDue(it).copy(deadline = deadline) }
    }

    fun consumeDeadline(deadline: Long) {
        state.updateAndGet {
            if (it.deadline == deadline) State(blocked = true, revision = it.revision + 1) else it
        }
    }

    fun tokenForDeliberateStart(): Long = state.get().revision

    fun permitDeliberateStart(token: Long) {
        state.updateAndGet { old ->
            val current = catchDue(old)
            if (current.revision == token && current.deadline?.let { elapsedMs() >= it } != true)
                current.copy(blocked = false)
            else current
        }
    }

    // A consumed deadline is cleared, but it must never ramp a blocked output back up.
    val gainDeadline: Long? get() = state.get().let { if (it.blocked) 0L else it.deadline }

    fun permitsAudio(): Boolean = !state.updateAndGet(::catchDue).blocked
}
