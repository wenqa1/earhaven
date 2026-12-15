package com.earhaven.rebuild

/** Worker-local, monotonic attenuation. Never changes the user's gain or requests playback. */
internal class CountdownFade {
    data class Frame(val factor: Float, val delayMs: Long?)
    private data class Recovery(val began: Long, val from: Float)

    private var factor = 1f
    private var recovery: Recovery? = null
    private var dueAt: Long? = null

    fun reset() {
        factor = 1f
        recovery = null
        dueAt = null
    }

    fun isDue(nowMs: Long): Boolean = dueAt?.let { nowMs >= it } == true

    fun sample(nowMs: Long, deadlineMs: Long?): Frame {
        val now = nowMs.coerceAtLeast(0L)
        val left = deadlineMs?.let { if (it <= now) 0L else it - now }
        // One wake at the start of the window, no periodic work for a distant deadline.
        var delay = left?.minus(WINDOW_MS)
        if (left != null && left <= WINDOW_MS) {
            recovery = null
            factor = left.toFloat() / WINDOW_MS
            delay = left.takeIf { it > 0L }?.coerceAtMost(100L)
        } else if (factor < 1f) {
            // Cancel or replace during playback: ease back from the last applied level.
            val ramp = recovery ?: Recovery(now, factor).also { recovery = it }
            val elapsed = (now - ramp.began).coerceIn(0L, RETURN_MS)
            if (elapsed == RETURN_MS) {
                factor = 1f
                recovery = null
            } else {
                factor = ramp.from + (1f - ramp.from) * (elapsed.toFloat() / RETURN_MS)
                delay = minOf(delay ?: Long.MAX_VALUE, RETURN_MS - elapsed, 20L)
            }
        }
        dueAt = delay?.let { now + it.coerceAtMost(Long.MAX_VALUE - now) }
        return Frame(factor, delay)
    }

    private companion object {
        const val WINDOW_MS = 10_000L
        const val RETURN_MS = 500L
    }
}
