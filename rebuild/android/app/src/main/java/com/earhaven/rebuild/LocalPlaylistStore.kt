package com.earhaven.rebuild

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

internal const val LOCAL_PLAYLIST_KEY = "localPlaylists.v1"

/** Separate from the track catalog: corrupt playlists never hide the music library. */
internal class LocalPlaylistStore(private val prefs: SharedPreferences) {
    private var blocked = false

    fun read(): List<LocalPlaylist>? = runCatching {
        check(!blocked)
        if (!prefs.contains(LOCAL_PLAYLIST_KEY)) return@runCatching emptyList()
        val raw = checkNotNull(prefs.getString(LOCAL_PLAYLIST_KEY, null))
        checkSize(raw)
        val parser = JSONTokener(raw)
        val root = parser.nextValue() as JSONObject
        require(parser.nextClean() == '\u0000' && root.get("version") == 1)
        val rows = root.getJSONArray("playlists")
        require(rows.length() <= MAX_LOCAL_PLAYLISTS)
        List(rows.length()) { index ->
            val row = rows.getJSONObject(index)
            val members = row.getJSONArray("trackIds")
            require(members.length() <= MAX_LOCAL_PLAYLIST_MEMBERS)
            LocalPlaylist(
                checkNotNull(LocalPlaylistId.parse(row.get("id") as String)),
                row.get("name") as String,
                List(members.length()) { checkNotNull(LocalTrackId.parse(members.get(it) as String)) },
            )
        }.also(::validate)
    }.getOrElse { blocked = true; null }

    fun save(playlists: List<LocalPlaylist>): Boolean = runCatching {
        check(!blocked)
        validate(playlists)
        val rows = JSONArray()
        playlists.forEach { playlist ->
            val ids = JSONArray()
            playlist.trackIds.forEach { ids.put(it.value) }
            rows.put(JSONObject().put("id", playlist.id.value).put("name", playlist.name).put("trackIds", ids))
        }
        val encoded = JSONObject().put("version", 1).put("playlists", rows).toString()
        checkSize(encoded)
        val committed = runCatching { prefs.edit().putString(LOCAL_PLAYLIST_KEY, encoded).commit() }.getOrDefault(false)
        if (!committed) blocked = true // SharedPreferences can still change its process map.
        committed
    }.getOrDefault(false)

    private fun checkSize(raw: String) {
        require(raw.length <= MAX_LOCAL_PLAYLIST_BYTES && raw.encodeToByteArray().size <= MAX_LOCAL_PLAYLIST_BYTES)
    }

    private fun validate(playlists: List<LocalPlaylist>) {
        require(playlists.size <= MAX_LOCAL_PLAYLISTS)
        require(playlists.map { it.id }.toSet().size == playlists.size)
        require(playlists.map { playlistNameKey(it.name) }.toSet().size == playlists.size)
        playlists.forEach {
            require(playlistDisplayName(it.name) == it.name)
            require(it.trackIds.size <= MAX_LOCAL_PLAYLIST_MEMBERS && it.trackIds.toSet().size == it.trackIds.size)
        }
        // Orphaned IDs are valid in this store. Never look them up by name.
    }
}
