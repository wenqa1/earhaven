package com.lastwave.app.data.localmusic

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import com.lastwave.app.data.generate.GeneratedTrack
import com.lastwave.app.data.generate.LocalAudioFormats
import com.lastwave.app.data.generate.isLocalAudioPath
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException
import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.MessageDigest
import java.util.Base64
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
    internal data class MediaIdentity(
        val title: String,
        val artist: String,
        val album: String?,
        val durationMs: Long?,
        val sourceTrackKey: String? = null,
        val contentSha256: String? = null,
        val contentSizeBytes: Long? = null,
    ) {
        val metadataKey get() = Triple(title.lowercase(), artist.lowercase(), album?.lowercase())
        val hasContentFingerprint get() = contentSha256?.let(SHA256::matches) == true
    }

    @Serializable
    internal data class StoreSnapshot(
        val likedUrls: List<String> = emptyList(),
        val playlists: List<OfflinePlaylist> = emptyList(),
        val categories: LocalLibraryCategories = LocalLibraryCategories(),
        val pendingMedia: Map<String, MediaIdentity> = emptyMap(),
    )

    private data class MediaDigest(val sha256: String, val sizeBytes: Long)

    @Serializable
    internal data class BackupSnapshot(
        val library: StoreSnapshot,
        val creatorCovers: Map<String, String> = emptyMap(),
    ) {
        fun trackLabelsWithoutFingerprints(): List<String?> = library.pendingTrackUrls()
            .filter { library.pendingMedia[it]?.hasContentFingerprint != true }
            .map { url ->
                library.pendingMedia[url]?.let { identity ->
                    listOf(identity.title, identity.artist).filter(String::isNotBlank).joinToString(" · ").ifBlank { null }
                }
            }
            .toList()
    }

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

    private val _pendingTrackCount = MutableStateFlow<Int>(snapshot.pendingTrackCount())
    internal val pendingTrackCount: StateFlow<Int> = _pendingTrackCount.asStateFlow()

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
        // Document providers may block on external storage or a network. Read before locking the library.
        val staged = File.createTempFile("creator-cover-", ".tmp", context.cacheDir)
        try {
            val image = context.contentResolver.openInputStream(uri) ?: throw IOException("Could not open image")
            image.use { input ->
                FileOutputStream(staged).use { output ->
                    var remaining = MAX_CREATOR_COVER_BYTES
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    while (true) {
                        ensureActive()
                        val count = input.read(buffer)
                        if (count == -1) break
                        if (count > remaining) throw IOException("Image exceeds the cover size limit")
                        output.write(buffer, 0, count)
                        remaining -= count
                    }
                    output.fd.sync()
                }
            }
            validateCover(staged)
            mutex.withLock {
                ensureActive()
                val cover = File(creatorCoverFolder, "${UUID.randomUUID()}.img")
                val oldCover = snapshot.categories.groups.firstOrNull { it.id == id }?.coverUri
                val next = snapshot.categories.setCreatorCover(id, "file://${cover.toURI().rawPath}")
                if (!creatorCoverFolder.isDirectory && !creatorCoverFolder.mkdirs()) {
                    throw IOException("Could not create creator cover folder")
                }
                Files.move(staged.toPath(), cover.toPath(), ATOMIC_MOVE)
                var saved = false
                try {
                    commitLocked(snapshot.copy(categories = next), reportFailure = true)
                    saved = true
                } finally {
                    if (!saved) cover.delete()
                }
                runCatching { deleteCreatorCover(oldCover) }.onFailure {
                    Log.w("LocalOfflineRepository", "Could not retire a previous creator cover")
                }
                Unit
            }
        } finally {
            staged.delete()
        }
    }

    private val creatorCoverFolder: File
        get() = File(context.filesDir, "local_music/creator_covers")

    private fun creatorCover(uri: String?): File? {
        val location = uri?.let { runCatching { URI(it) }.getOrNull() } ?: return null
        val cover = runCatching { File(location).canonicalFile }.getOrNull() ?: return null
        return cover.takeIf { it.parentFile == creatorCoverFolder.canonicalFile && it.extension == "img" }
    }

    private fun deleteCreatorCover(uri: String?) {
        creatorCover(uri)?.delete()
    }

    private fun validateCover(file: File) {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw IOException("Invalid cover image")
    }

    internal suspend fun backupSnapshot(index: List<GeneratedTrack>): BackupSnapshot = withContext(Dispatchers.IO) {
        val (saved, covers) = mutex.withLock {
            readFailure?.let { throw it }
            var bytesRemaining = MAX_BACKUP_COVER_BYTES.toLong()
            val covers = buildMap {
                snapshot.categories.groups.forEach { group ->
                    val cover = creatorCover(group.coverUri) ?: return@forEach
                    if (!cover.isFile) return@forEach
                    val size = cover.length()
                    if (size !in 1L..MAX_CREATOR_COVER_BYTES.toLong() || size > bytesRemaining) {
                        throw IOException("Creator covers exceed the backup size limit")
                    }
                    val bytes = cover.readBytes()
                    bytesRemaining -= bytes.size
                    put(group.id, Base64.getEncoder().encodeToString(bytes))
                }
            }
            snapshot to covers
        }
        val tracksByKey = index.associateBy { localCategoryTrackKey(it.url) }
        val detached = saved.detachMedia(tracksByKey)
        val portable = detached.pendingMedia.mapValues { (_, identity) ->
            val track = identity.sourceTrackKey?.let(tracksByKey::get)
            if (track == null) identity.copy(sourceTrackKey = null)
            else {
                val digest = digestTrack(track)
                track.mediaIdentity().copy(contentSha256 = digest?.sha256, contentSizeBytes = digest?.sizeBytes)
            }
        }
        BackupSnapshot(
            library = detached.copy(
                categories = detached.categories.copy(groups = detached.categories.groups.map { it.copy(coverUri = null) }),
                pendingMedia = portable,
            ),
            creatorCovers = covers,
        )
    }

    internal suspend fun prepareBackupRestore(backup: BackupSnapshot, index: List<GeneratedTrack>): BackupSnapshot =
        withContext(Dispatchers.IO) {
            val groups = backup.library.categories.groups
            val creators = groups.filter { it.kind == LocalCategoryKind.CREATOR }.mapTo(HashSet()) { it.id }
            val tags = groups.filter { it.kind == LocalCategoryKind.TAG }.mapTo(HashSet()) { it.id }
            require(creators.size + tags.size == groups.size && creators.intersect(tags).isEmpty())
            require(creators.containsAll(backup.creatorCovers.keys))
            require(backup.library.categories.tracks.values.all { entry ->
                (entry.creatorId == null || entry.creatorId in creators) && tags.containsAll(entry.tagIds)
            })
            require(backup.creatorCovers.values.sumOf { it.length.toLong() } <= MAX_BACKUP_COVER_BYTES * 4L / 3 + 4L * creators.size)

            val portable = backup.library.copy(
                pendingMedia = backup.library.pendingMedia.mapValues { (_, identity) -> identity.copy(sourceTrackKey = null) },
            )
            backup.copy(library = portable.withResolvedMedia(resolveMedia(portable.pendingMedia, index)))
        }

    internal suspend fun installPreparedBackup(backup: BackupSnapshot) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val groups = backup.library.categories.groups
            val installed = mutableMapOf<String, String>()
            val createdFiles = mutableListOf<File>()
            val oldCovers = snapshot.categories.groups.mapNotNull { it.coverUri }
            try {
                if (backup.creatorCovers.isNotEmpty() && !creatorCoverFolder.isDirectory && !creatorCoverFolder.mkdirs()) {
                    throw IOException("Could not create creator cover folder")
                }
                var bytesRemaining = MAX_BACKUP_COVER_BYTES
                for ((id, encoded) in backup.creatorCovers) {
                    require(encoded.length <= ((MAX_CREATOR_COVER_BYTES + 2) / 3) * 4)
                    val data = Base64.getDecoder().decode(encoded)
                    require(data.isNotEmpty() && data.size <= MAX_CREATOR_COVER_BYTES && data.size <= bytesRemaining)
                    bytesRemaining -= data.size
                    val cover = File(creatorCoverFolder, "${UUID.randomUUID()}.img")
                    createdFiles.add(cover)
                    FileOutputStream(cover).use { output ->
                        output.write(data)
                        output.fd.sync()
                    }
                    validateCover(cover)
                    installed[id] = "file://${cover.toURI().rawPath}"
                }
                val next = backup.library.copy(
                    categories = backup.library.categories.copy(groups = groups.map { it.copy(coverUri = installed[it.id]) }),
                )
                persistToDisk(next)
                readFailure = null
                publishLocked(next)
            } catch (error: Exception) {
                createdFiles.forEach { it.delete() }
                throw error
            }
            oldCovers.forEach { uri ->
                runCatching { deleteCreatorCover(uri) }.onFailure {
                    Log.w("LocalOfflineRepository", "Could not retire a previous creator cover")
                }
            }
        }
    }

    internal suspend fun clearSavedData() = withContext(Dispatchers.IO) {
        mutex.withLock {
            for (file in listOf(File(storeFile.parentFile, "${storeFile.name}.tmp"), storeFile)) {
                if (file.exists() && !file.delete()) throw IOException("Could not clear offline library state")
            }
            readFailure = null
            publishLocked(StoreSnapshot())
            creatorCoverFolder.listFiles()?.forEach { cover ->
                if (cover.isFile && !cover.delete()) throw IOException("Could not clear creator cover")
            }
        }
    }

    internal suspend fun editTrackCategories(urls: Collection<String>, edit: LocalCategoryEdit) =
        editCategories { it.editTracks(urls, edit) }

    private suspend fun editCategories(update: (LocalLibraryCategories) -> LocalLibraryCategories) =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                commitLocked(snapshot.copy(categories = update(snapshot.categories)), reportFailure = true)
            }
        }

    /** Keeps offline likes and playlist additions stable while local files are reclaimed. */
    internal suspend fun <T> withTrackUrls(block: suspend (Set<String>) -> T): T = withContext(Dispatchers.IO) {
        mutex.withLock {
            readFailure?.let { throw it }
            val urls = snapshot.likedUrls.mapTo(HashSet(), ::normalizeUrl)
            snapshot.playlists.forEach { playlist -> playlist.trackUrls.mapTo(urls, ::normalizeUrl) }
            block(urls)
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
            val nowLiked = !current.remove(norm)
            if (nowLiked) {
                requireExistingVideoAudio(context.filesDir, norm)
                current.add(norm)
            }
            commitLocked(snapshot.copy(likedUrls = current.toList()))
            nowLiked
        }
    }

    suspend fun setLiked(url: String, liked: Boolean) = withContext(Dispatchers.IO) {
        val norm = normalizeUrl(url)
        if (norm.isBlank()) return@withContext
        mutex.withLock {
            if (liked) requireExistingVideoAudio(context.filesDir, norm)
            val current = snapshot.likedUrls.mapTo(LinkedHashSet()) { normalizeUrl(it) }
            val changed = if (liked) current.add(norm) else current.remove(norm)
            if (changed) commitLocked(snapshot.copy(likedUrls = current.toList()))
        }
    }

    suspend fun setAllLiked(urls: Collection<String>, liked: Boolean) = withContext(Dispatchers.IO) {
        val normalized = urls.map(::normalizeUrl).filter { it.isNotBlank() }
        if (normalized.isEmpty()) return@withContext
        mutex.withLock {
            if (liked) normalized.forEach { requireExistingVideoAudio(context.filesDir, it) }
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
            cleanUrls.forEach { requireExistingVideoAudio(context.filesDir, it) }
            val created = OfflinePlaylist(
                id = "offline_${UUID.randomUUID().toString().take(8)}",
                name = cleanName,
                trackUrls = cleanUrls,
                createdAtMs = now,
                updatedAtMs = now,
            )
            try {
                commitLocked(snapshot.copy(playlists = listOf(created) + snapshot.playlists), reportFailure = true)
            } catch (error: FileNotFoundException) {
                throw IOException("Could not save offline playlist", error)
            }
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
            normalized.forEach { requireExistingVideoAudio(context.filesDir, it) }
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

    internal suspend fun relinkTracks(replacements: Map<String, String>, removed: List<GeneratedTrack>) = withContext(Dispatchers.IO) {
        if (replacements.isEmpty() && removed.isEmpty()) return@withContext
        mutex.withLock {
            val updated = if (replacements.isEmpty()) snapshot else snapshot.relinkTracks(replacements)
            val removedByKey = removed.associateBy { localCategoryTrackKey(it.url) }
            val detached = updated.detachMedia(removedByKey, removedByKey.keys)
            commitLocked(detached, reportFailure = true)
        }
    }

    internal suspend fun resolveRestoredTracks(index: List<GeneratedTrack>, sizes: Map<String, Long?> = emptyMap()) = withContext(Dispatchers.IO) {
        val pending = mutex.withLock { snapshot.pendingMedia }
        val replacements = resolveMedia(pending, index, sizes)
        mutex.withLock {
            if (snapshot.pendingMedia === pending) {
                commitLocked(snapshot.withResolvedMedia(replacements), reportFailure = true)
            }
        }
    }

    private suspend fun resolveMedia(
        pending: Map<String, MediaIdentity>,
        index: List<GeneratedTrack>,
        sizes: Map<String, Long?> = emptyMap(),
    ): Map<String, String> {
        if (pending.isEmpty() || index.isEmpty()) return emptyMap()
        val tracksByKey = index.associateBy { localCategoryTrackKey(it.url) }
        val portable = pending.values.filter { it.sourceTrackKey == null && it.hasContentFingerprint }
        val hashes = portable.mapTo(HashSet()) { it.contentSha256 }
        val metadataKeys = portable.mapTo(HashSet()) { it.metadataKey }
        val byteCounts = portable.mapNotNullTo(HashSet()) { it.contentSizeBytes?.takeIf { size -> size in 1..MAX_MEDIA_DIGEST_BYTES } }
        val matchingTracks = mutableMapOf<String, MutableList<GeneratedTrack>>()
        if (hashes.isNotEmpty()) for (track in tracksByKey.values) {
            currentCoroutineContext().ensureActive()
            // The matching hash identifies the recording. Metadata and size only narrow the reads.
            val requiredSizes = byteCounts.takeUnless { track.mediaIdentity().metadataKey in metadataKeys }
            if (requiredSizes?.isEmpty() == true) continue
            val digest = digestTrack(track, requiredSizes, sizes[track.url])?.sha256 ?: continue
            if (digest in hashes) matchingTracks.getOrPut(digest) { mutableListOf() }.add(track)
        }
        val candidates = pending.mapNotNull { (url, identity) ->
            val match = if (identity.sourceTrackKey != null) {
                tracksByKey[identity.sourceTrackKey]
            } else {
                identity.contentSha256?.let { matchingTracks[it]?.singleOrNull() }
            }
            if (match == null) return@mapNotNull null
            url to match.url
        }
        return candidates.groupBy { localCategoryTrackKey(it.second) }.values.mapNotNull { it.singleOrNull() }.toMap()
    }

    private suspend fun digestTrack(
        track: GeneratedTrack,
        requiredSizes: Set<Long>? = null,
        knownSize: Long? = null,
    ): MediaDigest? {
        val path = LocalAudioFormats.importedPathOrNull(track.url) ?: return null
        if (requiredSizes != null && knownSize != null && knownSize !in requiredSizes) return null
        val maxBytes = requiredSizes?.maxOrNull() ?: MAX_MEDIA_DIGEST_BYTES
        return withTimeoutOrNull(MEDIA_DIGEST_TIMEOUT_MS) {
            val readContext = currentCoroutineContext()
            runInterruptible {
                try {
                    val stream = if (path.startsWith("content://")) {
                        val uri = Uri.parse(path)
                        val resolver = context.contentResolver
                        if (requiredSizes != null && knownSize == null) {
                            val size = resolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                                val column = cursor.getColumnIndex(OpenableColumns.SIZE)
                                if (column >= 0 && cursor.moveToFirst() && !cursor.isNull(column)) cursor.getLong(column) else null
                            }
                            if (size != null && size !in requiredSizes) return@runInterruptible null
                        }
                        resolver.openInputStream(uri)
                    } else {
                        val file = File(path)
                        val size = file.length()
                        file.takeIf { it.isFile && size in 1..MAX_MEDIA_DIGEST_BYTES &&
                            (requiredSizes == null || size in requiredSizes) }?.inputStream()
                    }
                    stream?.use { input ->
                        val digest = MessageDigest.getInstance("SHA-256")
                        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                        var bytes = 0L
                        while (true) {
                            readContext.ensureActive()
                            val remaining = minOf(buffer.size.toLong(), maxBytes - bytes + 1).toInt()
                            val count = input.read(buffer, 0, remaining)
                            if (count < 0) break
                            if (count == 0) return@runInterruptible null
                            bytes += count
                            if (bytes > maxBytes) return@runInterruptible null
                            digest.update(buffer, 0, count)
                        }
                        if (bytes > 0L) MediaDigest(digest.digest().toHexString(), bytes) else null
                    }
                } catch (_: IOException) {
                    null
                } catch (_: SecurityException) {
                    null
                } catch (_: IllegalArgumentException) {
                    null
                }
            }
        }
    }

    suspend fun removeTracks(
        urls: Collection<String>,
        categoryUrlsToRemove: Collection<String> = urls,
    ) = withContext(Dispatchers.IO) {
        if (urls.isEmpty()) return@withContext
        val categoryKeys = categoryUrlsToRemove.mapTo(HashSet(), ::localCategoryTrackKey)
        mutex.withLock {
            removeTracksWhileTrackUrlLeaseHeld(urls, categoryKeys)
        }
    }

    /** Removes offline references while the caller holds [withTrackUrls]. */
    internal fun removeTracksWhileTrackUrlLeaseHeld(
        targets: Collection<String>,
        categoryKeys: Set<String>,
    ) {
        val normalizedTargets = targets.mapTo(HashSet(), ::normalizeUrl)
        if (normalizedTargets.isEmpty()) return
        val nextLikes = snapshot.likedUrls.filterNot { normalizeUrl(it) in normalizedTargets }
        val now = System.currentTimeMillis()
        val nextPlaylists = snapshot.playlists.map { playlist ->
            val filtered = playlist.trackUrls.filterNot { normalizeUrl(it) in normalizedTargets }
            if (filtered.size != playlist.trackUrls.size) playlist.copy(trackUrls = filtered, updatedAtMs = now) else playlist
        }
        val next = snapshot.copy(
            likedUrls = nextLikes,
            playlists = nextPlaylists,
            categories = snapshot.categories.copy(tracks = snapshot.categories.tracks - categoryKeys),
        )
        if (next != snapshot) commitLocked(next)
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
        publishLocked(next)
    }

    private fun publishLocked(next: StoreSnapshot) {
        snapshot = next
        _likedUrls.value = next.likedUrls.mapTo(LinkedHashSet()) { normalizeUrl(it) }
        _playlists.value = next.playlists
        _categories.value = next.categories
        _pendingTrackCount.value = next.pendingTrackCount()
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
        private const val MAX_CREATOR_COVER_BYTES = 16 * 1024 * 1024
        private const val MAX_BACKUP_COVER_BYTES = 32 * 1024 * 1024
        private const val MAX_MEDIA_DIGEST_BYTES = 512L * 1024 * 1024
        private const val MEDIA_DIGEST_TIMEOUT_MS = 30_000L
        private val SHA256 = Regex("[0-9a-f]{64}")

        fun normalizeUrl(raw: String): String {
            val trimmed = raw.trim()
            return if (trimmed.startsWith("file://")) trimmed.removePrefix("file://") else trimmed
        }
    }
}

internal fun LocalOfflineRepository.StoreSnapshot.pendingTrackCount(): Int = pendingTrackUrls().count()

private fun LocalOfflineRepository.StoreSnapshot.pendingTrackUrls(): Sequence<String> =
    (likedUrls.asSequence() + playlists.asSequence().flatMap { it.trackUrls.asSequence() } + categories.tracks.keys.asSequence())
        .filter { it.startsWith("pending-local:") }.distinct()

internal fun LocalOfflineRepository.OfflinePlaylist.reordered(
    expected: List<String>,
    order: List<String>,
): LocalOfflineRepository.OfflinePlaylist {
    require(trackUrls == expected)
    require(order.size == expected.size && order.groupingBy { it }.eachCount() == expected.groupingBy { it }.eachCount())
    return if (order == expected) this else copy(trackUrls = order, updatedAtMs = System.currentTimeMillis())
}

private fun GeneratedTrack.mediaIdentity(sourceTrackKey: String? = null) = LocalOfflineRepository.MediaIdentity(
    name.trim(), artist.trim(), album?.trim(), durationMs?.takeIf { it > 0 }, sourceTrackKey,
)

private fun LocalOfflineRepository.StoreSnapshot.detachMedia(
    tracksByKey: Map<String, GeneratedTrack>,
    keys: Set<String>? = null,
): LocalOfflineRepository.StoreSnapshot {
    val references = likedUrls + playlists.flatMap { it.trackUrls } + categories.tracks.keys
    val localReferences = references.filter { isLocalAudioPath(it) && (keys == null || localCategoryTrackKey(it) in keys) }
    if (localReferences.isEmpty()) return this
    val placeholders = localReferences.map(::localCategoryTrackKey).distinct().associateWith { "pending-local:${UUID.randomUUID()}" }
    val identities = placeholders.mapNotNull { (key, placeholder) ->
        val track = tracksByKey[key] ?: return@mapNotNull null
        placeholder to track.mediaIdentity(sourceTrackKey = key)
    }.toMap()
    val replacements = localReferences.distinct().associateWith { placeholders.getValue(localCategoryTrackKey(it)) }
    return relinkTracks(replacements, touchPlaylists = false).copy(pendingMedia = pendingMedia + identities)
}

private fun LocalOfflineRepository.StoreSnapshot.withResolvedMedia(
    replacements: Map<String, String>,
): LocalOfflineRepository.StoreSnapshot {
    if (replacements.isEmpty()) return this
    return relinkTracks(replacements, touchPlaylists = false).copy(pendingMedia = pendingMedia - replacements.keys)
}

internal fun LocalOfflineRepository.StoreSnapshot.relinkTracks(
    replacements: Map<String, String>,
    touchPlaylists: Boolean = true,
): LocalOfflineRepository.StoreSnapshot {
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
            if (urls == playlist.trackUrls) playlist else playlist.copy(
                trackUrls = urls,
                updatedAtMs = if (touchPlaylists) System.currentTimeMillis() else playlist.updatedAtMs,
            )
        },
        categories = categories.copy(tracks = movedCategories),
    )
}
