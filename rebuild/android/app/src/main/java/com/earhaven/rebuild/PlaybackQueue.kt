package com.earhaven.rebuild

/** Immutable, non-looping session snapshot. IDs are document URIs, never file names. */
internal class PlaybackQueue<T : Any> private constructor(
    private val order: List<T>,
    private val index: Int,
) {
    val current: T get() = order[index]
    val previous: T? get() = order.getOrNull(index - 1)
    val next: T? get() = order.getOrNull(index + 1)

    fun step(direction: Int): PlaybackQueue<T>? {
        if (direction != -1 && direction != 1) return null
        val target = index + direction
        return if (target in order.indices) PlaybackQueue(order, target) else null
    }

    fun without(id: T): PlaybackQueue<T>? {
        val removed = order.indexOf(id)
        return when {
            removed < 0 -> this
            removed == index -> null
            else -> PlaybackQueue(order - id, if (removed < index) index - 1 else index)
        }
    }

    companion object {
        fun <T : Any> from(visible: List<T>, selected: T): PlaybackQueue<T>? {
            val order = visible.distinct()
            val index = order.indexOf(selected)
            return if (index >= 0) PlaybackQueue(order, index) else null
        }
    }
}
