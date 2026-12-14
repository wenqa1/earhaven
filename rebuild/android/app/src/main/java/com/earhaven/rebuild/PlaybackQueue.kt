package com.earhaven.rebuild

/** Immutable, non-looping session snapshot. IDs are opaque IDs, never document locations. */
internal class PlaybackQueue<T : Any> private constructor(
    private val order: List<T>,
    private val index: Int,
) {
    val orderedIds: List<T> get() = order.toList()
    val current: T get() = order[index]
    val previous: T? get() = order.getOrNull(index - 1)
    val next: T? get() = order.getOrNull(index + 1)
    val upcoming: List<T> get() = order.drop(index + 1)

    // Resolve by stable ID against this snapshot, not a row index captured before a skip.
    fun moveUpcoming(id: T, direction: Int): PlaybackQueue<T> {
        if (direction != -1 && direction != 1) return this
        val from = order.indexOf(id)
        val to = from + direction
        if (from <= index || to <= index || to >= order.size) return this
        val edited = order.toMutableList()
        edited.add(to, edited.removeAt(from))
        return PlaybackQueue(edited, index)
    }

    fun removeUpcoming(id: T): PlaybackQueue<T> =
        if (order.indexOf(id) <= index) this else PlaybackQueue(order - id, index)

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
