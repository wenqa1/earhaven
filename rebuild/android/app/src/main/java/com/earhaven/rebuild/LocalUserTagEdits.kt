package com.earhaven.rebuild

import java.text.Normalizer
import java.util.UUID

internal const val LOCAL_TAG_SCHEMA_VERSION = 1
internal const val MAX_LOCAL_USER_TAGS = 128
internal const val MAX_LOCAL_TAGGED_TRACKS = 256
internal const val MAX_LOCAL_TAG_SELECTION = 128

@JvmInline internal value class LocalUserTagId(val value: UUID) {
    companion object {
        fun parse(raw: String): LocalUserTagId? = runCatching { UUID.fromString(raw) }
            .getOrNull()?.takeIf { it.toString() == raw }?.let { LocalUserTagId(it) }
    }
}
@JvmInline internal value class LocalCreatorId(val value: UUID)
internal data class LocalUserTag(val id: LocalUserTagId, val name: String)
internal data class LocalTrackOrganization(val creatorId: LocalCreatorId? = null, val tagIds: Set<LocalUserTagId> = emptySet())

/** User organization is separate from the catalog, source locators and embedded metadata. */
internal data class LocalTagSnapshot(
    val version: Int = LOCAL_TAG_SCHEMA_VERSION,
    val tags: List<LocalUserTag> = emptyList(),
    val tracks: Map<LocalTrackId, LocalTrackOrganization> = emptyMap(),
) {
    // The caller supplies exact library IDs. Display names and source locations are not identity.
    fun matchesLibraryFilter(selection: LocalUserTagId?, trackId: LocalTrackId?): Boolean =
        selection == null || (trackId != null && tracks[trackId]?.tagIds?.contains(selection) == true)
}

internal sealed interface LocalTagEdit {
    data class Create(val id: LocalUserTagId, val name: String) : LocalTagEdit
    data class Rename(val id: LocalUserTagId, val name: String) : LocalTagEdit
    data class SetMembership(val id: LocalUserTagId, val trackIds: List<LocalTrackId>, val present: Boolean) : LocalTagEdit
}

internal enum class LocalTagIssue {
    UnsupportedVersion, InvalidSnapshot, InvalidName, DuplicateName, IdConflict, MissingTag, TrackNotRetained, EmptySelection, Capacity,
}

internal sealed interface LocalTagEditResult {
    data class Accepted(val snapshot: LocalTagSnapshot, val changed: Boolean) : LocalTagEditResult
    data class Rejected(val issue: LocalTagIssue) : LocalTagEditResult
}

internal object LocalUserTagEdits {
    /** [retained] comes from the durable catalog, independent of current source readability.
     * The caller later verifies revision and persists only accepted, changed snapshots. */
    fun apply(snapshot: LocalTagSnapshot, retained: Set<LocalTrackId>, edit: LocalTagEdit): LocalTagEditResult {
        if (snapshot.version != LOCAL_TAG_SCHEMA_VERSION) return reject(LocalTagIssue.UnsupportedVersion)
        if (!valid(snapshot)) return reject(LocalTagIssue.InvalidSnapshot)
        return when (edit) {
            is LocalTagEdit.Create -> define(snapshot, edit.id, edit.name, create = true)
            is LocalTagEdit.Rename -> define(snapshot, edit.id, edit.name, create = false)
            is LocalTagEdit.SetMembership -> membership(snapshot, retained, edit)
        }
    }

    private fun define(before: LocalTagSnapshot, id: LocalUserTagId, raw: String, create: Boolean): LocalTagEditResult {
        val current = before.tags.firstOrNull { it.id == id }
        if (!create && current == null) return reject(LocalTagIssue.MissingTag)
        val name = displayName(raw) ?: return reject(LocalTagIssue.InvalidName)
        if (current?.name == name) return ok(before)
        if (create && current != null) return reject(LocalTagIssue.IdConflict)
        val key = playlistNameKey(name)
        if (before.tags.any { it.id != id && playlistNameKey(it.name) == key }) return reject(LocalTagIssue.DuplicateName)
        if (create && before.tags.size >= MAX_LOCAL_USER_TAGS) return reject(LocalTagIssue.Capacity)
        return ok(before, before.copy(tags = if (create) before.tags + LocalUserTag(id, name)
            else before.tags.map { if (it.id == id) it.copy(name = name) else it }))
    }

    private fun membership(before: LocalTagSnapshot, retained: Set<LocalTrackId>,
                           edit: LocalTagEdit.SetMembership): LocalTagEditResult {
        if (before.tags.none { it.id == edit.id }) return reject(LocalTagIssue.MissingTag)
        if (edit.trackIds.isEmpty()) return reject(LocalTagIssue.EmptySelection)
        if (edit.trackIds.size > MAX_LOCAL_TAG_SELECTION) return reject(LocalTagIssue.Capacity)
        val selection = edit.trackIds.toSet()
        if (!retained.containsAll(selection)) return reject(LocalTagIssue.TrackNotRetained)
        if (edit.present && before.tracks.size + selection.count { it !in before.tracks } > MAX_LOCAL_TAGGED_TRACKS) {
            return reject(LocalTagIssue.Capacity)
        }
        val rows = before.tracks.toMutableMap()
        var changed = false
        for (track in selection) {
            val previous = rows[track] ?: LocalTrackOrganization()
            if ((edit.id in previous.tagIds) == edit.present) continue
            val tags = if (edit.present) previous.tagIds + edit.id else previous.tagIds - edit.id
            if (previous.creatorId == null && tags.isEmpty()) rows.remove(track)
            else rows[track] = previous.copy(tagIds = tags)
            changed = true
        }
        return if (changed) ok(before, before.copy(tracks = rows.toMap())) else ok(before)
    }

    fun isSupportedSnapshot(snapshot: LocalTagSnapshot): Boolean =
        snapshot.version == LOCAL_TAG_SCHEMA_VERSION && valid(snapshot)

    private fun valid(snapshot: LocalTagSnapshot): Boolean {
        if (snapshot.tags.size > MAX_LOCAL_USER_TAGS || snapshot.tracks.size > MAX_LOCAL_TAGGED_TRACKS) return false
        val ids = HashSet<LocalUserTagId>()
        val keys = HashSet<String>()
        if (!snapshot.tags.all {
                displayName(it.name) == it.name && ids.add(it.id) && keys.add(playlistNameKey(it.name))
            }) return false
        return snapshot.tracks.values.all {
            (it.creatorId != null || it.tagIds.isNotEmpty()) && it.tagIds.size <= ids.size && ids.containsAll(it.tagIds)
        }
    }

    private fun displayName(raw: String): String? {
        val clean = playlistDisplayName(raw) ?: return null
        return playlistDisplayName(Normalizer.normalize(clean, Normalizer.Form.NFC))
    }

    private fun ok(before: LocalTagSnapshot, after: LocalTagSnapshot = before) =
        LocalTagEditResult.Accepted(after, after !== before)
    private fun reject(issue: LocalTagIssue) = LocalTagEditResult.Rejected(issue)
}
