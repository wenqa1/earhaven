package com.earhaven.rebuild

internal enum class LibraryArrangement { Single, WithPlaybackPreview }

/** Use available content space after insets, not the device model or raw screen pixels. */
internal fun libraryArrangement(widthDp: Float, heightDp: Float, fontScale: Float): LibraryArrangement {
    val valid = widthDp.isFinite() && heightDp.isFinite() && fontScale.isFinite() && fontScale > 0
    return if (valid && widthDp >= 840f && heightDp >= 520f && fontScale < 1.5f)
        LibraryArrangement.WithPlaybackPreview else LibraryArrangement.Single
}

internal data class LibraryFilterLine(val first: Int, val widths: List<Int>)

/** Pack exactly three tabs, using measured label and touch widths in real pixels. */
internal fun libraryFilterLines(available: Int, gap: Int, minimums: List<Int>): List<LibraryFilterLine> {
    require(available >= 0 && gap >= 0 && minimums.size == 3 && minimums.all { it > 0 })
    fun room(first: Int, count: Int): Long =
        available.toLong() - (count - 1) * gap.toLong() - minimums.subList(first, first + count).sumOf { it.toLong() }

    fun row(first: Int, count: Int): LibraryFilterLine {
        // Avoid inset mistakes from comparing an SP estimate with a pixel width.
        val capacity = available - (count - 1) * gap
        val min = minimums.subList(first, first + count)
        val equal = capacity / count >= min.max()
        val extra = if (equal) capacity else room(first, count).toInt()
        val widths = List(count) { index ->
            (if (equal) 0 else min[index]) + extra / count + if (index < extra % count) 1 else 0
        }
        return LibraryFilterLine(first, widths)
    }

    fun single(index: Int, full: Boolean) =
        LibraryFilterLine(index, listOf(if (full) available else minimums[index].coerceAtMost(available)))

    if (room(0, 3) >= 0) return listOf(row(0, 3))
    if (room(0, 2) >= 0 && minimums[2] <= available) return listOf(row(0, 2), single(2, false))
    if (room(1, 2) >= 0 && minimums[0] <= available) return listOf(single(0, false), row(1, 2))
    return List(3) { single(it, true) }
}

/** Borrow only the width needed for a label; null keeps equal, wrap-friendly tabs. */
internal fun fittedNavigationWidths(available: Int, minimums: List<Int>): List<Int>? {
    require(available >= 0 && minimums.size == 3 && minimums.all { it > 0 })
    if (minimums.max() <= available / 3 || minimums.sumOf { it.toLong() } > available) return null
    val widths = MutableList(3) { 0 }
    var remaining = available
    // Meet long labels first and keep the remaining cells as equal as possible.
    minimums.indices.sortedByDescending { minimums[it] }.forEachIndexed { index, tab ->
        val width = maxOf(minimums[tab], remaining / (3 - index))
        widths[tab] = width
        remaining -= width
    }
    return widths
}
