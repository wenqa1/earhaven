package com.lastwave.app.data.localmusic

import kotlinx.serialization.Serializable
import java.net.URI
import java.net.URISyntaxException

@Serializable
internal enum class LocalCategoryKind { CREATOR, TAG }

@Serializable
internal data class LocalCategory(
    val id: String,
    val kind: LocalCategoryKind,
    val name: String,
    val coverUri: String? = null,
)

@Serializable
internal data class LocalTrackCategories(
    val creatorId: String? = null,
    val tagIds: Set<String> = emptySet(),
)

internal data class LocalCategoryEdit(
    val replaceCreator: Boolean,
    val creatorId: String?,
    val tagChanges: Map<String, Boolean>,
)

@Serializable
internal data class LocalLibraryCategories(
    val groups: List<LocalCategory> = listOf(
        LocalCategory("soft-voice", LocalCategoryKind.TAG, "甜耳"),
        LocalCategory("triggers", LocalCategoryKind.TAG, "触发音"),
        LocalCategory("ear-cleaning", LocalCategoryKind.TAG, "耳搔"),
        LocalCategory("whispering", LocalCategoryKind.TAG, "低语"),
        LocalCategory("ambience", LocalCategoryKind.TAG, "环境音"),
    ),
    val tracks: Map<String, LocalTrackCategories> = emptyMap(),
) {
    fun canUseName(kind: LocalCategoryKind, name: String, exceptId: String? = null): Boolean {
        val clean = name.trim()
        return clean.isNotEmpty() && clean.length <= 80 && groups.none {
            it.kind == kind && it.id != exceptId && it.name.equals(clean, ignoreCase = true)
        }
    }

    fun create(id: String, kind: LocalCategoryKind, name: String): LocalLibraryCategories {
        require(canUseName(kind, name))
        return copy(groups = groups + LocalCategory(id, kind, name.trim()))
    }

    fun rename(id: String, name: String): LocalLibraryCategories {
        val group = requireNotNull(groups.firstOrNull { it.id == id })
        require(canUseName(group.kind, name, exceptId = id))
        return copy(groups = groups.map { if (it.id == id) it.copy(name = name.trim()) else it })
    }

    fun setCreatorCover(id: String, uri: String): LocalLibraryCategories {
        require(groups.any { it.id == id && it.kind == LocalCategoryKind.CREATOR })
        return copy(groups = groups.map { if (it.id == id) it.copy(coverUri = uri) else it })
    }

    fun delete(id: String): LocalLibraryCategories = removeGroup(id, replacementTagId = null)

    fun mergeTags(sourceId: String, targetId: String): LocalLibraryCategories {
        require(sourceId != targetId)
        require(groups.any { it.id == sourceId && it.kind == LocalCategoryKind.TAG })
        require(groups.any { it.id == targetId && it.kind == LocalCategoryKind.TAG })
        return removeGroup(sourceId, replacementTagId = targetId)
    }

    private fun removeGroup(id: String, replacementTagId: String?): LocalLibraryCategories {
        val group = requireNotNull(groups.firstOrNull { it.id == id })
        val updatedTracks = tracks.mapValues { (_, value) ->
            when (group.kind) {
                LocalCategoryKind.CREATOR -> if (value.creatorId == id) value.copy(creatorId = null) else value
                LocalCategoryKind.TAG -> if (id in value.tagIds) {
                    val tags = value.tagIds - id
                    value.copy(tagIds = if (replacementTagId == null) tags else tags + replacementTagId)
                } else value
            }
        }
        return copy(
            groups = groups.filterNot { it.id == id },
            tracks = updatedTracks.filterValues { it.creatorId != null || it.tagIds.isNotEmpty() },
        )
    }

    fun editTracks(urls: Collection<String>, edit: LocalCategoryEdit): LocalLibraryCategories {
        val creatorId = edit.creatorId
        if (edit.replaceCreator && creatorId != null) {
            require(groups.any { it.id == creatorId && it.kind == LocalCategoryKind.CREATOR })
        }
        val tagsToAdd = edit.tagChanges.filterValues { it }.keys
        val tagsToRemove = edit.tagChanges.filterValues { !it }.keys
        val availableTagIds = groups.filter { it.kind == LocalCategoryKind.TAG }.mapTo(HashSet()) { it.id }
        require(availableTagIds.containsAll(tagsToAdd))

        val updated = tracks.toMutableMap()
        for (url in urls.map(::localCategoryTrackKey).filter(String::isNotBlank).distinct()) {
            val previous = tracks[url] ?: LocalTrackCategories()
            val creator = if (edit.replaceCreator) creatorId else previous.creatorId
            val tags = (previous.tagIds - tagsToRemove) + tagsToAdd
            if (creator == null && tags.isEmpty()) updated.remove(url)
            else updated[url] = LocalTrackCategories(creator, tags)
        }
        return copy(tracks = updated)
    }

    fun categoriesFor(url: String): LocalTrackCategories? = tracks[localCategoryTrackKey(url)]

    fun matchesTags(url: String, tagIds: Set<String>, requireAll: Boolean): Boolean {
        val selected = categoriesFor(url)?.tagIds.orEmpty()
        return if (requireAll) selected.containsAll(tagIds) else tagIds.any { it in selected }
    }
}

/** A SAF document can be reached through multiple grants to overlapping folders. */
internal fun localCategoryTrackKey(url: String): String {
    val normalized = LocalOfflineRepository.normalizeUrl(url)
    if (!normalized.startsWith("content://") || "/tree/" !in normalized) return normalized
    val uri = try {
        URI(normalized)
    } catch (_: URISyntaxException) {
        return normalized
    }
    val parts = uri.rawPath.orEmpty().split('/')
    if (parts.size != 5 || parts[1] != "tree" || parts[3] != "document") return normalized
    return "content://${uri.rawAuthority}/document/${parts[4]}"
}
