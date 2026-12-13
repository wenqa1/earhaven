package com.earhaven.rebuild

import java.text.Normalizer
import java.util.Locale

/** Match filename words without altering track metadata or depending on the selected language. */
internal class LibrarySearch(query: String) {
    private val words = canonical(query).split(Regex("\\s+")).filter { it.isNotEmpty() }
    val isEmpty: Boolean get() = words.isEmpty()

    fun matches(title: String): Boolean {
        if (isEmpty) return true
        val searchable = canonical(title)
        return words.all(searchable::contains)
    }

    private fun canonical(value: String): String =
        Normalizer.normalize(value.trim(), Normalizer.Form.NFKC).lowercase(Locale.ROOT)
}
