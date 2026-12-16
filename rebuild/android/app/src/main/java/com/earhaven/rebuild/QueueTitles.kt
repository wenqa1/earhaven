package com.earhaven.rebuild

/** Presentation only. A title can be shared by multiple files and must never identify a row. */
internal class QueueTitles(private val byId: Map<LocalTrackId, String>) {
    private val counts = byId.values.groupingBy { it }.eachCount()

    fun title(id: LocalTrackId): String = byId.getValue(id)

    fun detail(id: LocalTrackId, filename: String): String? {
        val title = title(id)
        if (title == filename) return null
        return filename.takeIf { counts.getValue(title) > 1 || title != audioDisplayTitle(filename, null) }
    }
}
