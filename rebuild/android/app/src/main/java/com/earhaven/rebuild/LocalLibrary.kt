package com.earhaven.rebuild

import android.content.SharedPreferences
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

internal const val MAX_LOCAL_TRACKS = 96
internal const val LOCAL_LIBRARY_KEY = "localLibrary.v1"
private const val LEGACY_TRACKS = "tracks"
private const val LEGACY_FAVORITES = "favoriteTrackIds"

@JvmInline
internal value class LocalTrackId private constructor(val value: String) {
    companion object {
        fun create(): LocalTrackId = LocalTrackId(UUID.randomUUID().toString())
        fun parse(value: String): LocalTrackId? =
            runCatching { UUID.fromString(value) }.getOrNull()
                ?.takeIf { it.toString() == value }
                ?.let { LocalTrackId(value) }
    }
}

// Persisted references only; the app never owns the referenced document.
internal data class LocalTrackReference(val id: LocalTrackId, val uri: String, val title: String)
internal data class LocalLibrarySnapshot(
    val tracks: List<LocalTrackReference> = emptyList(),
    val favorites: Set<LocalTrackId> = emptySet(),
)

internal fun validLocalAudioReference(uri: String): Boolean {
    if (uri.length > 16_384 || !uri.startsWith("content://") || uri.any { it.isISOControl() }) return false
    val authority = uri.substring(10).takeWhile { it != '/' && it != '?' && it != '#' }
    return authority.isNotEmpty() && authority.none { it.isWhitespace() }
}

/** One disk-committed value prevents the library and its favorite links from drifting.
 *  Call on an I/O dispatcher; the process model serializes mutations.
 */
internal class LocalLibraryStore(
    private val preferences: SharedPreferences,
    private val legacy: SharedPreferences = preferences,
    private val newId: () -> LocalTrackId = { LocalTrackId.create() },
) {
    private var blocked = false

    fun read(): LocalLibrarySnapshot? = runCatching {
        check(!blocked)
        // Once v1 exists it wins: falling back on corrupt/future data could resurrect old references.
        if (preferences.contains(LOCAL_LIBRARY_KEY)) {
            return@runCatching decode(checkNotNull(preferences.getString(LOCAL_LIBRARY_KEY, null)))
        }
        val legacyTracks = legacy.contains(LEGACY_TRACKS)
        val legacyFavorites = legacy.contains(LEGACY_FAVORITES)
        if (!legacyTracks && !legacyFavorites) return@runCatching LocalLibrarySnapshot()
        val rows = parse(legacy.getString(LEGACY_TRACKS, "[]") ?: "[]") as JSONArray
        val favorites = legacy.getStringSet(LEGACY_FAVORITES, null).orEmpty()
        require(rows.length() <= MAX_LOCAL_TRACKS)
        val references = List(rows.length()) { index ->
            val row = rows.getJSONObject(index)
            LocalTrackReference(newId(), row.string("uri"), row.string("title"))
        }
        val mapped = references.filter { it.uri in favorites }.mapTo(linkedSetOf()) { it.id }
        val migrated = LocalLibrarySnapshot(references, mapped)
        // Leave v0 bytes untouched. IDs are published only after commit succeeds.
        check(save(migrated))
        migrated
    }.getOrElse { blocked = true; null }

    fun save(snapshot: LocalLibrarySnapshot): Boolean = runCatching {
        check(!blocked)
        validate(snapshot)
        val rows = JSONArray()
        snapshot.tracks.forEach {
            rows.put(JSONObject().put("id", it.id.value).put("uri", it.uri).put("title", it.title))
        }
        val favorites = JSONArray()
        snapshot.favorites.forEach { favorites.put(it.value) }
        val encoded = JSONObject().put("version", 1).put("tracks", rows).put("favorites", favorites)
        // SharedPreferences publishes to memory before attempting disk. Never trust that
        // in-process map after a failed commit; reopening the process reads the actual disk.
        val committed = runCatching {
            preferences.edit().putString(LOCAL_LIBRARY_KEY, encoded.toString()).commit()
        }.getOrDefault(false)
        if (!committed) blocked = true
        committed
    }.getOrDefault(false)

    private fun decode(encoded: String): LocalLibrarySnapshot {
        val root = parse(encoded) as JSONObject
        require(root.get("version") == 1)
        val rows = root.getJSONArray("tracks")
        val ids = root.getJSONArray("favorites")
        require(rows.length() <= MAX_LOCAL_TRACKS && ids.length() <= MAX_LOCAL_TRACKS)
        val snapshot = LocalLibrarySnapshot(
            tracks = List(rows.length()) { index ->
                val row = rows.getJSONObject(index)
                LocalTrackReference(parseId(row.string("id")), row.string("uri"), row.string("title"))
            },
            favorites = List(ids.length()) { parseId(ids.get(it) as String) }.toSet(),
        )
        require(snapshot.favorites.size == ids.length())
        validate(snapshot)
        return snapshot
    }

    private fun validate(snapshot: LocalLibrarySnapshot) {
        require(snapshot.tracks.size <= MAX_LOCAL_TRACKS)
        val ids = snapshot.tracks.mapTo(mutableSetOf()) { it.id }
        val uris = snapshot.tracks.mapTo(mutableSetOf()) { it.uri }
        require(ids.size == snapshot.tracks.size && uris.size == snapshot.tracks.size)
        require(ids.containsAll(snapshot.favorites))
        require(snapshot.tracks.all { validLocalAudioReference(it.uri) && it.title.isNotBlank() })
    }

    private fun parse(value: String): Any {
        val tokens = JSONTokener(value)
        val decoded = tokens.nextValue()
        require(tokens.nextClean() == '\u0000')
        return decoded
    }

    private fun JSONObject.string(key: String): String = get(key) as String
    private fun parseId(value: String): LocalTrackId = checkNotNull(LocalTrackId.parse(value))
}
