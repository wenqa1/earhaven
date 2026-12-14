package com.earhaven.rebuild

import android.content.SharedPreferences
import java.net.URI
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

internal const val MAX_LOCAL_TRACKS = 96
internal const val LOCAL_LIBRARY_KEY = "localLibrary.v1"
internal const val MAX_LOCAL_CATALOG_BYTES = 4 * 1024 * 1024
private const val LEGACY_TRACKS = "tracks"
private const val LEGACY_FAVORITES = "favoriteTrackIds"

@JvmInline
internal value class LocalTrackId private constructor(val value: String) {
    companion object {
        fun create(): LocalTrackId = LocalTrackId(UUID.randomUUID().toString())
        fun parse(value: String): LocalTrackId? =
            runCatching { UUID.fromString(value) }.getOrNull()
                ?.takeIf { it.toString() == value }?.let { LocalTrackId(value) }
    }
}

@JvmInline
internal value class LocalTreeLeaseId private constructor(val value: String) {
    companion object {
        fun create(): LocalTreeLeaseId = LocalTreeLeaseId(UUID.randomUUID().toString())
        fun parse(value: String): LocalTreeLeaseId? =
            runCatching { UUID.fromString(value) }.getOrNull()
                ?.takeIf { it.toString() == value }?.let { LocalTreeLeaseId(value) }
    }
}

/** This is the exact user-selected SAF root, not a document, title or filesystem path. */
internal data class LocalTreeLease(val id: LocalTreeLeaseId, val readGrantUri: String, val mayRelease: Boolean)

internal sealed interface LocalAudioSource {
    data class Direct(val uri: String) : LocalAudioSource
    data class TreeChild(val leaseId: LocalTreeLeaseId, val documentId: String) : LocalAudioSource
}

internal data class LocalTrackReference(val id: LocalTrackId, val source: LocalAudioSource, val title: String) {
    constructor(id: LocalTrackId, uri: String, title: String) : this(id, LocalAudioSource.Direct(uri), title)
    val directUri: String? get() = (source as? LocalAudioSource.Direct)?.uri
}

internal data class LocalCatalogRemoval(val snapshot: LocalLibrarySnapshot, val releaseAfterCommit: String?)

internal data class LocalLibrarySnapshot(
    val tracks: List<LocalTrackReference> = emptyList(),
    val favorites: Set<LocalTrackId> = emptySet(),
    val trees: List<LocalTreeLease> = emptyList(),
) {
    fun findTree(uri: String): LocalTreeLease? = trees.firstOrNull { it.readGrantUri == uri }
    fun findSource(source: LocalAudioSource): LocalTrackReference? = tracks.firstOrNull { it.source == source }

    fun requiredReadGrant(source: LocalAudioSource): String? = when (source) {
        is LocalAudioSource.Direct -> source.uri
        is LocalAudioSource.TreeChild -> trees.firstOrNull { it.id == source.leaseId }?.readGrantUri
    }

    fun retainedIdsWithReadGrants(exactReadGrants: Set<String>): Set<LocalTrackId> =
        tracks.filter { requiredReadGrant(it.source)?.let(exactReadGrants::contains) == true }.mapTo(linkedSetOf()) { it.id }

    /** Release is only a proposed action after confirmed durable mutation and final dependency check. */
    fun withoutTrack(id: LocalTrackId): LocalCatalogRemoval {
        val removed = tracks.firstOrNull { it.id == id } ?: return LocalCatalogRemoval(this, null)
        val retained = tracks.filterNot { it.id == id }
        val dependentTrees = retained.mapNotNull { (it.source as? LocalAudioSource.TreeChild)?.leaseId }.toSet()
        val next = copy(tracks = retained, favorites = favorites - id, trees = trees.filter { it.id in dependentTrees })
        val allowedRelease = when (val source = removed.source) {
            is LocalAudioSource.Direct -> !validLocalTreeGrant(source.uri) &&
                trees.none { it.readGrantUri == source.uri && !it.mayRelease }
            is LocalAudioSource.TreeChild -> trees.any { it.id == source.leaseId && it.mayRelease }
        }
        val grant = requiredReadGrant(removed.source)?.takeIf { allowedRelease }?.takeUnless { uri ->
            retained.any { next.requiredReadGrant(it.source) == uri }
        }
        return LocalCatalogRemoval(next, grant)
    }
}

internal fun validLocalAudioReference(uri: String): Boolean {
    if (uri.length > 16_384 || !uri.startsWith("content://") || uri.any { it.isISOControl() }) return false
    val authority = uri.substring(10).takeWhile { it != '/' && it != '?' && it != '#' }
    return authority.isNotEmpty() && authority.none { it.isWhitespace() }
}

internal fun validLocalTreeGrant(uri: String): Boolean {
    if (!validLocalAudioReference(uri)) return false
    val parsed = runCatching { URI(uri) }.getOrNull() ?: return false
    if (parsed.rawQuery != null || parsed.rawFragment != null) return false
    val path = parsed.rawPath ?: return false
    return path.startsWith("/tree/") && path.length > 6 && '/' !in path.substring(6)
}

/** Call from serialized I/O: catalog save does not mutate Android permissions. */
internal class LocalLibraryStore(
    private val preferences: SharedPreferences,
    private val legacy: SharedPreferences = preferences,
    private val newId: () -> LocalTrackId = { LocalTrackId.create() },
) {
    private var blocked = false
    private var loaded = false
    private var v2 = false

    fun read(): LocalLibrarySnapshot? = runCatching {
        check(!blocked)
        if (preferences.contains(LOCAL_LIBRARY_KEY)) {
            val opened = decode(checkNotNull(preferences.getString(LOCAL_LIBRARY_KEY, null)))
            loaded = true
            return@runCatching opened
        }
        if (!legacy.contains(LEGACY_TRACKS) && !legacy.contains(LEGACY_FAVORITES)) {
            loaded = true
            return@runCatching LocalLibrarySnapshot()
        }
        val rows = parse(legacy.getString(LEGACY_TRACKS, "[]") ?: "[]") as JSONArray
        val favorites = legacy.getStringSet(LEGACY_FAVORITES, null).orEmpty()
        require(rows.length() <= MAX_LOCAL_TRACKS)
        val refs = List(rows.length()) { index ->
            val row = rows.getJSONObject(index)
            LocalTrackReference(newId(), row.string("uri"), row.string("title"))
        }
        val mapped = refs.filter { it.directUri?.let(favorites::contains) == true }.mapTo(linkedSetOf()) { it.id }
        val migrated = LocalLibrarySnapshot(refs, mapped)
        loaded = true
        check(save(migrated))
        migrated
    }.getOrElse { blocked = true; null }

    fun save(snapshot: LocalLibrarySnapshot): Boolean = runCatching {
        check(!blocked)
        if (!loaded) check(read() != null)
        validate(snapshot)
        val writeV2 = v2 || snapshot.trees.isNotEmpty()
        val rows = JSONArray()
        snapshot.tracks.forEach { track ->
            val row = JSONObject().put("id", track.id.value).put("title", track.title)
            if (writeV2) row.put("source", encodeSource(track.source))
            else row.put("uri", checkNotNull(track.directUri))
            rows.put(row)
        }
        val favorites = JSONArray()
        snapshot.favorites.forEach { favorites.put(it.value) }
        val root = JSONObject().put("version", if (writeV2) 2 else 1).put("tracks", rows).put("favorites", favorites)
        if (writeV2) {
            val trees = JSONArray()
            snapshot.trees.forEach {
                trees.put(JSONObject().put("id", it.id.value).put("readGrantUri", it.readGrantUri).put("mayRelease", it.mayRelease))
            }
            root.put("trees", trees)
        }
        val encoded = root.toString()
        require(encoded.length <= MAX_LOCAL_CATALOG_BYTES && encoded.encodeToByteArray().size <= MAX_LOCAL_CATALOG_BYTES)
        val committed = runCatching { preferences.edit().putString(LOCAL_LIBRARY_KEY, encoded).commit() }.getOrDefault(false)
        // An ambiguous disk result never lets this process change the catalog or release a grant.
        if (committed) v2 = writeV2 else blocked = true
        committed
    }.getOrDefault(false)

    private fun encodeSource(source: LocalAudioSource): JSONObject = when (source) {
        is LocalAudioSource.Direct -> JSONObject().put("kind", "direct").put("uri", source.uri)
        is LocalAudioSource.TreeChild -> JSONObject().put("kind", "treeChild")
            .put("leaseId", source.leaseId.value).put("documentId", source.documentId)
    }

    private fun decode(encoded: String): LocalLibrarySnapshot {
        require(encoded.length <= MAX_LOCAL_CATALOG_BYTES && encoded.encodeToByteArray().size <= MAX_LOCAL_CATALOG_BYTES)
        val root = parse(encoded) as JSONObject
        val version = root.get("version")
        require(version == 1 || version == 2)
        val opensV2 = version == 2
        if (opensV2) root.requireKeys("version", "tracks", "favorites", "trees")
        else root.requireKeys("version", "tracks", "favorites")
        val tracks = root.getJSONArray("tracks")
        val favorites = root.getJSONArray("favorites")
        val trees = if (opensV2) root.getJSONArray("trees") else JSONArray()
        require(tracks.length() <= MAX_LOCAL_TRACKS && favorites.length() <= MAX_LOCAL_TRACKS && trees.length() <= MAX_LOCAL_TRACKS)
        val snapshot = LocalLibrarySnapshot(
            tracks = List(tracks.length()) { index ->
                val row = tracks.getJSONObject(index)
                if (opensV2) {
                    row.requireKeys("id", "title", "source")
                    LocalTrackReference(parseId(row.string("id")), decodeSource(row.getJSONObject("source")), row.string("title"))
                } else {
                    row.requireKeys("id", "title", "uri")
                    LocalTrackReference(parseId(row.string("id")), row.string("uri"), row.string("title"))
                }
            },
            favorites = List(favorites.length()) { parseId(favorites.get(it) as String) }.toSet(),
            trees = List(trees.length()) { index ->
                val row = trees.getJSONObject(index)
                row.requireKeys("id", "readGrantUri", "mayRelease")
                LocalTreeLease(parseLeaseId(row.string("id")), row.string("readGrantUri"), row.get("mayRelease") as Boolean)
            },
        )
        require(snapshot.favorites.size == favorites.length())
        validate(snapshot)
        v2 = opensV2
        return snapshot
    }

    private fun decodeSource(row: JSONObject): LocalAudioSource = when (row.string("kind")) {
        "direct" -> { row.requireKeys("kind", "uri"); LocalAudioSource.Direct(row.string("uri")) }
        "treeChild" -> {
            row.requireKeys("kind", "leaseId", "documentId")
            LocalAudioSource.TreeChild(parseLeaseId(row.string("leaseId")), row.string("documentId"))
        }
        else -> error("Unknown local audio source")
    }

    private fun validate(snapshot: LocalLibrarySnapshot) {
        require(snapshot.tracks.size <= MAX_LOCAL_TRACKS && snapshot.trees.size <= MAX_LOCAL_TRACKS)
        val ids = snapshot.tracks.mapTo(mutableSetOf()) { it.id }
        val sources = snapshot.tracks.mapTo(mutableSetOf()) { it.source }
        require(ids.size == snapshot.tracks.size && sources.size == snapshot.tracks.size)
        require(ids.containsAll(snapshot.favorites))
        val leaseIds = snapshot.trees.mapTo(mutableSetOf()) { it.id }
        require(leaseIds.size == snapshot.trees.size && snapshot.trees.map { it.readGrantUri }.toSet().size == snapshot.trees.size)
        require(snapshot.trees.all { validLocalTreeGrant(it.readGrantUri) })
        val used = mutableSetOf<LocalTreeLeaseId>()
        snapshot.tracks.forEach { track ->
            require(track.title.isNotBlank())
            when (val source = track.source) {
                is LocalAudioSource.Direct -> require(validLocalAudioReference(source.uri))
                is LocalAudioSource.TreeChild -> {
                    require(validOpaqueDocumentId(source.documentId))
                    used += source.leaseId
                }
            }
        }
        require(used == leaseIds)
    }

    private fun parse(value: String): Any {
        val tokens = JSONTokener(value)
        val decoded = tokens.nextValue()
        require(tokens.nextClean() == '\u0000')
        return decoded
    }

    private fun JSONObject.requireKeys(vararg keys: String) = require(this.keys().asSequence().toSet() == keys.toSet())
    private fun JSONObject.string(key: String): String = get(key) as String
    private fun parseId(value: String): LocalTrackId = checkNotNull(LocalTrackId.parse(value))
    private fun parseLeaseId(value: String): LocalTreeLeaseId = checkNotNull(LocalTreeLeaseId.parse(value))
}
