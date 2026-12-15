package com.earhaven.rebuild

import kotlin.random.Random

internal enum class PlaybackMode { InOrder, RepeatOne, RepeatQueue, Shuffle }
internal enum class QueuePlacement { Next, End }

/** In-memory lineage minted only for a new committed snapshot. */
internal class PlaybackQueueIdentity

/** Immutable session snapshot of the actual queue order. IDs are opaque IDs, never document locations. */
internal class PlaybackQueue<T : Any> private constructor(
    private val order: List<T>,
    private val index: Int,
    val identity: PlaybackQueueIdentity,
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
        return PlaybackQueue(edited, index, identity)
    }

    fun removeUpcoming(id: T): PlaybackQueue<T> =
        if (order.indexOf(id) <= index) this else PlaybackQueue(order - id, index, identity)

    fun canPlaceUpcoming(id: T): Boolean = order.indexOf(id) !in 0..index

    /** An explicit placement moves a future entry or inserts a new one, never duplicates it.
     * Return null only if insertion would overflow the queue, including parked checkpoint IDs. */
    fun placeUpcoming(id: T, placement: QueuePlacement, parked: Set<T>, capacity: Int): PlaybackQueue<T>? {
        val from = order.indexOf(id)
        if (from in 0..index) return this
        if (from < 0 && (order.toSet() + parked + id).size > capacity) return null
        val edited = order.toMutableList()
        if (from > index) edited.removeAt(from)
        edited.add(if (placement == QueuePlacement.Next) index + 1 else edited.size, id)
        return if (edited == order) this else PlaybackQueue(edited, index, identity)
    }

    private fun manualIndex(direction: Int, mode: PlaybackMode): Int? {
        if (direction != -1 && direction != 1) return null
        val target = index + direction
        if (target in order.indices) return target
        if (mode != PlaybackMode.RepeatQueue || order.size < 2) return null
        return if (direction < 0) order.lastIndex else 0
    }

    fun manualNeighbor(direction: Int, mode: PlaybackMode): T? = manualIndex(direction, mode)?.let(order::get)

    fun step(direction: Int, mode: PlaybackMode = PlaybackMode.InOrder): PlaybackQueue<T>? =
        manualIndex(direction, mode)?.let { PlaybackQueue(order, it, identity) }

    /** Only call after confirming natural completion and giving sleep/interruptions priority. */
    fun afterNaturalEnd(mode: PlaybackMode): PlaybackQueue<T>? = when (mode) {
        PlaybackMode.RepeatOne -> this
        PlaybackMode.RepeatQueue -> PlaybackQueue(order, if (index == order.lastIndex) 0 else index + 1, identity)
        PlaybackMode.InOrder, PlaybackMode.Shuffle -> step(1)
    }

    /** Explicit mode selection only. The current and earlier entries keep their positions. */
    fun shuffledUpcoming(seed: Long): PlaybackQueue<T> {
        val random = Random(seed)
        return shuffledUpcoming { random.nextInt(it) }
    }

    internal fun shuffledUpcoming(pick: (Int) -> Int): PlaybackQueue<T> {
        val start = index + 1
        if (order.size - start < 2) return this
        val shuffled = order.toMutableList()
        for (last in order.lastIndex downTo start + 1) {
            val count = last - start + 1
            val offset = pick(count)
            require(offset in 0 until count)
            val to = start + offset
            val saved = shuffled[to]
            shuffled[to] = shuffled[last]
            shuffled[last] = saved
        }
        return if (shuffled == order) this else PlaybackQueue(shuffled, index, identity)
    }

    fun without(id: T): PlaybackQueue<T>? {
        val removed = order.indexOf(id)
        return when {
            removed < 0 -> this
            removed == index -> null
            else -> PlaybackQueue(order - id, if (removed < index) index - 1 else index, identity)
        }
    }

    companion object {
        fun <T : Any> from(visible: List<T>, selected: T): PlaybackQueue<T>? {
            val order = visible.distinct()
            val index = order.indexOf(selected)
            return if (index >= 0) PlaybackQueue(order, index, PlaybackQueueIdentity()) else null
        }
    }
}
