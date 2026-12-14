package com.earhaven.rebuild

import java.text.Normalizer
import java.util.Locale
import java.util.UUID

internal const val MAX_LOCAL_PLAYLISTS = 48
internal const val MAX_LOCAL_PLAYLIST_MEMBERS = 128
internal const val MAX_LOCAL_PLAYLIST_BYTES = 256 * 1024

@JvmInline
internal value class LocalPlaylistId private constructor(val value: String) {
    companion object {
        fun create() = LocalPlaylistId(UUID.randomUUID().toString())
        fun parse(value: String): LocalPlaylistId? = runCatching { UUID.fromString(value) }
            .getOrNull()?.takeIf { it.toString() == value }?.let { LocalPlaylistId(value) }
    }
}

internal data class LocalPlaylist(val id: LocalPlaylistId, val name: String, val trackIds: List<LocalTrackId> = emptyList())
internal enum class LocalPlaylistIssue { InvalidName, DuplicateName, Limit, MissingPlaylist, TrackNotSaved, AlreadyMember, Storage, Changed }
internal sealed interface LocalPlaylistEdit {
    data class Accepted(val playlists: List<LocalPlaylist>, val id: LocalPlaylistId) : LocalPlaylistEdit
    data class Rejected(val issue: LocalPlaylistIssue) : LocalPlaylistEdit
}

private val playlistSpaces = Regex("\\p{Zs}+")

internal fun playlistDisplayName(raw: String): String? {
    if (raw.length > 320 || raw.codePoints().anyMatch {
            it in 0xD800..0xDFFF || Character.isISOControl(it) ||
                Character.getType(it) == Character.LINE_SEPARATOR.toInt() ||
                Character.getType(it) == Character.PARAGRAPH_SEPARATOR.toInt() ||
                it != 0x200C && it != 0x200D && Character.getType(it) == Character.FORMAT.toInt()
        }
    ) return null
    val name = raw.replace(playlistSpaces, " ").trim()
    if (name.codePointCount(0, name.length) !in 1..80 ||
        name.codePoints().noneMatch { !Character.isWhitespace(it) && Character.getType(it) != Character.FORMAT.toInt() }
    ) return null
    return name
}

internal fun playlistNameKey(name: String): String =
    Normalizer.normalize(Normalizer.normalize(name, Normalizer.Form.NFC).lowercase(Locale.ROOT), Normalizer.Form.NFC)

internal object LocalPlaylistRules {
    private fun reject(issue: LocalPlaylistIssue) = LocalPlaylistEdit.Rejected(issue)

    fun create(rows: List<LocalPlaylist>, input: String): LocalPlaylistEdit {
        val name = playlistDisplayName(input) ?: return reject(LocalPlaylistIssue.InvalidName)
        val key = playlistNameKey(name)
        if (rows.any { playlistNameKey(it.name) == key }) return reject(LocalPlaylistIssue.DuplicateName)
        if (rows.size >= MAX_LOCAL_PLAYLISTS) return reject(LocalPlaylistIssue.Limit)
        val id = LocalPlaylistId.create()
        return LocalPlaylistEdit.Accepted(rows + LocalPlaylist(id, name), id)
    }

    fun rename(rows: List<LocalPlaylist>, id: LocalPlaylistId, input: String): LocalPlaylistEdit {
        val original = rows.firstOrNull { it.id == id } ?: return reject(LocalPlaylistIssue.MissingPlaylist)
        val name = playlistDisplayName(input) ?: return reject(LocalPlaylistIssue.InvalidName)
        val key = playlistNameKey(name)
        if (rows.any { it.id != id && playlistNameKey(it.name) == key }) return reject(LocalPlaylistIssue.DuplicateName)
        return replace(rows, original.copy(name = name))
    }

    fun add(rows: List<LocalPlaylist>, id: LocalPlaylistId, track: LocalTrackId, retained: Boolean): LocalPlaylistEdit {
        val original = rows.firstOrNull { it.id == id } ?: return reject(LocalPlaylistIssue.MissingPlaylist)
        if (!retained) return reject(LocalPlaylistIssue.TrackNotSaved)
        if (track in original.trackIds) return reject(LocalPlaylistIssue.AlreadyMember)
        if (original.trackIds.size >= MAX_LOCAL_PLAYLIST_MEMBERS) return reject(LocalPlaylistIssue.Limit)
        return replace(rows, original.copy(trackIds = original.trackIds + track))
    }

    fun remove(rows: List<LocalPlaylist>, id: LocalPlaylistId, track: LocalTrackId): LocalPlaylistEdit {
        val original = rows.firstOrNull { it.id == id } ?: return reject(LocalPlaylistIssue.MissingPlaylist)
        return replace(rows, original.copy(trackIds = original.trackIds - track))
    }

    fun move(
        rows: List<LocalPlaylist>, id: LocalPlaylistId, member: LocalTrackId,
        expectedNeighbor: LocalTrackId, direction: Int,
    ): LocalPlaylistEdit {
        val original = rows.firstOrNull { it.id == id } ?: return reject(LocalPlaylistIssue.MissingPlaylist)
        if (direction != -1 && direction != 1) return reject(LocalPlaylistIssue.Changed)
        val from = original.trackIds.indexOf(member)
        if (from < 0) return reject(LocalPlaylistIssue.Changed)
        val to = from + direction
        if (original.trackIds.getOrNull(to) != expectedNeighbor) return reject(LocalPlaylistIssue.Changed)
        val order = original.trackIds.toMutableList()
        order[to] = member
        order[from] = expectedNeighbor
        return replace(rows, original.copy(trackIds = order))
    }

    fun delete(rows: List<LocalPlaylist>, id: LocalPlaylistId, confirmedName: String): LocalPlaylistEdit {
        val existing = rows.firstOrNull { it.id == id } ?: return reject(LocalPlaylistIssue.MissingPlaylist)
        if (existing.name != confirmedName) return reject(LocalPlaylistIssue.Changed)
        return LocalPlaylistEdit.Accepted(rows.filterNot { it.id == id }, id)
    }

    private fun replace(rows: List<LocalPlaylist>, playlist: LocalPlaylist) = LocalPlaylistEdit.Accepted(
        rows.map { if (it.id == playlist.id) playlist else it }, playlist.id,
    )
}
