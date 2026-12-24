package com.lastwave.app.data.playlist

import android.content.Context
import android.util.Log
import androidx.compose.runtime.Immutable
import com.lastwave.app.data.local.db.SavedPlaylistDao
import com.lastwave.app.data.local.db.SavedPlaylistEntity
import com.lastwave.app.data.generate.GeneratedTrack
import com.lastwave.app.data.generate.isLocalFile
import com.lastwave.app.data.generate.StoredTrack
import com.lastwave.app.data.generate.pinnedWithVideoIdsPreserving
import com.lastwave.app.data.generate.sameSongAs
import com.lastwave.app.data.generate.toGenerated
import com.lastwave.app.data.generate.toStored
import com.lastwave.app.data.generate.youtubeVideoIdOrNull
import com.lastwave.app.data.localmusic.LocalOfflineRepository
import com.lastwave.app.data.localmusic.requireExistingVideoAudio
import com.lastwave.app.data.music.InnerTubeMusicApi
import com.lastwave.app.util.FileExportHelper
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import java.io.FileNotFoundException
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import java.util.concurrent.atomic.AtomicBoolean

/** Port of playlist.js's `lw_playlists` model: id, title, subtitle, mode,
 *  tracks, date. [id] doubles as the creation timestamp (matches the
 *  original's `Date.now()`-based id). */
@Immutable
data class SavedPlaylist(
    val id: Long,
    val title: String,
    val subtitle: String,
    val mode: String,
    val tracks: List<GeneratedTrack>,
    val createdAtMillis: Long,
    val discoverSignature: String? = null,
    val customCoverUri: String? = null,
    val isPinned: Boolean = false,
    /** Non-null only for a connected-account playlist that has not been made local. */
    val remotePlaylistId: String? = null,
    val remoteArtworkUrl: String? = null,
    val remoteTrackCount: Int? = null,
)

val SavedPlaylist.isYouTubeOnly: Boolean
    get() = remotePlaylistId != null

internal fun SavedPlaylist.containsSong(track: GeneratedTrack): Boolean =
    tracks.any { it.sameSongAs(track) }

internal data class PlaylistTrackWrite(val playlist: SavedPlaylist, val added: Boolean)

private const val MAX_SAVED_PLAYLISTS = 20
private const val STARTUP_SYNC_WAIT_MS = 2_000L
private const val TAG = "PlaylistRepository"

const val LIKED_SONGS_MODE = "liked"

/**
 * This app's own liked list.
 *
 * Named apart from YouTube Music's "Liked Music" so the two are never confused: they
 * hold the same songs, and each of them can be switched off on its own.
 */
const val LIKED_SONGS_TITLE = "Liked Songs"

/** YouTube Music's own liked list. */
const val LIKED_YT_SONGS_TITLE = "Liked Yt Song"

/** What this app's liked list was called before it was renamed. */
const val LEGACY_LIKED_SONGS_TITLE = "Liked Local Song"

/** Built-in playlist holding audio files imported from the device. */
const val LOCAL_SONGS_MODE = "local"
const val LOCAL_SONGS_TITLE = "Local songs"

@Singleton
class PlaylistRepository @Inject constructor(
    private val dao: SavedPlaylistDao,
    private val fileExportHelper: FileExportHelper,
    private val exportEvents: PlaylistExportEvents,
    private val publicMirror: PlaylistPublicMirror,
    private val innerTube: InnerTubeMusicApi,
    @ApplicationContext private val context: Context,
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val _changes = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val changes = _changes.asSharedFlow()
    private val likedSongsMutex = Mutex()
    private val saveMutex = Mutex()

    val playlists: Flow<List<SavedPlaylist>> = flow {
        try {
            emit(getAll())
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Log.e(TAG, "Initial playlist read failed", error)
            emit(emptyList())
        }
        changes.collect {
            // A failed re-read must not tear down every collector (the UI plus
            // the YT library projection collect this flow): keep serving the
            // last good list until the next change event.
            val updated = try {
                getAll()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Log.e(TAG, "Playlist re-read failed", error)
                null
            }
            if (updated != null) emit(updated)
        }
    }

    // Fire-and-forget scope for the public Downloads export copy — outlives
    // any single screen's viewModelScope (it's a Singleton), and its own
    // failure must never fail or delay save() itself.
    private val exportScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val publicMirrorWriteMutex = Mutex()
    private val publicMirrorExportMutex = Mutex()
    private val startupSync = exportScope.async {
        com.lastwave.app.StartupTrail.timedSuspend("library.mirrorRestore") {
            publicMirrorWriteMutex.withLock {
                runCatching { publicMirror.restoreIfDatabaseEmpty() }
            }
                .onSuccess { restored ->
                    if (restored > 0) _changes.tryEmit(Unit)
                }
                .onFailure { error ->
                    Log.e(TAG, "Playlist JSON startup sync failed; continuing with Room", error)
                }
        }
    }
    @Volatile private var startupSyncTimedOut = false

    private suspend fun awaitStartupSync() {
        if (startupSyncTimedOut) return
        if (withTimeoutOrNull(STARTUP_SYNC_WAIT_MS) { startupSync.await() } == null) {
            startupSyncTimedOut = true
        }
    }

    private suspend fun filterPlayable(tracks: List<GeneratedTrack>): List<GeneratedTrack> =
        tracks.pinnedWithVideoIdsPreserving(innerTube)

    private val videoIdBackfillOnce = AtomicBoolean(false)

    private fun GeneratedTrack.needsVideoIdBackfill(): Boolean =
        !isLocalFile() && youtubeVideoIdOrNull() == null && name.isNotBlank()

    /** One-shot per process: pins ids for rows saved before list-time pinning
     *  existed, then persists them so the work never repeats. Fire-and-forget
     *  on [exportScope]; playback never waits on it. Strictly preserves all tracks. */
    private fun backfillMissingVideoIdsOnce(loaded: List<SavedPlaylist>) {
        if (loaded.none { playlist ->
            playlist.tracks.any { it.needsVideoIdBackfill() }
        }) return
        if (!videoIdBackfillOnce.compareAndSet(false, true)) return
        exportScope.launch {
            try {
                var changed = false
                for (entity in dao.getAll()) {
                    val domain = runCatching { entity.toDomain() }.getOrNull() ?: continue
                    if (domain.tracks.none { it.needsVideoIdBackfill() }) continue
                    val pinned = domain.tracks.pinnedWithVideoIdsPreserving(innerTube)
                    val hasNewPins = pinned.zip(domain.tracks).any { (newTrack, oldTrack) -> newTrack.url != oldTrack.url }
                    if (!hasNewPins) continue
                    // Compare-and-swap: resolving ids takes seconds to minutes, and a
                    // blind upsert of this old snapshot wiped likes and adds made
                    // meanwhile. A row that changed is skipped (retried next launch).
                    if (dao.updateTracksIfUnchanged(entity.id, entity.tracksJson, entity.withTracks(pinned).tracksJson) > 0) {
                        changed = true
                    }
                }
                if (changed) _changes.tryEmit(Unit)
            } catch (error: CancellationException) {
                throw error
            } catch (e: Exception) {
                Log.e(TAG, "VideoId backfill failed; will retry next launch", e)
                videoIdBackfillOnce.set(false)
            }
        }
    }


    /** Newest first — matches _plRenderSaved()'s display order (the
     *  original reverses its append-ordered array before rendering). */
    suspend fun getAll(): List<SavedPlaylist> {
        return try {
            dao.getAll().toDomainSorted()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Log.e(TAG, "Failed to read playlists from Room DAO", error)
            // Transient failure (e.g. a sync write holding the database lock,
            // a settling migration): retry the live read once before giving
            // up on it.
            readAllOrNull("Playlist read retry failed")?.let { return it.toDomainSorted() }
            // Only a genuinely empty database may be repopulated from the
            // public mirror — that is exactly what restoreIfDatabaseEmpty()
            // checks. A non-empty database means the read itself failed.
            val restored = orNull("Public mirror restore check failed") {
                publicMirrorWriteMutex.withLock { publicMirror.restoreIfDatabaseEmpty() }
            } ?: 0
            if (restored > 0) {
                readAllOrNull("Playlist read after mirror restore failed")?.let { return it.toDomainSorted() }
            }
            // Never substitute the public mirror snapshot for a failed read.
            // That file lags behind Room, and callers treat this list as
            // authoritative: the YouTube sync's orphan sweep deletes the
            // user's remote mirrors for every playlist merely missing from a
            // stale snapshot, the Liked Songs bootstrap stacks a duplicate
            // row, and save()'s dedupe stacks same-title siblings. Surface
            // the failure instead so each caller skips the operation —
            // display callers already catch a throwing read.
            throw error
        }
    }

    /** Runs [block]; a failure (never a cancellation) is logged as [failureLog] and becomes null. */
    private inline fun <T> orNull(failureLog: String, block: () -> T): T? = try {
        block()
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        Log.w(TAG, failureLog, error)
        null
    }

    /** Coordinates playlist replacement and additions with local-file reference cleanup. */
    internal suspend fun <T> withTrackReferenceLease(block: suspend () -> T): T {
        val owner = Any()
        try {
            val acquired = withTimeoutOrNull(STARTUP_SYNC_WAIT_MS) {
                startupSync.await()
                saveMutex.lock(owner)
                publicMirrorWriteMutex.lock(owner)
                true
            }
            if (acquired == null) throw IOException("Playlist storage is busy")
            return block()
        } finally {
            if (publicMirrorWriteMutex.holdsLock(owner)) publicMirrorWriteMutex.unlock(owner)
            if (saveMutex.holdsLock(owner)) saveMutex.unlock(owner)
        }
    }

    /** Keeps playlist additions from changing local-file references while files are reclaimed. */
    internal suspend fun withTrackUrls(block: suspend (Collection<String>) -> Unit) =
        withTrackReferenceLease {
            block(trackUrlsWhileTrackReferenceLeaseHeld())
        }

    /** Reads playlist URLs for callers that already hold [withTrackReferenceLease]. */
    internal suspend fun trackUrlsWhileTrackReferenceLeaseHeld(): Collection<String> =
        playlistTrackListsWhileTrackReferenceLeaseHeld().flatMap { tracks -> tracks.map(GeneratedTrack::url) }

    internal suspend fun playlistTrackListsWhileTrackReferenceLeaseHeld(): List<List<GeneratedTrack>> =
        dao.getAll().map { entity ->
            json.decodeFromString<List<StoredTrack>>(entity.tracksJson).map(StoredTrack::toGenerated)
        }

    /** Removes local-song rows and returns the retained tracks while the caller holds [withTrackReferenceLease]. */
    internal suspend fun removeLocalSongsWhileTrackReferenceLeaseHeld(removals: Set<String>): List<GeneratedTrack> {
        val entity = dao.getNewestByMode(LOCAL_SONGS_MODE) ?: return emptyList()
        val tracks = json.decodeFromString<List<StoredTrack>>(entity.tracksJson).map(StoredTrack::toGenerated)
        val retainedTracks = tracks.filterNot { it.url in removals }
        if (retainedTracks.size != tracks.size) persistLocked(entity.withTracks(retainedTracks))
        return retainedTracks
    }

    private suspend fun readAllOrNull(failureLog: String): List<SavedPlaylistEntity>? =
        orNull(failureLog) { dao.getAll() }

    // Room resumes on the caller's dispatcher, which for screens is Main: decoding
    // every playlist's track JSON there dropped frames on large libraries.
    private suspend fun List<SavedPlaylistEntity>.toDomainSorted(): List<SavedPlaylist> =
        withContext(Dispatchers.Default) {
            mapNotNull { entity ->
                runCatching { entity.toDomain() }.getOrNull()
            }
                .sortedByDescending { it.createdAtMillis }
                .also { backfillMissingVideoIdsOnce(it) }
        }

    suspend fun getById(id: Long): SavedPlaylist? {
        return try {
            dao.getById(id)?.toDomain() ?: getAll().firstOrNull { it.id == id }
        } catch (error: CancellationException) {
            throw error
        } catch (e: Exception) {
            Log.e(TAG, "Failed to get playlist $id from Room DAO", e)
            try {
                getAll().firstOrNull { it.id == id }
            } catch (fallbackError: CancellationException) {
                throw fallbackError
            } catch (fallbackError: Exception) {
                Log.e(TAG, "Fallback playlist lookup failed for $id", fallbackError)
                null
            }
        }
    }

    /**
     * Saves a new playlist. Guards against accidental double-saves the same
     * way the original's savePlaylist() does: skips saving only when an existing
     * playlist has the same title and complete ordered track identity.
     * Returns the saved playlist, or the pre-existing duplicate if skipped.
     */
    suspend fun save(
        title: String,
        subtitle: String,
        mode: String,
        tracks: List<GeneratedTrack>,
        discoverSignature: String? = null,
    ): SavedPlaylist = saveMutex.withLock {
        saveLocked(title, subtitle, mode, tracks, existing = getAll(), discoverSignature = discoverSignature)
    }

    private suspend fun saveLocked(
        title: String,
        subtitle: String,
        mode: String,
        tracks: List<GeneratedTrack>,
        existing: List<SavedPlaylist>,
        discoverSignature: String? = null,
        isPinned: Boolean = false,
    ): SavedPlaylist {
        tracks.forEach { requireExistingVideoAudio(context.filesDir, it.url) }
        val rawTracks = if (mode == LIKED_SONGS_MODE) {
            val seen = mutableListOf<GeneratedTrack>()
            tracks.forEach { t -> if (seen.none { it.sameSongAs(t) }) seen.add(t) }
            seen
        } else tracks
        val playableTracks = if (mode == "custom" && tracks.isEmpty()) emptyList() else filterPlayable(rawTracks)
        existing.firstOrNull {
            it.mode == mode &&
                it.title.equals(title, ignoreCase = true) &&
                (sameOrderedTrackIdentity(it.tracks, playableTracks) || playableTracks.isEmpty())
        }
            ?.let { return it }

        // Same title+mode but different content (double-tap generate race,
        // re-import, progressive album save): suffix instead of stacking an
        // identical-titled sibling that reads as a duplication bug.
        var finalTitle = title
        var counter = 2
        while (existing.any { it.mode == mode && it.title.equals(finalTitle, ignoreCase = true) }) {
            finalTitle = "$title ${counter++}"
        }

        val entity = SavedPlaylistEntity(
            id = maxOf(System.currentTimeMillis(), (existing.maxOfOrNull { it.id } ?: 0L) + 1L),
            title = finalTitle,
            subtitle = subtitle,
            mode = mode,
            tracksJson = json.encodeToString(playableTracks.map { it.toStored() }),
            createdAtMillis = System.currentTimeMillis(),
            discoverSignature = discoverSignature,
            isPinned = isPinned,
        )
        dao.upsert(entity)
        if (mode != "custom" && mode != LIKED_SONGS_MODE && mode != LOCAL_SONGS_MODE) {
            try {
                dao.trimGeneratedToNewest(MAX_SAVED_PLAYLISTS)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Exception) {
                Log.w(TAG, "Could not trim older generated playlists", error)
            }
        }

        // No automatic copy to public Downloads: files there are only
        // created by an explicit export (see exportPublicMirror).
        notifyChanged()
        return entity.toDomain()
    }

    private fun sameOrderedTrackIdentity(
        existing: List<GeneratedTrack>,
        incoming: List<GeneratedTrack>,
    ): Boolean = existing.size == incoming.size && existing.zip(incoming).all { (left, right) ->
        left.sameSongAs(right)
    }

    /**
     * Newest playlist with this title in the given mode (custom album saves
     * included), or null. Lets callers detect an already-saved album without
     * creating a same-title duplicate.
     */
    suspend fun findByTitle(title: String, mode: String = "custom"): SavedPlaylist? {
        val cleanTitle = title.trim()
        if (cleanTitle.isBlank() || cleanTitle.equals(LIKED_SONGS_TITLE, ignoreCase = true)) return null
        return runCatching { getAll() }.getOrDefault(emptyList())
            .firstOrNull { it.mode == mode && it.title.equals(cleanTitle, ignoreCase = true) }
    }

    suspend fun createCustom(title: String): SavedPlaylist {
        val cleanTitle = title.trim()
        awaitStartupSync()
        if (cleanTitle.equals(LIKED_SONGS_TITLE, ignoreCase = true)) return ensureLikedSongs()
        return save(
            title = cleanTitle,
            subtitle = "Custom playlist",
            mode = "custom",
            tracks = emptyList(),
        )
    }

    internal suspend fun createCustomWithTrack(title: String, track: GeneratedTrack): PlaylistTrackWrite {
        val cleanTitle = title.trim()
        awaitStartupSync()
        return saveMutex.withLock {
            val existing = getAll()
            val sameTitle = existing.firstOrNull { it.mode == "custom" && it.title.equals(cleanTitle, ignoreCase = true) }
            when {
                sameTitle != null -> addTrackLocked(checkNotNull(dao.getById(sameTitle.id)), track, allowDuplicate = false)
                cleanTitle.equals(LIKED_SONGS_TITLE, ignoreCase = true) -> saveLikedSongsLocked(existing, track)
                else -> PlaylistTrackWrite(
                    saveLocked(cleanTitle, "Custom playlist", "custom", listOf(track), existing = existing),
                    added = true,
                )
            }
        }
    }

    suspend fun rename(id: Long, title: String): SavedPlaylist? {
        awaitStartupSync()
        return saveMutex.withLock {
            val entity = dao.getById(id) ?: return@withLock null
            val cleanTitle = title.trim()
            if (entity.mode == LIKED_SONGS_MODE || cleanTitle.equals(LIKED_SONGS_TITLE, ignoreCase = true)) {
                return@withLock entity.toDomain()
            }
            if (cleanTitle.isBlank()) return@withLock entity.toDomain()
            persistLocked(entity.copy(title = cleanTitle))
        }
    }

    suspend fun setCustomCover(id: Long, uri: String?): SavedPlaylist? {
        awaitStartupSync()
        return saveMutex.withLock {
            val entity = dao.getById(id) ?: return@withLock null
            val cleanUri = uri?.trim()?.takeIf { it.isNotBlank() }
            persistLocked(entity.copy(customCoverUri = cleanUri))
        }
    }

    suspend fun setPinned(id: Long, pinned: Boolean): SavedPlaylist? {
        awaitStartupSync()
        return saveMutex.withLock {
            val entity = dao.getById(id) ?: return@withLock null
            if (entity.isPinned == pinned) return@withLock entity.toDomain()
            persistLocked(entity.copy(isPinned = pinned))
        }
    }

    /**
     * Appends a track, serialized through [saveMutex] like [moveTrack]: the
     * duplicate check reads the just-written row, so a double-tap (or a
     * confirm dialog tapped twice) can never stack the same track twice.
     */
    suspend fun addTrack(
        id: Long,
        track: GeneratedTrack,
        allowDuplicate: Boolean = false,
    ): SavedPlaylist? = addTrackWithResult(id, track, allowDuplicate)?.playlist

    internal suspend fun addTrackWithResult(
        id: Long,
        track: GeneratedTrack,
        allowDuplicate: Boolean = false,
    ): PlaylistTrackWrite? {
        awaitStartupSync()
        return saveMutex.withLock {
            val entity = dao.getById(id) ?: return@withLock null
            addTrackLocked(entity, track, allowDuplicate)
        }
    }

    private suspend fun addTrackLocked(
        entity: SavedPlaylistEntity,
        track: GeneratedTrack,
        allowDuplicate: Boolean,
    ): PlaylistTrackWrite {
        val playlist = entity.toDomain()
        if (playlist.mode != "custom" && playlist.mode != LIKED_SONGS_MODE) {
            return PlaylistTrackWrite(playlist, added = false)
        }
        if ((playlist.mode == LIKED_SONGS_MODE || !allowDuplicate) && playlist.containsSong(track)) {
            return PlaylistTrackWrite(playlist, added = false)
        }
        requireExistingVideoAudio(context.filesDir, track.url)
        val trackToAdd = filterPlayable(listOf(track)).single()
        val updatedTracks = if (playlist.mode == LIKED_SONGS_MODE) {
            listOf(trackToAdd) + playlist.tracks
        } else {
            playlist.tracks + trackToAdd
        }
        return PlaylistTrackWrite(persistLocked(entity.withTracks(updatedTracks)), added = true)
    }

    suspend fun removeTrack(id: Long, index: Int): SavedPlaylist? {
        awaitStartupSync()
        return saveMutex.withLock {
            val entity = dao.getById(id) ?: return@withLock null
            val playlist = entity.toDomain()
            if (index !in playlist.tracks.indices) return@withLock playlist
            persistLocked(entity.withTracks(playlist.tracks.toMutableList().apply { removeAt(index) }))
        }
    }

    /**
     * Permanently moves a track within a local playlist and persists the new
     * order to Room (source of truth). No-op for out-of-range indices.
     * Serialized through [saveMutex]: a drag fires one persist per crossed
     * row, and concurrent read-modify-writes would otherwise lose moves so
     * the order snaps back instead of sticking.
     */
    suspend fun moveTrack(id: Long, fromIndex: Int, toIndex: Int): SavedPlaylist? {
        if (fromIndex == toIndex) return getById(id)
        awaitStartupSync()
        return saveMutex.withLock {
            val entity = dao.getById(id) ?: return@withLock null
            val playlist = entity.toDomain()
            if (fromIndex !in playlist.tracks.indices || toIndex !in playlist.tracks.indices) return@withLock playlist
            persistLocked(entity.withTracks(playlist.tracks.toMutableList().apply { add(toIndex, removeAt(fromIndex)) }))
        }
    }

    suspend fun getLocalSongs(): SavedPlaylist? = newestOfMode(LOCAL_SONGS_MODE)

    /** Creates the built-in "Local songs" playlist (pinned) when absent. */
    suspend fun ensureLocalSongs(): SavedPlaylist = likedSongsMutex.withLock {
        getLocalSongs()?.let { return@withLock it }
        val created = save(
            title = LOCAL_SONGS_TITLE,
            subtitle = "Audio files imported from this device",
            mode = LOCAL_SONGS_MODE,
            tracks = emptyList(),
        )
        setPinned(created.id, true) ?: created.copy(isPinned = true)
    }

    /**
     * Merges an import pass into "Local songs" under [saveMutex], so a
     * removal made in the UI while a scan runs is never overwritten. Rows
     * whose file path is in [updates] get the fresh metadata; [additions]
     * not already present (by path) are appended in order.
     * Automatically deduplicates rows so songs are never present twice.
     */
    suspend fun mergeLocalSongs(
        updates: Map<String, GeneratedTrack>,
        additions: List<GeneratedTrack>,
        removals: Set<String> = emptySet(),
    ): SavedPlaylist? {
        val target = ensureLocalSongs()
        return saveMutex.withLock {
            val entity = dao.getById(target.id) ?: return@withLock null
            val current = entity.toDomain().tracks
            val keptExisting = if (removals.isEmpty()) current else current.filterNot { it.url in removals }
            val rawMerged = keptExisting.map { updates[it.url] ?: it } + additions

            val seenUrls = mutableSetOf<String>()
            val seenKeys = mutableSetOf<String>()
            val merged = mutableListOf<GeneratedTrack>()
            for (track in rawMerged) {
                val url = track.url.trim()
                val key = "${track.name.trim().lowercase()}|${track.artist.trim().lowercase()}"
                val isNewByUrl = url.isNotBlank() && seenUrls.add(url)
                val isNewByKey = (url.isBlank() || isNewByUrl) && seenKeys.add(key)
                if (isNewByUrl || (url.isBlank() && isNewByKey)) {
                    merged.add(track)
                }
            }

            if (merged == current) return@withLock entity.toDomain()
            persistLocked(entity.withTracks(merged))
        }
    }

    suspend fun getLikedSongs(): SavedPlaylist? = newestOfMode(LIKED_SONGS_MODE)

    internal suspend fun saveLocalVideoCover(video: GeneratedTrack, addIfMissing: Boolean): Unit = withTrackReferenceLease {
        val path = LocalOfflineRepository.normalizeUrl(video.url)
        fun matches(track: GeneratedTrack) = track.isVideo && LocalOfflineRepository.normalizeUrl(track.url) == path

        val localId = dao.getNewestByMode(LOCAL_SONGS_MODE)?.id
        val entities = dao.getAll()
        val updates = entities.mapNotNull { entity ->
            val current = entity.toDomain().tracks
            val updated = if (entity.id == localId && current.none(::matches)) {
                if (!addIfMissing) throw FileNotFoundException("Saved video is unavailable")
                current + video
            } else {
                current.map { track ->
                    if (matches(track)) track.copy(artworkUrl = video.artworkUrl) else track
                }
            }
            if (updated == current) null else entity to entity.withTracks(updated).tracksJson
        }
        val newPlaylist = if (localId == null) {
            if (!addIfMissing) throw FileNotFoundException("Saved video is unavailable")
            val now = System.currentTimeMillis()
            SavedPlaylistEntity(
                id = maxOf(now, (entities.maxOfOrNull { it.id } ?: 0L) + 1L),
                title = LOCAL_SONGS_TITLE,
                subtitle = "Audio files imported from this device",
                mode = LOCAL_SONGS_MODE,
                tracksJson = json.encodeToString(listOf(video.toStored())),
                createdAtMillis = now,
                isPinned = true,
            )
        } else null
        if (updates.isNotEmpty() || newPlaylist != null) {
            dao.saveTrackLists(updates, newPlaylist)
            notifyChanged()
        }
    }

    /** Every like and local import looks this up: read the one row instead of
     *  decoding the whole library. A failed read takes the full path, which retries. */
    private suspend fun newestOfMode(mode: String): SavedPlaylist? = try {
        dao.getNewestByMode(mode)?.toDomain()
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        Log.w(TAG, "Direct $mode playlist read failed", error)
        getAll().firstOrNull { it.mode == mode }
    }

    /** Creates the built-in local playlist only when it is genuinely absent. */
    suspend fun ensureLikedSongs(): SavedPlaylist {
        getLikedSongs()?.takeIf { it.title.equals(LIKED_SONGS_TITLE, ignoreCase = true) }?.let { return it }
        awaitStartupSync()
        return saveMutex.withLock { saveLikedSongsLocked(getAll(), initialTrack = null).playlist }
    }

    private suspend fun saveLikedSongsLocked(
        existing: List<SavedPlaylist>,
        initialTrack: GeneratedTrack?,
    ): PlaylistTrackWrite {
        val liked = existing.firstOrNull { it.mode == LIKED_SONGS_MODE }
            ?: existing.firstOrNull { it.title.equals(LEGACY_LIKED_SONGS_TITLE, ignoreCase = true) }
        if (liked == null) {
            val created = saveLocked(
                title = LIKED_SONGS_TITLE,
                subtitle = "Favorite tracks",
                mode = LIKED_SONGS_MODE,
                tracks = listOfNotNull(initialTrack),
                existing = existing,
                isPinned = true,
            )
            return PlaylistTrackWrite(created, added = initialTrack != null)
        }
        val entity = checkNotNull(dao.getById(liked.id))
        val current = when {
            entity.mode != LIKED_SONGS_MODE -> entity.copy(
                title = LIKED_SONGS_TITLE,
                subtitle = "Favorite tracks",
                mode = LIKED_SONGS_MODE,
                isPinned = true,
            )
            !entity.title.equals(LIKED_SONGS_TITLE, ignoreCase = true) -> entity.copy(title = LIKED_SONGS_TITLE)
            else -> entity
        }
        if (initialTrack != null && !liked.containsSong(initialTrack)) {
            return addTrackLocked(current, initialTrack, allowDuplicate = false)
        }
        val saved = if (current == entity) liked else persistLocked(current)
        return PlaylistTrackWrite(saved, added = false)
    }

    /** Internal sync write: unlike normal editing, this also updates generated/imported playlists. */
    suspend fun replaceTracksForSync(
        id: Long,
        tracks: List<GeneratedTrack>,
        expectedTracks: List<GeneratedTrack>? = null,
    ): SavedPlaylist? {
        awaitStartupSync()
        return saveMutex.withLock { replaceTracksForSyncLocked(id, tracks, expectedTracks) }
    }

    private suspend fun replaceTracksForSyncLocked(
        id: Long,
        tracks: List<GeneratedTrack>,
        expectedTracks: List<GeneratedTrack>?,
    ): SavedPlaylist? {
        val entity = dao.getById(id) ?: return null
        val current = entity.toDomain().tracks
        if (expectedTracks != null && current != expectedTracks) return null
        val existingUrls = current.mapTo(HashSet(), GeneratedTrack::url)
        tracks.forEach { if (it.url !in existingUrls) requireExistingVideoAudio(context.filesDir, it.url) }
        val updated = entity.withTracks(tracks)
        if (dao.updateTracksIfUnchanged(id, entity.tracksJson, updated.tracksJson) == 0) return null
        notifyChanged()
        return updated.toDomain()
    }

    /**
     * Persists a YouTube videoId learned at playback time onto stored rows
     * holding the same song (Liked Songs, saved playlists). Blank-id rows
     * always take the id; rows pinned to [replaceVideoId] take it only when
     * that is exactly the dead id being replaced. Other existing ids are
     * never overwritten, and the queue is never reordered or dropped.
     * Serialized through [saveMutex]; best-effort — returns rows updated.
     */
    suspend fun pinVideoIdForSong(
        song: GeneratedTrack,
        videoId: String,
        replaceVideoId: String? = null,
    ): Int {
        if (videoId.isBlank() || song.name.isBlank()) return 0
        awaitStartupSync()
        return saveMutex.withLock {
            var changed = 0
            for (entity in dao.getAll()) {
                val domain = runCatching { entity.toDomain() }.getOrNull() ?: continue
                val pinned = domain.tracks.map { track ->
                    val existingId = track.youtubeVideoIdOrNull()
                    val eligible = !track.isLocalFile() && track.sameSongAs(song) &&
                        (existingId == null || (replaceVideoId != null && existingId == replaceVideoId))
                    if (eligible) {
                        track.copy(url = "https://music.youtube.com/watch?v=$videoId")
                    } else {
                        track
                    }
                }
                if (pinned == domain.tracks) continue
                if (replaceTracksForSyncLocked(entity.id, pinned, domain.tracks) != null) changed++
            }
            changed
        }
    }

    suspend fun delete(id: Long) {
        awaitStartupSync()
        saveMutex.withLock {
            dao.deleteById(id)
            notifyChanged()
        }
    }

    suspend fun clearAll() {
        startupSync.await()
        saveMutex.withLock {
            publicMirrorWriteMutex.withLock {
                publicMirror.clearLibrary()
                _changes.tryEmit(Unit)
            }
        }
    }

    fun publicMirrorPlaylistCount(content: String): Int? = publicMirror.playlistCount(content)

    suspend fun importPublicMirror(content: String): Result<Int> = try {
        withTrackReferenceLease {
            publicMirror.importAndMerge(content).onSuccess { _changes.tryEmit(Unit) }
        }
    } catch (error: IOException) {
        Result.failure(error)
    }

    suspend fun titles(): List<String> = getAll().map { it.title }

    /** Order-preserving signature of a Discover feed's visible tracks — port
     *  of _discTrackSignature(): used to detect "this exact feed is already
     *  saved" before creating a duplicate. */
    fun discoverSignature(tracks: List<GeneratedTrack>): String =
        tracks.joinToString("|") { it.key }

    suspend fun findByDiscoverSignature(signature: String): SavedPlaylist? =
        getAll().firstOrNull { it.discoverSignature == signature }

    /** Writes [updated] and publishes it (JSON mirror + change event). */
    private suspend fun persistLocked(updated: SavedPlaylistEntity): SavedPlaylist {
        dao.upsert(updated)
        notifyChanged()
        return updated.toDomain()
    }

    private fun notifyChanged() {
        // Emit first so the UI refreshes at once (remove/delete used to wait on
        // the mirror file write); the private mirror is refreshed in background.
        _changes.tryEmit(Unit)
        syncPublicMirrorInBackground()
    }

    /** Explicit export only: writes the playlist JSON to Download/EarHaven/Backups. */
    suspend fun exportPublicMirror(): Result<Unit> = withContext(Dispatchers.IO) {
        publicMirrorExportMutex.withLock {
            val content = try {
                withTrackReferenceLease { publicMirror.snapshotForExport() }
            } catch (error: IOException) {
                return@withLock Result.failure(error)
            }
            publicMirror.exportToDownloads(content)
        }
    }

    private fun SavedPlaylistEntity.withTracks(tracks: List<GeneratedTrack>): SavedPlaylistEntity =
        copy(tracksJson = json.encodeToString(tracks.map { it.toStored() }))

    private suspend fun syncPublicMirror() {
        publicMirrorWriteMutex.withLock {
            publicMirror.writeFromDatabase().onFailure { e ->
                Log.e(TAG, "Public playlist JSON sync failed", e)
            }
        }
    }

    // Conflated: a burst of edits (bulk likes, an import) queued one full-library
    // write each. Every write re-reads Room, so one pass after the current one
    // still lands the newest state.
    private val mirrorRequests = Channel<Unit>(Channel.CONFLATED).also { requests ->
        exportScope.launch {
            for (request in requests) {
                // A failed pass (Room read) must not end the writer for the session.
                try {
                    syncPublicMirror()
                } catch (error: Exception) {
                    if (error is CancellationException) throw error
                    Log.e(TAG, "Public playlist JSON sync failed", error)
                }
            }
        }
    }

    private fun syncPublicMirrorInBackground() {
        mirrorRequests.trySend(Unit)
    }

    private fun SavedPlaylistEntity.toDomain(): SavedPlaylist {
        val tracks = try {
            json.decodeFromString<List<StoredTrack>>(tracksJson).map { it.toGenerated() }
        } catch (e: Exception) {
            Log.w(TAG, "Standard decode failed for playlist $id tracks, trying resilient element decode", e)
            try {
                val element = json.parseToJsonElement(tracksJson)
                if (element is JsonArray) {
                    element.mapNotNull { trackElement ->
                        runCatching {
                            json.decodeFromJsonElement(StoredTrack.serializer(), trackElement).toGenerated()
                        }.getOrNull()
                    }
                } else {
                    emptyList()
                }
            } catch (fallbackError: Exception) {
                Log.e(TAG, "Resilient decode failed for playlist $id tracks", fallbackError)
                emptyList()
            }
        }
        return SavedPlaylist(
            id = id,
            title = title,
            subtitle = subtitle,
            mode = mode,
            tracks = tracks,
            createdAtMillis = createdAtMillis,
            discoverSignature = discoverSignature,
            customCoverUri = customCoverUri,
            isPinned = isPinned,
        )
    }
}
