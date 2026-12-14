package com.earhaven.rebuild

import java.text.Normalizer
import java.util.Locale

/** Match normalized terms across embedded tags and the original filename. */
internal class LibrarySearch(query: String) {
    private val words = canonical(query).split(Regex("\\s+")).filter { it.isNotEmpty() }
    val isEmpty: Boolean get() = words.isEmpty()

    fun matches(filename: String, tags: LocalTrackTags? = null): Boolean {
        if (isEmpty) return true
        val searchable = listOfNotNull(filename, tags?.title, tags?.artist, tags?.album).map(::canonical)
        return words.all { word -> searchable.any { word in it } }
    }

    private fun canonical(value: String): String =
        Normalizer.normalize(value.trim(), Normalizer.Form.NFKC).lowercase(Locale.ROOT)
}
