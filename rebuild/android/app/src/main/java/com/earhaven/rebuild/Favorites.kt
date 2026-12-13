package com.earhaven.rebuild

import android.content.Context
import android.content.SharedPreferences
import java.net.URI
import java.net.URISyntaxException

private const val FAVORITES_KEY = "favoriteTrackIds"
private const val MAX_FAVORITES = 96 // Same as the local library capacity.

/** Membership only: this store never opens, retains or deletes a document. */
internal class FavoriteStore(private val preferences: SharedPreferences) {
    constructor(context: Context) : this(context.getSharedPreferences("listening", Context.MODE_PRIVATE))

    fun read(): Set<String> = try {
        snapshot(preferences.getStringSet(FAVORITES_KEY, null).orEmpty())
    } catch (_: ClassCastException) {
        // Ignore a malformed preference without clearing the library or other settings.
        emptySet()
    }

    fun write(ids: Set<String>) {
        preferences.edit().putStringSet(FAVORITES_KEY, snapshot(ids)).apply()
    }

    // The model decides which tracks have a durable grant before saving the result.
    fun toggle(ids: Set<String>, id: String): Set<String> =
        if (id in ids) ids - id else snapshot(ids + id)

    // Copy both ways: SharedPreferences may hand out its internal set, or keep ours.
    private fun snapshot(ids: Set<*>): Set<String> = ids.asSequence()
        .filterIsInstance<String>()
        .filter { id ->
            id.length <= 16_384 && id.startsWith("content://") && try {
                !URI(id).rawAuthority.isNullOrBlank()
            } catch (_: URISyntaxException) {
                false
            }
        }
        .take(MAX_FAVORITES)
        .toCollection(linkedSetOf())
}
