package com.lastwave.app.data.localmusic

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Isolated offline-only library state for local audio files (offline likes and
 * user-curated offline playlists and categories). Kept separate from online YouTube
 * Music / Spotify sync and Last.fm scrobbling.
 */
@Singleton
class LocalOfflineRepository @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    @Serializable
    data class OfflinePlaylist(
        val id: String,
        val name: String,
        val trackUrls: List<String> = emptyList(),
        val createdAtMs: Long = System.currentTimeMillis(),
        val updatedAtMs: Long = System.currentTimeMillis(),
    )

    @Serializable
    internal data class StoreSnapshot(
        val likedUrls: List<String> = emptyList(),
        val playlists: List<OfflinePlaylist> = emptyList(),
        val categories: LocalLibraryCategories = LocalLibraryCategories(),
    )

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
    private val mutex = Mutex()

    private val storeFile = File(context.filesDir, "local_music/offline_library.json")
    private var readFailure: IOException? = null
    private var snapshot: StoreSnapshot = loadFromDisk()

    private val _likedUrls = MutableStateFlow(snapshot.likedUrls.mapTo(LinkedHashSet()) { normalizeUrl(it) })
    val likedUrls: StateFlow<Set<String>> = _likedUrls.asStateFlow()

    private val _playlists = MutableStateFlow(snapshot.playlists)
    val playlists: StateFlow<List<OfflinePlaylist>> = _playlists.asStateFlow()

    private val _categories = MutableStateFlow(snapshot.categories)
    internal val categories: StateFlow<LocalLibraryCategories> = _categories.asStateFlow()

    internal suspend fun createCategory(kind: LocalCategoryKind, name: String): String {
        val id = UUID.randomUUID().toString()
        editCategories { it.create(id, kind, name) }
        return id
    }

    internal suspend fun renameCategory(id: String, name: String) = editCategories { it.rename(id, name) }

    internal suspend fun deleteCategory(id: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val cover = snapshot.categories.groups.firstOrNull { it.id == id }?.coverUri
            val next = snapshot.categories.delete(id)
            commitLocked(snapshot.copy(categories = next), reportFailure = true)
            deleteCreatorCover(cover)
        }
    }

    internal suspend fun mergeTags(sourceId: String, targetId: String) =
        editCategories { it.mergeTags(sourceId, targetId) }

    internal suspend fun setCreatorCover(id: String, uri: Uri) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val cover = File(creatorCoverFolder, "${UUID.randomUUID()}.img")
            val oldCover = snapshot.categories.groups.firstOrNull { it.id == id }?.coverUri
            val next = snapshot.categories.setCreatorCover(id, Uri.fromFile(cover).toString())
            if (!creatorCoverFolder.isDirectory && !creatorCoverFolder.mkdirs()) {
                throw IOException("Could not create creator cover folder")
            }
            var saved = false
            try {
                val image = context.contentResolver.openInputStream(uri) ?: throw IOException("Could not open image")
                image.use { input ->
                    FileOutputStream(cover).use { output ->
                        var remaining = 16 * 1024 * 1024
                        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                        while (true) {
                            val count = input.read(buffer)
                            if (count == -1) break
                            if (count > remaining) throw IOException("Image exceeds the cover size limit")
                            output.write(buffer, 0, count)
                            remaining -= count
                        }
                        output.fd.sync()
                    }
                }
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(cover.path, bounds)
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw IOException("Invalid cover image")
                commitLocked(snapshot.copy(categories = next), reportFailure = true)
                saved = true
                deleteCreatorCover(oldCover)
            } finally {
                if (!saved) cover.delete()
            }
        }
    }

    private val creatorCoverFolder: File
        get() = File(context.filesDir, "local_music/creator_covers")

    private fun deleteCreatorCover(uri: String?) {
        val path = uri?.let(Uri::parse)?.path ?: return
        val cover = File(path)
        if (cover.parentFile == creatorCoverFolder && cover.extension == "img") cover.delete()
    }

    internal suspend fun editTrackCategories(urls: Collection<String>, edit: LocalCategoryEdit) =
        editCategories { it.editTracks(urls, edit) }

    private suspend fun editCategories(update: (LocalLibraryCategories) -> LocalLibraryCategories) =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                commitLocked(snapshot.copy(categories = update(snapshot.categories)), reportFailure = true)
            }
        }

    fun isLiked(url: String?): Boolean {
        val norm = url?.let(::normalizeUrl)?.takeIf { it.isNotBlank() } ?: return false
        return norm in _likedUrls.value
    }

    suspend fun toggleLike(url: String): Boolean = withContext(Dispatchers.IO) {
        val norm = normalizeUrl(url)
        if (norm.isBlank()) return@withContext false
        mutex.withLock {
            val current = snapshot.likedUrls.mapTo(LinkedHashSet()) { normalizeUrl(it) }
            val nowLiked = if (current.remove(norm)) false else { current.add(norm); true }
            commitLocked(snapshot.copy(likedUrls = current.toList()))
            nowLiked
        }
    }

    suspend fun setLiked(url: String, liked: Boolean) = withContext(Dispatchers.IO) {
        val norm = normalizeUrl(url)
        if (norm.isBlank()) return@withContext
        mutex.withLock {
            val current = snapshot.likedUrls.mapTo(LinkedHashSet()) { normalizeUrl(it) }
            val changed = if (liked) current.add(norm) else current.remove(norm)
            if (changed) commitLocked(snapshot.copy(likedUrls = current.toList()))
        }
    }

    suspend fun setAllLiked(urls: Collection<String>, liked: Boolean) = withContext(Dispatchers.IO) {
        val normalized = urls.map(::normalizeUrl).filter { it.isNotBlank() }
        if (normalized.isEmpty()) return@withContext
        mutex.withLock {
            val current = snapshot.likedUrls.mapTo(LinkedHashSet()) { normalizeUrl(it) }
            var changed = false
            for (u in normalized) {
                if (liked) {
                    if (current.add(u)) changed = true
                } else {
                    if (current.remove(u)) changed = true
                }
            }
            if (changed) commitLocked(snapshot.copy(likedUrls = current.toList()))
        }
    }

    suspend fun createPlaylist(
        name: String,
        initialTrackUrls: Collection<String> = emptyList(),
    ): OfflinePlaylist = withContext(Dispatchers.IO) {
        val cleanName = name.trim().ifBlank { "Offline Playlist" }
        val cleanUrls = initialTrackUrls.map(::normalizeUrl).filter { it.isNotBlank() }.distinct()
        val now = System.currentTimeMillis()
        mutex.withLock {
            val created = OfflinePlaylist(
                id = "offline_${UUID.randomUUID().toString().take(8)}",
                name = cleanName,
                trackUrls = cleanUrls,
                createdAtMs = now,
                updatedAtMs = now,
            )
            commitLocked(snapshot.copy(playlists = listOf(created) + snapshot.playlists))
            created
        }
    }

    suspend fun renamePlaylist(playlistId: String, newName: String) = withContext(Dispatchers.IO) {
        val clean = newName.trim()
        if (clean.isBlank()) return@withContext
        mutex.withLock {
            val updated = snapshot.playlists.map { pl ->
                if (pl.id == playlistId) pl.copy(name = clean, updatedAtMs = System.currentTimeMillis()) else pl
            }
            if (updated != snapshot.playlists) {
                commitLocked(snapshot.copy(playlists = updated))
            }
        }
    }

    suspend fun deletePlaylist(playlistId: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val filtered = snapshot.playlists.filterNot { it.id == playlistId }
            if (filtered.size != snapshot.playlists.size) {
                commitLocked(snapshot.copy(playlists = filtered))
            }
        }
    }

    suspend fun addTracksToPlaylist(playlistId: String, urls: Collection<String>): Int = withContext(Dispatchers.IO) {
        val normalized = urls.map(::normalizeUrl).filter { it.isNotBlank() }
        if (normalized.isEmpty()) return@withContext 0
        mutex.withLock {
            var addedCount = 0
            val now = System.currentTimeMillis()
            val updated = snapshot.playlists.map { pl ->
                if (pl.id != playlistId) pl
                else {
                    val existing = pl.trackUrls.toMutableList()
                    val set = existing.mapTo(HashSet()) { normalizeUrl(it) }
                    for (u in normalized) {
                        if (set.add(u)) {
                            existing += u
                            addedCount++
                        }
                    }
                    if (addedCount > 0) pl.copy(trackUrls = existing, updatedAtMs = now) else pl
                }
            }
            if (addedCount > 0) {
                commitLocked(snapshot.copy(playlists = updated))
            }
            addedCount
        }
    }

    suspend fun removeTrackFromPlaylist(playlistId: String, url: String) = withContext(Dispatchers.IO) {
        val norm = normalizeUrl(url)
        mutex.withLock {
            val now = System.currentTimeMillis()
            val updated = snapshot.playlists.map { pl ->
                if (pl.id != playlistId) pl
                else {
                    val next = pl.trackUrls.filterNot { normalizeUrl(it) == norm }
                    if (next.size != pl.trackUrls.size) pl.copy(trackUrls = next, updatedAtMs = now) else pl
                }
            }
            if (updated != snapshot.playlists) {
                commitLocked(snapshot.copy(playlists = updated))
            }
        }
    }

    internal suspend fun reorderPlaylist(playlistId: String, expected: List<String>, order: List<String>) =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                val playlist = requireNotNull(snapshot.playlists.firstOrNull { it.id == playlistId })
                val updated = playlist.reordered(expected, order)
                commitLocked(snapshot.copy(playlists = snapshot.playlists.map {
                    if (it.id == playlistId) updated else it
                }), reportFailure = true)
            }
        }

    internal suspend fun relinkTracks(replacements: Map<String, String>) = withContext(Dispatchers.IO) {
        if (replacements.isEmpty()) return@withContext
        mutex.withLock {
            commitLocked(snapshot.relinkTracks(replacements), reportFailure = true)
        }
    }

    suspend fun removeTracks(
        urls: Collection<String>,
        categoryUrlsToRemove: Collection<String> = urls,
    ) = withContext(Dispatchers.IO) {
        val targets = urls.mapTo(HashSet()) { normalizeUrl(it) }
        val categoryKeys = categoryUrlsToRemove.mapTo(HashSet(), ::localCategoryTrackKey)
        if (targets.isEmpty()) return@withContext
        mutex.withLock {
            val nextLikes = snapshot.likedUrls.filterNot { normalizeUrl(it) in targets }
            val now = System.currentTimeMillis()
            val nextPlaylists = snapshot.playlists.map { pl ->
                val filtered = pl.trackUrls.filterNot { normalizeUrl(it) in targets }
                if (filtered.size != pl.trackUrls.size) pl.copy(trackUrls = filtered, updatedAtMs = now) else pl
            }
            val next = snapshot.copy(
                likedUrls = nextLikes,
                playlists = nextPlaylists,
                categories = snapshot.categories.copy(tracks = snapshot.categories.tracks - categoryKeys),
            )
            if (next != snapshot) commitLocked(next)
        }
    }

    suspend fun pruneMissing(existingUrls: Set<String>) = withContext(Dispatchers.IO) {
        val valid = existingUrls.mapTo(HashSet()) { normalizeUrl(it) }
        val categoryKeys = existingUrls.mapTo(HashSet(), ::localCategoryTrackKey)
        mutex.withLock {
            val nextLikes = snapshot.likedUrls.filter { normalizeUrl(it) in valid }
            val now = System.currentTimeMillis()
            val nextPlaylists = snapshot.playlists.map { pl ->
                val kept = pl.trackUrls.filter { normalizeUrl(it) in valid }
                if (kept.size != pl.trackUrls.size) pl.copy(trackUrls = kept, updatedAtMs = now) else pl
            }
            val next = snapshot.copy(
                likedUrls = nextLikes,
                playlists = nextPlaylists,
                categories = snapshot.categories.copy(tracks = snapshot.categories.tracks.filterKeys { it in categoryKeys }),
            )
            if (next != snapshot) commitLocked(next)
        }
    }

    private fun commitLocked(next: StoreSnapshot, reportFailure: Boolean = false) {
        if (next == snapshot) return
        try {
            readFailure?.let { throw it }
            persistToDisk(next)
        } catch (error: IOException) {
            if (reportFailure) throw error
            Log.w("LocalOfflineRepository", "Could not save offline library state", error)
            return
        }
        snapshot = next
        _likedUrls.value = next.likedUrls.mapTo(LinkedHashSet()) { normalizeUrl(it) }
        _playlists.value = next.playlists
        _categories.value = next.categories
    }

    private fun loadFromDisk(): StoreSnapshot {
        if (!storeFile.exists()) return StoreSnapshot()
        return try {
            json.decodeFromString<StoreSnapshot>(storeFile.readText())
        } catch (error: IOException) {
            readFailure = error
            StoreSnapshot()
        } catch (_: IllegalArgumentException) {
            readFailure = IOException("Could not read offline library state")
            StoreSnapshot()
        }
    }

    private fun persistToDisk(data: StoreSnapshot) {
        val folder = checkNotNull(storeFile.parentFile)
        if (!folder.isDirectory && !folder.mkdirs()) throw IOException("Could not create offline library folder")
        val pending = File(folder, "${storeFile.name}.tmp")
        try {
            FileOutputStream(pending).use { output ->
                output.write(json.encodeToString(data).encodeToByteArray())
                output.fd.sync()
            }
            Files.move(pending.toPath(), storeFile.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
        } finally {
            pending.delete()
        }
    }

    companion object {
        fun normalizeUrl(raw: String): String {
            val trimmed = raw.trim()
            return if (trimmed.startsWith("file://")) trimmed.removePrefix("file://") else trimmed
        }
    }
}

internal fun LocalOfflineRepository.OfflinePlaylist.reordered(
    expected: List<String>,
    order: List<String>,
): LocalOfflineRepository.OfflinePlaylist {
    require(trackUrls == expected)
    require(order.size == expected.size && order.groupingBy { it }.eachCount() == expected.groupingBy { it }.eachCount())
    return if (order == expected) this else copy(trackUrls = order, updatedAtMs = System.currentTimeMillis())
}

internal fun LocalOfflineRepository.StoreSnapshot.relinkTracks(replacements: Map<String, String>): LocalOfflineRepository.StoreSnapshot {
    val normalized = replacements.mapKeys { LocalOfflineRepository.normalizeUrl(it.key) }
    fun replace(url: String): String = normalized[LocalOfflineRepository.normalizeUrl(url)] ?: url
    val movedCategories = categories.tracks.toMutableMap()
    for ((oldUrl, newUrl) in replacements) {
        val oldKey = localCategoryTrackKey(oldUrl)
        val newKey = localCategoryTrackKey(newUrl)
        if (oldKey == newKey) continue
        val previous = movedCategories.remove(oldKey) ?: continue
        val current = movedCategories[newKey]
        movedCategories[newKey] = LocalTrackCategories(
            creatorId = current?.creatorId ?: previous.creatorId,
            tagIds = current?.tagIds.orEmpty() + previous.tagIds,
        )
    }
    return copy(
        likedUrls = likedUrls.map(::replace).distinct(),
        playlists = playlists.map { playlist ->
            val urls = playlist.trackUrls.map(::replace).distinct()
            if (urls == playlist.trackUrls) playlist else playlist.copy(trackUrls = urls, updatedAtMs = System.currentTimeMillis())
        },
        categories = categories.copy(tracks = movedCategories),
    )
}
