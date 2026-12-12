package com.lastwave.app.data.localmusic

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.Cursor
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Log
import androidx.core.content.ContextCompat
import com.lastwave.app.data.generate.GeneratedTrack
import com.lastwave.app.data.generate.LocalAudioFormats
import com.lastwave.app.data.generate.isLocalFile
import com.lastwave.app.data.playlist.PlaylistRepository
import com.lastwave.app.data.repository.SongPlayStatsRepository
import com.lastwave.app.playback.AudioHeaderInspector
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

internal class VideoAudioLibraryException(cause: Exception) : IOException(cause)

/**
 * Local music indexer combining:
 * - Multi-folder Storage Access Framework trees
 * - Optional device-wide MediaStore.Audio auto-discovery with smart filtering
 *   for ringtones, alarms, voice recordings, and short SFX clips
 * - Rich tag extraction (track/disc numbers, album artist, duration, embedded
 *   & folder artwork, and `.lrc` sidecar URIs for SAF & filesystem paths)
 * - Direct playback from device storage with automatic pruning of deleted files
 */
@Singleton
class LocalMusicLibrary @Inject constructor(
    @ApplicationContext private val context: Context,
    private val playlistRepository: PlaylistRepository,
    private val offlineRepository: LocalOfflineRepository,
    private val songPlayStatsRepository: SongPlayStatsRepository? = null,
) {
    data class ImportReport(
        val added: Int = 0,
        val updated: Int = 0,
        val unchanged: Int = 0,
        val removed: Int = 0,
        /** Extension -> count of audio files this player cannot open. */
        val unsupported: Map<String, Int> = emptyMap(),
        val failed: Int = 0,
        val bytesCopied: Long = 0L,
        val unreachableFolders: Int = 0,
        val outOfSpace: Boolean = false,
    )

    sealed interface ImportState {
        data object Idle : ImportState
        data class Scanning(val filesFound: Int) : ImportState
        data class Copying(val done: Int, val total: Int, val currentName: String) : ImportState
        data class Finished(val report: ImportReport) : ImportState
    }

    private data class DiscoveredEntry(
        val audioUrl: String,
        val displayName: String,
        val filterPath: String = displayName,
        val docUri: Uri? = null,
        val treeUri: Uri? = null,
        val documentId: String? = null,
        val coverTreeUri: Uri? = null,
        val coverDocumentId: String? = null,
        val lrcUri: String? = null,
        val sizeBytes: Long? = null,
        val mediaStoreAlbumId: Long? = null,
        val prefillTitle: String? = null,
        val prefillArtist: String? = null,
        val prefillAlbum: String? = null,
        val prefillAlbumArtist: String? = null,
        val prefillTrackNumber: Int? = null,
        val prefillDiscNumber: Int? = null,
        val prefillDurationMs: Long? = null,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()
    private var job: Job? = null
    @Volatile private var clearingSavedData = false
    private val prefs by lazy { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE) }

    private val root: File get() = File(context.filesDir, DIR).apply { mkdirs() }
    private val artDir: File get() = File(root, ART_DIR).apply { mkdirs() }
    private val videoAudioDir: File get() = videoAudioDirectory(context.filesDir)
    private val downloadedAudioDir: File get() = File(root, "download-audio")
    private val importedVideoDir: File get() = importedVideoDirectory(context.filesDir)
    private val managedMediaDirs: List<File> get() = listOf(videoAudioDir, downloadedAudioDir, importedVideoDir)
    private val artworkDirs: List<File> get() = listOf(File(root, ART_DIR), File(root, VIDEO_ART_DIR))

    private fun isManagedMediaFile(file: File): Boolean = file.parentFile?.let { it in managedMediaDirs } == true

    private val _state = MutableStateFlow<ImportState>(ImportState.Idle)
    val state: StateFlow<ImportState> = _state.asStateFlow()

    private val _folders = MutableStateFlow(loadFolders())
    val folders: StateFlow<List<Uri>> = _folders.asStateFlow()

    private val _trackFolders = MutableStateFlow<Map<String, String>>(loadStringMap(KEY_TRACK_FOLDERS))
    val trackFolders: StateFlow<Map<String, String>> = _trackFolders.asStateFlow()

    private val _trackLrcUris = MutableStateFlow<Map<String, String>>(loadStringMap(KEY_TRACK_LRC_URIS))
    val trackLrcUris: StateFlow<Map<String, String>> = _trackLrcUris.asStateFlow()

    private val _autoScanEnabled = MutableStateFlow(prefs.getBoolean(KEY_AUTO_SCAN, true))
    val autoScanEnabled: StateFlow<Boolean> = _autoScanEnabled.asStateFlow()

    private val _filterNonMusicAudio = MutableStateFlow(prefs.getBoolean(KEY_FILTER_NON_MUSIC, true))
    val filterNonMusicAudio: StateFlow<Boolean> = _filterNonMusicAudio.asStateFlow()

    init {
        val autoScan = _folders.value.isNotEmpty() || (_autoScanEnabled.value && hasAudioPermission())
        com.lastwave.app.StartupTrail.mark(
            "library.init",
            "autoScan=$autoScan folders=${_folders.value.size}",
        )
        if (autoScan) {
            rescanAll()
        }
    }

    val isRunning: Boolean get() = job?.isActive == true

    fun hasAudioPermission(): Boolean {
        val permission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_AUDIO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }
        return ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
    }

    fun setAutoScanEnabled(enabled: Boolean) {
        if (clearingSavedData) return
        prefs.edit().putBoolean(KEY_AUTO_SCAN, enabled).apply()
        _autoScanEnabled.value = enabled
        rescanAll()
    }

    fun setFilterNonMusicAudio(enabled: Boolean) {
        if (clearingSavedData) return
        prefs.edit().putBoolean(KEY_FILTER_NON_MUSIC, enabled).apply()
        _filterNonMusicAudio.value = enabled
        rescanAll()
    }

    /** Selected folders define the complete scan scope, even when device auto-scan is enabled. */
    fun addFolderAndImport(treeUri: Uri) {
        if (clearingSavedData) return
        runCatching {
            context.contentResolver.takePersistableUriPermission(treeUri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }.onFailure { Log.w(TAG, "No persistable grant for $treeUri; rescan may fail later", it) }
        val updated = (_folders.value.filterNot { it == treeUri } + treeUri)
        saveFolders(updated)
        rescanAll()
    }

    /** MediaStore is a fallback only when no folders have been selected. */
    fun rescanAll() {
        if (clearingSavedData) return
        val folders = _folders.value
        val useMediaStore = LocalMusicFilters.shouldScanDevice(folders.size, _autoScanEnabled.value)
        launchImport(folders = folders, includeMediaStore = useMediaStore)
    }

    /** Removes a scan source without deleting its files or saved local likes. */
    fun forgetFolder(treeUri: Uri) {
        if (clearingSavedData) return
        runCatching {
            context.contentResolver.releasePersistableUriPermission(treeUri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        saveFolders(_folders.value.filterNot { it == treeUri })
        rescanAll()
    }

    /** Clears the scan index and offline organization, leaving selected source files intact. */
    internal suspend fun clearSavedData(downloadFolder: Uri?) = withContext(Dispatchers.Main.immediate) {
        check(!clearingSavedData) { "Local library reset already in progress" }
        clearingSavedData = true
        try {
            job?.cancel()
            withTimeoutOrNull(30_000L) { job?.join(); true }
                ?: throw IOException("Local music scan could not be stopped")
            job = null
            withContext(Dispatchers.IO) {
                mutex.withLock {
                    val folders = _folders.value
                    val resolver = context.contentResolver
                    for (grant in resolver.persistedUriPermissions) {
                        val uri = grant.uri
                        val read = grant.isReadPermission && (uri in folders || uri == downloadFolder)
                        val write = grant.isWritePermission && uri == downloadFolder
                        val flags = (if (read) Intent.FLAG_GRANT_READ_URI_PERMISSION else 0) or
                            (if (write) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0)
                        if (flags == 0) continue
                        try {
                            resolver.releasePersistableUriPermission(uri, flags)
                        } catch (error: SecurityException) {
                            if (resolver.persistedUriPermissions.any {
                                    it.uri == uri && ((read && it.isReadPermission) || (write && it.isWritePermission))
                                }) throw error
                        }
                    }
                    if (!prefs.edit().clear().putBoolean(KEY_AUTO_SCAN, false).commit()) {
                        throw IOException("Could not reset local scan preferences")
                    }
                    _folders.value = emptyList()
                    _trackFolders.value = emptyMap()
                    _trackLrcUris.value = emptyMap()
                    _autoScanEnabled.value = false
                    _filterNonMusicAudio.value = true
                    _state.value = ImportState.Idle
                    offlineRepository.clearSavedData()
                    for (directory in artworkDirs) {
                        directory.listFiles()?.forEach { cover ->
                            if (cover.isFile && !cover.delete()) throw IOException("Could not clear cached local artwork")
                        }
                    }
                    playlistRepository.clearAll()
                    for (directory in managedMediaDirs) {
                        directory.listFiles()?.forEach { file ->
                            if (file.isFile && !file.delete()) throw IOException("Could not clear saved local media")
                        }
                    }
                    songPlayStatsRepository?.clearAll()
                }
            }
        } finally {
            clearingSavedData = false
        }
    }

    suspend fun removeTracks(urls: Collection<String>): Int = withContext(Dispatchers.IO) {
        if (urls.isEmpty()) return@withContext 0
        mutex.withLock {
            playlistRepository.withTrackReferenceLease {
                offlineRepository.withTrackUrls { offlineReferences ->
                    val protectedManagedMedia = urls.mapTo(HashSet(), LocalOfflineRepository.Companion::normalizeUrl)
                        .filterTo(HashSet()) { url ->
                            url in offlineReferences && isManagedMediaFile(File(url))
                        }
                    val removalSet = urls.filterNotTo(HashSet()) {
                        LocalOfflineRepository.normalizeUrl(it) in protectedManagedMedia
                    }
                    if (removalSet.isEmpty()) return@withTrackUrls protectedManagedMedia.size
                    // Finish the index update and file cleanup together, even if the caller leaves the screen.
                    withContext(NonCancellable) {
                        val retainedCategoryKeys = playlistRepository
                            .removeLocalSongsWhileTrackReferenceLeaseHeld(removalSet)
                            .mapTo(HashSet()) { localCategoryTrackKey(it.url) }
                        offlineRepository.removeTracksWhileTrackUrlLeaseHeld(
                            removalSet,
                            removalSet.mapTo(HashSet(), ::localCategoryTrackKey) - retainedCategoryKeys,
                        )

                        val normalizedRemovalSet = removalSet.mapTo(HashSet(), LocalOfflineRepository.Companion::normalizeUrl)
                        val managedFiles = managedMediaDirs.flatMap { it.listFiles().orEmpty().asList() }
                            .filter { it.absolutePath in normalizedRemovalSet }
                        if (managedFiles.isNotEmpty()) {
                            try {
                                val playlistUrls = playlistRepository.trackUrlsWhileTrackReferenceLeaseHeld()
                                deleteUnreferencedManagedMedia(managedFiles, playlistUrls + offlineReferences)
                            } catch (error: CancellationException) {
                                throw error
                            } catch (error: Exception) {
                                Log.w(TAG, "Could not check playlist references for saved local media", error)
                            }
                        }
                    }
                    protectedManagedMedia.size
                }
            }
        }
    }

    /** Edits the library title while keeping the source file and its URI intact. */
    internal suspend fun renameTrack(url: String, newName: String) = withContext(Dispatchers.IO) {
        val name = newName.trim()
        require(name.length in 1..180 && name.none { it.isISOControl() })
        mutex.withLock {
            if (clearingSavedData) throw IOException("Local library reset in progress")
            val track = playlistRepository.getLocalSongs()?.tracks?.firstOrNull { it.url == url && it.isLocalFile() }
                ?: throw IOException("Local track is no longer available")
            if (track.name == name) return@withLock
            val renamed = track.copy(name = name)
            if (playlistRepository.mergeLocalSongs(mapOf(url to renamed), emptyList()) == null) {
                throw IOException("Could not save local track title")
            }
            songPlayStatsRepository?.renameTrack(track.name, name, track.artist)
        }
    }

    fun acknowledgeReport() {
        if (_state.value is ImportState.Finished) _state.value = ImportState.Idle
    }

    fun folderLabel(treeUri: Uri): String {
        val docId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull() ?: return treeUri.toString()
        val (volume, path) = docId.substringBefore(':') to docId.substringAfter(':', "")
        return when {
            path.isBlank() -> if (volume == "primary") "Internal storage" else volume
            volume == "primary" -> path
            else -> "$volume/$path"
        }
    }

    fun lrcUriFor(trackUrl: String?): String? {
        if (trackUrl.isNullOrBlank()) return null
        _trackLrcUris.value[trackUrl]?.takeIf { it.isNotBlank() }?.let { return it }
        LocalAudioFormats.importedPathOrNull(trackUrl)
            ?.takeIf { !it.startsWith("content://") }
            ?.let { fsPath ->
                val sidecar = LocalAudioFormats.lrcPathFor(fsPath)
                if (File(sidecar).isFile) return sidecar
            }
        return null
    }

    /** Resolves metadata for a single local file/URI opened via Android's "Open With" intent. */
    suspend fun inspectAudioUri(uri: Uri): GeneratedTrack {
        val displayName = resolveDisplayName(uri)
        val audioUrl = resolveSingleAudioUrl(uri)
        return readTrack(
            DiscoveredEntry(
                audioUrl = audioUrl,
                displayName = displayName,
                docUri = if (audioUrl.startsWith("content://")) Uri.parse(audioUrl) else null,
            )
        )
    }

    /** Copies an already validated direct download before its system download record can be removed. */
    suspend fun storeDownloadedAudio(source: Uri, downloadId: String, filename: String): GeneratedTrack =
        withContext(Dispatchers.IO) {
            require(source.scheme == "content" && downloadId.isNotBlank() && filename.isNotBlank())
            mutex.withLock {
                if (clearingSavedData) throw IOException("Local library reset in progress")
                // A codec does not identify its container. Preserve the supplied extension without inventing one.
                val extension = LocalAudioFormats.extensionOf(filename)
                    .takeIf { it.length in 1..16 && it.all { character -> character in 'a'..'z' || character in '0'..'9' } }
                    ?: "audio"
                val output = File(downloadedAudioDir, "${LocalMusicNaming.stableId(downloadId)}.$extension")
                if (output.isFile && output.length() > 0L) {
                    val saved = playlistRepository.getLocalSongs()?.tracks?.firstOrNull {
                        LocalOfflineRepository.normalizeUrl(it.url) == output.absolutePath
                    }
                    if (saved != null) return@withLock saved.copy(url = output.absolutePath)
                    val recovered = findSavedManagedAudio(output)
                        ?: readTrack(DiscoveredEntry(output.absolutePath, filename))
                    currentCoroutineContext().ensureActive()
                    return@withLock withContext(NonCancellable) {
                        val indexed = playlistRepository.mergeLocalSongs(mapOf(recovered.url to recovered), listOf(recovered))
                        if (indexed == null) throw IOException("Could not add downloaded audio to the library")
                        recovered
                    }
                }
                if (!downloadedAudioDir.mkdirs() && !downloadedAudioDir.isDirectory) {
                    throw IOException("Could not create downloaded audio directory")
                }
                val staging = File.createTempFile("download-", ".part", downloadedAudioDir)
                try {
                    val copyContext = currentCoroutineContext()
                    context.contentResolver.openInputStream(source).use { input ->
                        if (input == null) throw FileNotFoundException("Downloaded audio is unavailable")
                        staging.outputStream().use { target ->
                            val buffer = ByteArray(COPY_BUFFER)
                            while (true) {
                                copyContext.ensureActive()
                                val count = input.read(buffer)
                                if (count < 0) break
                                target.write(buffer, 0, count)
                            }
                            target.fd.sync()
                        }
                    }
                    if (staging.length() == 0L) throw IOException("Downloaded audio is empty")
                    copyContext.ensureActive()
                    withContext(NonCancellable) {
                        Files.move(
                            staging.toPath(), output.toPath(),
                            StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING,
                        )
                        try {
                            val downloaded = readTrack(DiscoveredEntry(output.absolutePath, filename))
                            val indexed = playlistRepository.mergeLocalSongs(
                                updates = mapOf(downloaded.url to downloaded), additions = listOf(downloaded),
                            )
                            if (indexed == null) throw IOException("Could not add downloaded audio to the library")
                            downloaded
                        } catch (error: Exception) {
                            output.delete()
                            throw error
                        }
                    }
                } finally {
                    staging.delete()
                }
            }
        }

    private fun videoAudioFilePrefix(source: Uri): String = LocalMusicNaming.stableId(source.toString()) + "-"

    private fun videoAudioFile(source: Uri, sourceDigest: ByteArray): File =
        File(videoAudioDir, "${videoAudioFilePrefix(source)}${videoFingerprint(sourceDigest)}.mp3")

    private fun videoFingerprint(sourceDigest: ByteArray): String {
        require(sourceDigest.size == 32)
        return sourceDigest.joinToString("") { "%02x".format(it) }
    }

    private fun importedVideoSourceId(source: Uri): String {
        val authority = source.authority
        val documentId = if (source.scheme == "content") {
            runCatching { DocumentsContract.getDocumentId(source) }.getOrNull()
        } else null
        val identity = if (authority != null && documentId != null) {
            DocumentsContract.buildDocumentUri(authority, documentId)
        } else source
        return LocalMusicNaming.stableId(identity.toString())
    }

    private fun importedVideoRevisionId(source: Uri, digest: ByteArray): String =
        "${importedVideoSourceId(source)}-${videoFingerprint(digest)}"

    private fun existingImportedVideo(id: String): File? =
        importedVideoDir.listFiles().orEmpty().firstOrNull { it.nameWithoutExtension == id && it.isFile }

    /** Publishes the exact previewed revision and keeps the caller's snapshot available for retry. */
    internal suspend fun storeImportedVideo(
        source: Uri,
        sourceDigest: ByteArray,
        snapshot: File,
        filename: String?,
        title: String,
        durationMs: Long,
        cover: ByteArray?,
    ): GeneratedTrack = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (clearingSavedData) throw IOException("Local library reset in progress")
            val directory = importedVideoDir
            val id = importedVideoRevisionId(source, sourceDigest)
            val extension = filename?.let(LocalAudioFormats::extensionOf)
                ?.takeIf { it.length in 1..16 && it.all { character -> character in 'a'..'z' || character in '0'..'9' } }
                ?: "video"
            val output = existingImportedVideo(id) ?: File(directory, "$id.$extension")
            val indexed = indexedVideo(output.absolutePath)
            val existing = indexed ?: findSavedManagedAudio(output)?.takeIf { it.isVideo }
            val track = existing ?: GeneratedTrack(
                name = title,
                artist = UNKNOWN_ARTIST,
                url = output.absolutePath,
                durationMs = durationMs.takeIf { it > 0L },
                isVideo = true,
            )
            val staging = if (output.isFile && output.length() > 0L) null else {
                stageImportedVideo(snapshot, sourceDigest, directory)
            }
            val imported = try {
                currentCoroutineContext().ensureActive()
                withContext(NonCancellable) {
                    val alreadyExisted = output.exists()
                    staging?.let { publishMediaFile(it, output) }
                    try {
                        val updated = cover?.let { track.copy(artworkUrl = saveImportedVideoArtwork(it)) } ?: track
                        if (cover != null) {
                            playlistRepository.saveLocalVideoCover(updated, addIfMissing = true)
                        } else if (updated != indexed) {
                            val saved = playlistRepository.mergeLocalSongs(
                                updates = mapOf((indexed?.url ?: updated.url) to updated),
                                additions = listOf(updated),
                            )
                            if (saved == null) throw IOException("Could not add imported video to the library")
                        }
                        updated
                    } catch (error: Exception) {
                        if (staging != null && !alreadyExisted && indexed == null) output.delete()
                        throw error
                    }
                }
            } finally {
                staging?.delete()
            }
            if (offlineRepository.pendingTrackCount.value > 0) {
                try {
                    offlineRepository.resolveRestoredTracks(playlistRepository.getLocalSongs()?.tracks.orEmpty())
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // The original and its library entry are already committed. Retry linking on the next import or scan.
                    Log.w(TAG, "Could not reconnect offline references after importing video")
                }
            }
            imported
        }
    }

    internal suspend fun findSavedVideo(url: String): GeneratedTrack? = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (clearingSavedData) return@withLock null
            findEditableVideo(url)
        }
    }

    internal suspend fun findSavedVideoRevision(source: Uri, digest: ByteArray): GeneratedTrack? =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                if (clearingSavedData) return@withLock null
                existingImportedVideo(importedVideoRevisionId(source, digest))?.let { findEditableVideo(it.absolutePath) }
            }
        }

    internal suspend fun updateImportedVideoCover(url: String, cover: ByteArray): GeneratedTrack =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                if (clearingSavedData) throw IOException("Local library reset in progress")
                val track = findEditableVideo(url) ?: throw FileNotFoundException("Saved video is unavailable")
                currentCoroutineContext().ensureActive()
                withContext(NonCancellable) {
                    val updated = track.copy(artworkUrl = saveImportedVideoArtwork(cover))
                    playlistRepository.saveLocalVideoCover(updated, addIfMissing = false)
                    updated
                }
            }
        }

    private suspend fun indexedVideo(path: String): GeneratedTrack? =
        playlistRepository.getLocalSongs()?.tracks?.firstOrNull {
            it.isVideo && LocalOfflineRepository.normalizeUrl(it.url) == path
        }

    private suspend fun findEditableVideo(url: String): GeneratedTrack? {
        val file = File(LocalOfflineRepository.normalizeUrl(url))
        if (file.parentFile != importedVideoDir || !file.isFile || file.length() == 0L ||
            file.canonicalFile.parentFile != importedVideoDir.canonicalFile
        ) return null
        return indexedVideo(file.absolutePath)
    }

    private suspend fun stageImportedVideo(snapshot: File, sourceDigest: ByteArray, directory: File): File {
        if (!directory.mkdirs() && !directory.isDirectory) throw IOException("Could not create imported video directory")
        val staging = File.createTempFile("video-", ".part", directory)
        try {
            val copyContext = currentCoroutineContext()
            val digest = MessageDigest.getInstance("SHA-256")
            snapshot.inputStream().use { input ->
                staging.outputStream().use { target ->
                    val buffer = ByteArray(COPY_BUFFER)
                    while (true) {
                        copyContext.ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        digest.update(buffer, 0, count)
                        target.write(buffer, 0, count)
                    }
                    target.fd.sync()
                }
            }
            if (staging.length() == 0L || !digest.digest().contentEquals(sourceDigest)) {
                throw IOException("The video snapshot is empty or has changed")
            }
            return staging
        } catch (error: Exception) {
            staging.delete()
            throw error
        }
    }

    private fun saveImportedVideoArtwork(bytes: ByteArray): String {
        require(bytes.isNotEmpty())
        val directory = File(root, VIDEO_ART_DIR)
        if (!directory.mkdirs() && !directory.isDirectory) throw IOException("Could not create video artwork directory")
        val output = File(directory, "${LocalMusicNaming.stableId(bytes)}.jpg")
        if (!output.isFile || output.length() != bytes.size.toLong() || !output.readBytes().contentEquals(bytes)) {
            val staging = File.createTempFile("video-cover-", ".part", directory)
            try {
                staging.outputStream().use { stream ->
                    stream.write(bytes)
                    stream.fd.sync()
                }
                publishMediaFile(staging, output)
            } finally {
                staging.delete()
            }
        }
        return Uri.fromFile(output).toString()
    }

    private fun publishMediaFile(staging: File, output: File) {
        Files.move(
            staging.toPath(), output.toPath(),
            StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING,
        )
    }

    internal fun hasVideoAudioRevisions(source: Uri): Boolean {
        val prefix = videoAudioFilePrefix(source)
        return videoAudioDir.listFiles().orEmpty().any { audio ->
            audio.name.startsWith(prefix) && audio.extension == "mp3" && audio.isFile && audio.length() > 0L
        }
    }

    internal suspend fun findConvertedVideoAudio(source: Uri, sourceDigest: ByteArray): GeneratedTrack? =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                if (clearingSavedData) return@withLock null
                findSavedVideoAudio(videoAudioFile(source, sourceDigest))
            }
        }

    internal suspend fun findConvertedVideoAudioByPath(path: String): GeneratedTrack? = withContext(Dispatchers.IO) {
        mutex.withLock {
            val audio = File(path)
            if (clearingSavedData || audio.parentFile != videoAudioDir || audio.extension != "mp3") return@withLock null
            findSavedManagedAudio(audio)
        }
    }

    private suspend fun findSavedVideoAudio(audio: File): GeneratedTrack? =
        accessVideoAudioLibrary { findSavedManagedAudio(audio) }

    private inline fun <T> accessVideoAudioLibrary(operation: () -> T): T = try {
        operation()
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        throw VideoAudioLibraryException(error)
    }

    private suspend fun findSavedManagedAudio(audio: File): GeneratedTrack? {
        if (!audio.isFile || audio.length() == 0L) return null
        val path = audio.absolutePath
        val matches: (GeneratedTrack) -> Boolean = { LocalOfflineRepository.normalizeUrl(it.url) == path }
        val saved = playlistRepository.getLocalSongs()?.tracks?.firstOrNull(matches)
            ?: playlistRepository.getAll().asSequence().flatMap { it.tracks }.firstOrNull(matches)
        // A file left by an interrupted save still needs to be indexed.
        return saved?.copy(url = path)
    }

    /** Keeps app-owned conversions separate from file and folder scans. */
    internal suspend fun storeConvertedVideoAudio(
        source: Uri,
        sourceDigest: ByteArray,
        stagingFile: File,
        title: String,
    ): GeneratedTrack = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (clearingSavedData) throw IOException("Local library reset in progress")
            val output = videoAudioFile(source, sourceDigest)
            findSavedVideoAudio(output)?.let { return@withLock it }
            currentCoroutineContext().ensureActive()
            withContext(NonCancellable) {
                if (!videoAudioDir.mkdirs() && !videoAudioDir.isDirectory) {
                    throw IOException("Could not create video audio directory")
                }
                if (!stagingFile.isFile || stagingFile.length() == 0L) {
                    throw IOException("Converted MP3 is empty or unavailable")
                }
                Files.move(
                    stagingFile.toPath(), output.toPath(),
                    StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING,
                )
                try {
                    val converted = readTrack(DiscoveredEntry(output.absolutePath, "$title.mp3", prefillTitle = title))
                    accessVideoAudioLibrary {
                        playlistRepository.mergeLocalSongs(
                            updates = mapOf(converted.url to converted),
                            additions = listOf(converted),
                        ) ?: throw IOException("Could not add converted MP3 to the library")
                    }
                    converted
                } catch (error: Exception) {
                    output.delete()
                    throw error
                }
            }
        }
    }

    private fun launchImport(folders: List<Uri>, includeMediaStore: Boolean) {
        // A folder/filter change must not be discarded while an earlier scan is running.
        job?.cancel()
        job = scope.launch {
            mutex.withLock {
                _state.value = ImportState.Scanning(0)
                val report = try {
                    com.lastwave.app.StartupTrail.timedSuspend("library.scan") {
                        runImport(folders, includeMediaStore)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "Local import failed", e)
                    ImportReport(failed = 1)
                }
                com.lastwave.app.StartupTrail.mark(
                    "library.scan.result",
                    "added=${report.added} updated=${report.updated} " +
                        "unchanged=${report.unchanged} removed=${report.removed} " +
                        "failed=${report.failed} unsupported=${report.unsupported.size} " +
                        "unreachable=${report.unreachableFolders}",
                )
                _state.value = ImportState.Finished(report)
            }
        }
    }

    private suspend fun runImport(
        folders: List<Uri>,
        includeMediaStore: Boolean,
    ): ImportReport {
        val entries = mutableListOf<DiscoveredEntry>()
        val unsupported = mutableMapOf<String, Int>()
        val unreachable = mutableSetOf<Uri>()
        val filterNonMusic = _filterNonMusicAudio.value

        for (tree in folders) {
            val rootDocId = runCatching { DocumentsContract.getTreeDocumentId(tree) }.getOrNull()
            if (rootDocId == null || !walkSaf(tree, rootDocId, 0, entries, unsupported)) unreachable += tree
        }

        val mediaStoreComplete = if (includeMediaStore) {
            hasAudioPermission() && scanMediaStoreEntries(entries, unsupported)
        } else true

        val existingPlaylist = playlistRepository.ensureLocalSongs()
        val existingTracks = existingPlaylist.tracks
        val existingByUrl = existingTracks.associateBy { it.url }.toMutableMap()

        val managedMediaTracks = existingTracks.filter {
            isManagedMediaFile(File(LocalOfflineRepository.normalizeUrl(it.url)))
        }.mapTo(HashSet()) { it.url }
        val savedVideoSources = existingTracks.asSequence().filter(GeneratedTrack::isVideo)
            .map { File(LocalOfflineRepository.normalizeUrl(it.url)) }
            .filter { it.parentFile == importedVideoDir && it.isFile && it.length() > 0L }
            .map { it.name.substringBefore('-') }
            .toSet()
        val libraryRoot = root
        val legacyTracksByFile = existingTracks.mapNotNull { track ->
            val file = File(LocalOfflineRepository.normalizeUrl(track.url))
            if (file.parentFile == libraryRoot && LocalAudioFormats.isSupported(file.name)) file to track else null
        }.toMap()
        val legacyTrackUrls = legacyTracksByFile.values.mapTo(HashSet(), GeneratedTrack::url)

        val updates = mutableMapOf<String, GeneratedTrack>()
        val additions = mutableListOf<GeneratedTrack>()
        val folderMapping = _trackFolders.value.toMutableMap()
        val lrcMapping = _trackLrcUris.value.toMutableMap()
        val processedUrls = mutableSetOf<String>()
        val rejectedUrls = mutableSetOf<String>()
        val sizes = mutableMapOf<String, Long?>()
        var unchanged = 0
        var failed = 0

        entries.forEachIndexed { index, entry ->
            currentCoroutineContext().ensureActive()
            _state.value = ImportState.Copying(index, entries.size, entry.displayName)
            try {
                val audioUrl = entry.audioUrl
                entry.treeUri?.let { folderMapping[audioUrl] = it.toString() }
                if (entry.lrcUri != null) {
                    lrcMapping[audioUrl] = entry.lrcUri
                } else {
                    LocalAudioFormats.importedPathOrNull(audioUrl)
                        ?.takeIf { !it.startsWith("content://") }
                        ?.let { fsPath ->
                            val sidecar = LocalAudioFormats.lrcPathFor(fsPath)
                            if (File(sidecar).isFile) lrcMapping[audioUrl] = sidecar
                        }
                }

                if (!processedUrls.add(audioUrl)) return@forEachIndexed

                val oldId = if (entry.treeUri != null && entry.documentId != null) {
                    LocalMusicNaming.stableId("${entry.treeUri}|${entry.documentId}")
                } else null
                val ext = LocalAudioFormats.extensionOf(entry.displayName)
                val matchedLegacyTrack = oldId?.let { legacyTracksByFile[File(libraryRoot, "$it.$ext")] }
                val matchedDirect = existingByUrl[audioUrl]
                val size = sourceSize(entry)
                sizes[audioUrl] = size
                if (size == 0L) {
                    rejectedUrls += audioUrl
                    failed++
                    return@forEachIndexed
                }

                val matchedTrack = matchedDirect ?: matchedLegacyTrack
                // A picker URI and the corresponding SAF tree URI identify the same document.
                // Preserve existing audio entries and files which have since become audio-only.
                if (matchedTrack == null && entry.treeUri != null &&
                    entry.docUri?.let { importedVideoSourceId(it) in savedVideoSources } == true &&
                    hasVideoTrack(entry)
                ) {
                    folderMapping.remove(audioUrl)
                    lrcMapping.remove(audioUrl)
                    return@forEachIndexed
                }
                matchedTrack?.let { processedUrls += it.url }
                val freshTrack = if (matchedTrack == null) readTrack(entry) else null
                if (filterNonMusic && LocalMusicFilters.isNonMusicAudio(
                        filePathOrRelative = entry.filterPath,
                        durationMs = freshTrack?.durationMs ?: matchedTrack?.durationMs ?: entry.prefillDurationMs,
                    )
                ) {
                    rejectedUrls += audioUrl
                    matchedTrack?.let { rejectedUrls += it.url }
                    return@forEachIndexed
                }

                if (matchedTrack != null) {
                    val needsMetadataRefresh = matchedTrack.url != audioUrl ||
                        (matchedTrack.durationMs == null && (entry.prefillDurationMs ?: 0L) > 0L) ||
                        matchedTrack.trackNumber == null && entry.prefillTrackNumber != null ||
                        (matchedTrack.lrcUri == null && lrcMapping[audioUrl] != null)

                    if (needsMetadataRefresh) {
                        val enriched = if (matchedTrack.url != audioUrl) {
                            readTrack(entry).let { fresh ->
                                matchedTrack.copy(
                                    url = audioUrl,
                                    trackNumber = matchedTrack.trackNumber ?: fresh.trackNumber,
                                    discNumber = matchedTrack.discNumber ?: fresh.discNumber,
                                    albumArtist = matchedTrack.albumArtist ?: fresh.albumArtist,
                                    durationMs = matchedTrack.durationMs ?: fresh.durationMs,
                                    lrcUri = matchedTrack.lrcUri ?: lrcMapping[audioUrl] ?: fresh.lrcUri,
                                    artworkUrl = matchedTrack.artworkUrl ?: fresh.artworkUrl,
                                    album = matchedTrack.album ?: fresh.album,
                                )
                            }
                        } else {
                            matchedTrack.copy(
                                trackNumber = matchedTrack.trackNumber ?: entry.prefillTrackNumber,
                                discNumber = matchedTrack.discNumber ?: entry.prefillDiscNumber,
                                albumArtist = matchedTrack.albumArtist ?: entry.prefillAlbumArtist,
                                durationMs = matchedTrack.durationMs ?: entry.prefillDurationMs,
                                lrcUri = matchedTrack.lrcUri ?: lrcMapping[audioUrl],
                            )
                        }
                        updates[matchedTrack.url] = enriched
                        existingByUrl[audioUrl] = enriched
                    } else {
                        unchanged++
                    }
                } else {
                    val track = checkNotNull(freshTrack)
                    val withLrc = if (track.lrcUri == null && lrcMapping[audioUrl] != null) {
                        track.copy(lrcUri = lrcMapping[audioUrl])
                    } else track
                    additions += withLrc
                    existingByUrl[audioUrl] = withLrc
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Couldn't import ${entry.displayName}", e)
                failed++
            }
        }

        // Accessible files outside the selected scope (or rejected by the filter) must
        // leave the index too. A failed source preserves its previous entries for retry.
        // Keep legacy index rows until their original document is found or the user removes them.
        // The old path is needed for migration even when its file is missing.
        val removals = existingTracks.filterNot { it.url in legacyTrackUrls }.filter { track ->
            if (track.url in managedMediaTracks) {
                val media = File(LocalOfflineRepository.normalizeUrl(track.url))
                !media.isFile || media.length() == 0L
            } else {
                track.isLocalFile() && (track.url in rejectedUrls ||
                    (track.url !in processedUrls && mediaStoreComplete &&
                        unreachable.none { tree -> trackBelongsToTree(track.url, tree) }))
            }
        }.mapTo(LinkedHashSet()) { it.url }

        currentCoroutineContext().ensureActive()
        val indexedTracks = withContext(NonCancellable) {
            val tracks = if (updates.isNotEmpty() || additions.isNotEmpty() || removals.isNotEmpty()) {
                val replacements = updates.mapValues { it.value.url }.filter { (old, current) -> old != current }.toMutableMap()
                if (removals.isNotEmpty()) {
                    val availableUrls = existingTracks.filterNot { it.url in removals }
                        .map { updates[it.url]?.url ?: it.url } + additions.map(GeneratedTrack::url)
                    val urlsByCategoryKey = availableUrls.associateBy(::localCategoryTrackKey)
                    for (removed in removals) {
                        urlsByCategoryKey[localCategoryTrackKey(removed)]?.let { replacements[removed] = it }
                    }
                }
                // A missing grant is indistinguishable from a missing document. Retain user data until a known replacement is available.
                val remainingKeys = (existingTracks.filterNot { it.url in removals }.map { updates[it.url] ?: it } + additions)
                    .mapTo(HashSet()) { localCategoryTrackKey(it.url) }
                val removed = existingTracks.filter { it.url in removals && localCategoryTrackKey(it.url) !in remainingKeys }
                offlineRepository.relinkTracks(replacements, removed)
                playlistRepository.mergeLocalSongs(updates, additions, removals)?.tracks.orEmpty()
            } else {
                existingTracks
            }
            saveStringMap(KEY_TRACK_FOLDERS, folderMapping - removals) { _trackFolders.value = it }
            saveStringMap(KEY_TRACK_LRC_URIS, lrcMapping - removals) { _trackLrcUris.value = it }
            tracks
        }
        _state.value = ImportState.Copying(entries.size, entries.size, "")
        offlineRepository.resolveRestoredTracks(indexedTracks, sizes)

        val legacyCopies = legacyCopiedAudioFiles()
        if (legacyCopies.isNotEmpty()) {
            try {
                playlistRepository.withTrackUrls { playlistUrls ->
                    offlineRepository.withTrackUrls { offlineUrls ->
                        deleteUnreferencedManagedMedia(legacyCopies, playlistUrls + offlineUrls)
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Log.w(TAG, "Could not check references for legacy audio copies", error)
            }
        }

        return ImportReport(
            added = additions.size,
            updated = updates.size,
            unchanged = unchanged,
            removed = removals.size,
            unsupported = unsupported,
            failed = failed,
            bytesCopied = 0L,
            unreachableFolders = unreachable.size,
        )
    }

    /** Depth-first walk of a SAF tree. Returns false when the folder can't be listed. */
    private suspend fun walkSaf(
        tree: Uri,
        parentDocId: String,
        depth: Int,
        out: MutableList<DiscoveredEntry>,
        unsupported: MutableMap<String, Int>,
        relativePath: String = parentDocId.substringAfter(':', parentDocId),
    ): Boolean {
        currentCoroutineContext().ensureActive()
        if (depth > MAX_DEPTH) return false
        data class Child(val id: String, val name: String, val mime: String?, val size: Long?)
        val children = mutableListOf<Child>()
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentDocId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
        )
        val ok = runCatching {
            context.contentResolver.query(childrenUri, projection, null, null, null)?.use { c ->
                val idxSize = c.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
                while (c.moveToNext()) {
                    val id = c.getString(0)
                    if (id != null) {
                        children += Child(
                            id = id,
                            name = c.getString(1).orEmpty(),
                            mime = c.getString(2),
                            size = c.knownSize(idxSize),
                        )
                    }
                }
                true
            } ?: false
        }.getOrDefault(false)
        if (!ok) return false

        val files = children.filter { it.mime != DocumentsContract.Document.MIME_TYPE_DIR }
        val lrcByBase = files.filter { LocalAudioFormats.extensionOf(it.name) == "lrc" }
            .associateBy { it.name.substringBeforeLast('.').lowercase() }
        val folderCover = files.firstOrNull { file ->
            val base = file.name.substringBeforeLast('.').lowercase()
            val ext = LocalAudioFormats.extensionOf(file.name)
            base in COVER_NAMES && ext in IMAGE_EXTENSIONS
        }
        files.sortedBy { it.name.lowercase() }.forEach { file ->
            if (_filterNonMusicAudio.value && LocalMusicFilters.isNonMusicAudio("$relativePath/${file.name}", null)) {
                return@forEach
            }
            val ext = LocalAudioFormats.extensionOf(file.name)
            when {
                LocalAudioFormats.isSupported(file.name) -> {
                    val docUri = DocumentsContract.buildDocumentUriUsingTree(tree, file.id)
                    val directFile = resolveAudioFile(file.id)
                    val lrcId = lrcByBase[file.name.substringBeforeLast('.').lowercase()]?.id
                    val lrcUri = lrcId?.let { DocumentsContract.buildDocumentUriUsingTree(tree, it).toString() }
                    out += DiscoveredEntry(
                        audioUrl = directFile?.absolutePath ?: docUri.toString(),
                        displayName = file.name,
                        filterPath = "$relativePath/${file.name}",
                        docUri = docUri,
                        treeUri = tree,
                        documentId = file.id,
                        coverTreeUri = tree,
                        coverDocumentId = folderCover?.id,
                        lrcUri = lrcUri,
                        sizeBytes = directFile?.length() ?: file.size,
                    )
                }
                ext in LocalAudioFormats.UNSUPPORTED_AUDIO -> unsupported[ext] = (unsupported[ext] ?: 0) + 1
            }
        }
        _state.value = ImportState.Scanning(out.size)
        var complete = true
        children.filter { it.mime == DocumentsContract.Document.MIME_TYPE_DIR }
            .sortedBy { it.name.lowercase() }
            .forEach { dir ->
                if (!walkSaf(tree, dir.id, depth + 1, out, unsupported, "$relativePath/${dir.name}")) complete = false
            }
        return complete
    }

    private suspend fun scanMediaStoreEntries(
        out: MutableList<DiscoveredEntry>,
        unsupported: MutableMap<String, Int>,
    ): Boolean {
        currentCoroutineContext().ensureActive()
        val seenUrls = out.mapTo(HashSet()) { it.audioUrl }
        val filterNonMusic = _filterNonMusicAudio.value

        val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        } else {
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        }

        val cols = mutableListOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.DISPLAY_NAME,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.SIZE,
            MediaStore.Audio.Media.TRACK,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.ALBUM_ID,
            MediaStore.Audio.Media.IS_MUSIC,
            MediaStore.Audio.Media.IS_ALARM,
            MediaStore.Audio.Media.IS_NOTIFICATION,
            MediaStore.Audio.Media.IS_RINGTONE,
            MediaStore.Audio.Media.IS_PODCAST,
            @Suppress("DEPRECATION") MediaStore.Audio.Media.DATA,
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            cols += MediaStore.Audio.Media.RELATIVE_PATH
            cols += MediaStore.Audio.Media.IS_AUDIOBOOK
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            cols += MediaStore.Audio.Media.IS_RECORDING
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            cols += MediaStore.Audio.Media.ALBUM_ARTIST
            cols += MediaStore.Audio.Media.DISC_NUMBER
            cols += MediaStore.Audio.Media.CD_TRACK_NUMBER
        }

        return try {
            context.contentResolver.query(
                collection,
                cols.toTypedArray(),
                null,
                null,
                "${MediaStore.Audio.Media.TITLE} COLLATE NOCASE ASC",
            )?.use { c ->
                val idxId = c.getColumnIndex(MediaStore.Audio.Media._ID)
                val idxName = c.getColumnIndex(MediaStore.Audio.Media.DISPLAY_NAME)
                val idxTitle = c.getColumnIndex(MediaStore.Audio.Media.TITLE)
                val idxArtist = c.getColumnIndex(MediaStore.Audio.Media.ARTIST)
                val idxAlbum = c.getColumnIndex(MediaStore.Audio.Media.ALBUM)
                val idxSize = c.getColumnIndex(MediaStore.Audio.Media.SIZE)
                val idxTrack = c.getColumnIndex(MediaStore.Audio.Media.TRACK)
                val idxDuration = c.getColumnIndex(MediaStore.Audio.Media.DURATION)
                val idxAlbumId = c.getColumnIndex(MediaStore.Audio.Media.ALBUM_ID)
                val idxIsMusic = c.getColumnIndex(MediaStore.Audio.Media.IS_MUSIC)
                val idxIsRecording = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    c.getColumnIndex(MediaStore.Audio.Media.IS_RECORDING)
                } else -1
                val idxIsAudiobook = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    c.getColumnIndex(MediaStore.Audio.Media.IS_AUDIOBOOK)
                } else -1
                val idxIsAlarm = c.getColumnIndex(MediaStore.Audio.Media.IS_ALARM)
                val idxIsNotif = c.getColumnIndex(MediaStore.Audio.Media.IS_NOTIFICATION)
                val idxIsRing = c.getColumnIndex(MediaStore.Audio.Media.IS_RINGTONE)
                val idxIsPodcast = c.getColumnIndex(MediaStore.Audio.Media.IS_PODCAST)
                @Suppress("DEPRECATION")
                val idxData = c.getColumnIndex(MediaStore.Audio.Media.DATA)
                val idxRelPath = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    c.getColumnIndex(MediaStore.Audio.Media.RELATIVE_PATH)
                } else -1
                val idxAlbumArtist = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    c.getColumnIndex(MediaStore.Audio.Media.ALBUM_ARTIST)
                } else -1
                val idxDisc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    c.getColumnIndex(MediaStore.Audio.Media.DISC_NUMBER)
                } else -1
                val idxCdTrack = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    c.getColumnIndex(MediaStore.Audio.Media.CD_TRACK_NUMBER)
                } else -1

                while (c.moveToNext()) {
                    currentCoroutineContext().ensureActive()
                    val id = if (idxId >= 0) c.getLong(idxId) else continue
                    val dataPath = if (idxData >= 0) c.getString(idxData)?.takeIf { it.isNotBlank() } else null
                    val displayName = (if (idxName >= 0) c.getString(idxName) else null)
                        ?: dataPath?.substringAfterLast('/')
                        ?: continue
                    val relPath = if (idxRelPath >= 0) c.getString(idxRelPath) else null
                    val durationMs = if (idxDuration >= 0 && !c.isNull(idxDuration)) c.getLong(idxDuration) else null

                    val isAlarm = idxIsAlarm >= 0 && c.getInt(idxIsAlarm) != 0
                    val isNotif = idxIsNotif >= 0 && c.getInt(idxIsNotif) != 0
                    val isRingtone = idxIsRing >= 0 && c.getInt(idxIsRing) != 0
                    val isPodcast = idxIsPodcast >= 0 && c.getInt(idxIsPodcast) != 0

                    if (filterNonMusic && LocalMusicFilters.isNonMusicAudio(
                            filePathOrRelative = dataPath ?: "${relPath.orEmpty()}/$displayName",
                            durationMs = durationMs,
                            isMusic = if (idxIsMusic >= 0 && !c.isNull(idxIsMusic)) c.getInt(idxIsMusic) != 0 else null,
                            isRecording = idxIsRecording >= 0 && c.getInt(idxIsRecording) != 0,
                            isAudiobook = idxIsAudiobook >= 0 && c.getInt(idxIsAudiobook) != 0,
                            isAlarm = isAlarm,
                            isNotification = isNotif,
                            isRingtone = isRingtone,
                            isPodcast = isPodcast,
                        )
                    ) {
                        continue
                    }

                    val ext = LocalAudioFormats.extensionOf(displayName)
                    if (!LocalAudioFormats.isSupported(displayName)) {
                        if (ext in LocalAudioFormats.UNSUPPORTED_AUDIO) {
                            unsupported[ext] = (unsupported[ext] ?: 0) + 1
                        }
                        continue
                    }

                    val directFile = dataPath?.let(::File)?.takeIf { it.isFile && it.canRead() }
                    val contentUri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id)
                    val audioUrl = directFile?.absolutePath ?: contentUri.toString()
                    if (!seenUrls.add(audioUrl)) continue

                    val rawTrack = if (idxCdTrack >= 0) {
                        LocalMusicFilters.parseNumberPart(c.getString(idxCdTrack))
                    } else null
                    val fallbackTrackInt = if (idxTrack >= 0 && !c.isNull(idxTrack)) c.getInt(idxTrack) else 0
                    val (parsedDisc, parsedTrack) = LocalMusicFilters.splitPackedTrackDisc(
                        rawTrack = rawTrack ?: fallbackTrackInt.takeIf { it > 0 },
                        explicitDisc = if (idxDisc >= 0) LocalMusicFilters.parseNumberPart(c.getString(idxDisc)) else null,
                    )

                    val rawArtist = if (idxArtist >= 0) c.getString(idxArtist)?.takeIf { it.isNotBlank() && it != "<unknown>" } else null
                    val rawAlbum = if (idxAlbum >= 0) c.getString(idxAlbum)?.takeIf { it.isNotBlank() && it != "<unknown>" } else null
                    val rawAlbumArtist = if (idxAlbumArtist >= 0) c.getString(idxAlbumArtist)?.takeIf { it.isNotBlank() && it != "<unknown>" } else null
                    val rawTitle = if (idxTitle >= 0) c.getString(idxTitle)?.takeIf { it.isNotBlank() } else null
                    val albumId = if (idxAlbumId >= 0 && !c.isNull(idxAlbumId)) c.getLong(idxAlbumId) else null
                    val fsLrc = directFile?.absolutePath?.let(LocalAudioFormats::lrcPathFor)
                        ?.takeIf { File(it).isFile }

                    out += DiscoveredEntry(
                        audioUrl = audioUrl,
                        displayName = displayName,
                        filterPath = dataPath ?: "${relPath.orEmpty()}/$displayName",
                        docUri = contentUri,
                        lrcUri = fsLrc,
                        sizeBytes = directFile?.length() ?: c.knownSize(idxSize),
                        mediaStoreAlbumId = albumId,
                        prefillTitle = rawTitle,
                        prefillArtist = rawArtist,
                        prefillAlbum = rawAlbum,
                        prefillAlbumArtist = rawAlbumArtist,
                        prefillTrackNumber = parsedTrack,
                        prefillDiscNumber = parsedDisc,
                        prefillDurationMs = durationMs?.takeIf { it > 0L },
                    )
                    if (out.size % 25 == 0) _state.value = ImportState.Scanning(out.size)
                }
                true
            } ?: false
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "MediaStore audio query failed", e)
            false
        }
    }

    private fun trackBelongsToTree(trackUrl: String, tree: Uri): Boolean {
        if (_trackFolders.value[trackUrl] == tree.toString()) return true
        return runCatching {
            val rootId = DocumentsContract.getTreeDocumentId(tree)
            val trackUri = Uri.parse(trackUrl)
            if (trackUri.scheme == "content" && trackUri.authority == tree.authority) {
                LocalMusicFilters.isWithinFolder(DocumentsContract.getDocumentId(trackUri), rootId)
            } else if (tree.authority == "com.android.externalstorage.documents") {
                val folderPath = when {
                    rootId.startsWith("primary:") -> "/storage/emulated/0/${rootId.substringAfter(':')}"
                    rootId.startsWith("raw:") -> rootId.substringAfter(':')
                    else -> "/storage/${rootId.substringBefore(':')}/${rootId.substringAfter(':')}"
                }
                LocalMusicFilters.isWithinFolder(trackUrl.removePrefix("file://"), folderPath)
            } else false
        }.getOrDefault(false)
    }

    private fun resolveAudioFile(docId: String): File? {
        val decodedDocId = runCatching { Uri.decode(docId) }.getOrNull() ?: docId
        val candidateFile = when {
            docId.startsWith("primary:") || decodedDocId.startsWith("primary:") -> {
                val rel = if (docId.startsWith("primary:")) docId.removePrefix("primary:") else decodedDocId.removePrefix("primary:")
                File("/storage/emulated/0", rel)
            }
            docId.startsWith("raw:") || decodedDocId.startsWith("raw:") -> {
                val raw = if (docId.startsWith("raw:")) docId.removePrefix("raw:") else decodedDocId.removePrefix("raw:")
                File(raw)
            }
            docId.contains(':') -> {
                val volume = docId.substringBefore(':')
                val rel = docId.substringAfter(':')
                File("/storage/$volume", rel)
            }
            decodedDocId.contains(':') -> {
                val volume = decodedDocId.substringBefore(':')
                val rel = decodedDocId.substringAfter(':')
                File("/storage/$volume", rel)
            }
            else -> null
        }
        return candidateFile?.takeIf { it.isFile && it.canRead() }
    }

    private fun resolveSingleAudioUrl(uri: Uri): String {
        if (uri.scheme == "file") {
            return uri.path?.takeIf { File(it).isFile && File(it).canRead() } ?: uri.toString()
        }
        runCatching {
            val docId = if (DocumentsContract.isDocumentUri(context, uri)) DocumentsContract.getDocumentId(uri) else null
            if (docId != null) {
                return resolveAudioFile(docId)?.absolutePath ?: uri.toString()
            }
        }
        return uri.toString()
    }

    private fun resolveDisplayName(uri: Uri): String {
        if (uri.scheme == "content") {
            runCatching {
                context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) {
                        c.getString(0)?.takeIf { it.isNotBlank() }?.let { return it }
                    }
                }
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() } ?: "Audio Track"
    }

    private fun copyDocument(tree: Uri, documentId: String, dest: File) {
        val uri = DocumentsContract.buildDocumentUriUsingTree(tree, documentId)
        val tmp = File(dest.parentFile, dest.name + ".part")
        context.contentResolver.openInputStream(uri).use { input ->
            checkNotNull(input) { "Can't open $documentId" }
            tmp.outputStream().use { output -> input.copyTo(output, COPY_BUFFER) }
        }
        if (dest.exists()) dest.delete()
        check(tmp.renameTo(dest)) { "Can't finalize ${dest.name}" }
    }

    private fun sourceSize(entry: DiscoveredEntry): Long? = entry.sizeBytes ?: entry.docUri?.let { uri ->
        try {
            context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { descriptor ->
                descriptor.length.takeIf { it >= 0L }
            }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            null
        }
    }

    private fun Cursor.knownSize(index: Int): Long? =
        if (index >= 0 && !isNull(index)) getLong(index).takeIf { it >= 0L } else null

    private fun hasVideoTrack(entry: DiscoveredEntry): Boolean {
        val retriever = MediaMetadataRetriever()
        return try {
            if (entry.audioUrl.startsWith("/")) retriever.setDataSource(entry.audioUrl)
            else retriever.setDataSource(context, entry.docUri ?: Uri.parse(entry.audioUrl))
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) == "yes"
        } catch (_: RuntimeException) {
            false
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun readTrack(entry: DiscoveredEntry): GeneratedTrack {
        var title: String? = entry.prefillTitle
        var artist: String? = entry.prefillArtist
        var album: String? = entry.prefillAlbum
        var albumArtist: String? = entry.prefillAlbumArtist
        var trackNumber: Int? = entry.prefillTrackNumber
        var discNumber: Int? = entry.prefillDiscNumber
        var durationMs: Long? = entry.prefillDurationMs
        var artwork: String? = null

        val retriever = MediaMetadataRetriever()
        try {
            if (entry.audioUrl.startsWith("/")) {
                retriever.setDataSource(entry.audioUrl)
            } else {
                val docUri = entry.docUri ?: Uri.parse(entry.audioUrl)
                retriever.setDataSource(context, docUri)
            }
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)?.trim()?.takeIf { it.isNotEmpty() }
                ?.let { title = it }
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)?.trim()?.takeIf { it.isNotEmpty() }
                ?.let { artist = it }
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST)?.trim()?.takeIf { it.isNotEmpty() }
                ?.let {
                    albumArtist = it
                    if (artist.isNullOrBlank()) artist = it
                }
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM)?.trim()?.takeIf { it.isNotEmpty() }
                ?.let { album = it }
            val metaTrack = LocalMusicFilters.parseNumberPart(
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER)
            )
            val metaDisc = LocalMusicFilters.parseNumberPart(
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DISC_NUMBER)
            )
            val (sDisc, sTrack) = LocalMusicFilters.splitPackedTrackDisc(metaTrack, metaDisc)
            if (sTrack != null) trackNumber = sTrack
            if (sDisc != null) discNumber = sDisc
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
                ?.takeIf { it > 0L }?.let { durationMs = it }

            retriever.embeddedPicture?.takeIf { it.isNotEmpty() }?.let { bytes ->
                val art = File(artDir, LocalMusicNaming.stableId(bytes) + ".img")
                if (!art.exists()) art.writeBytes(bytes)
                artwork = Uri.fromFile(art).toString()
            }
        } catch (e: Exception) {
            Log.w(TAG, "No readable retriever tags in ${entry.displayName}", e)
        } finally {
            runCatching { retriever.release() }
        }

        if (durationMs == null) {
            durationMs = AudioHeaderInspector.inspect(context, entry.audioUrl)?.durationMs
        }

        // Folder artwork fallback: SAF cover document or filesystem sibling cover image
        if (artwork == null && entry.coverTreeUri != null && entry.coverDocumentId != null) {
            val art = File(artDir, LocalMusicNaming.stableId("${entry.coverTreeUri}|${entry.coverDocumentId}") + ".img")
            if (art.exists() || runCatching { copyDocument(entry.coverTreeUri, entry.coverDocumentId, art) }.isSuccess) {
                artwork = Uri.fromFile(art).toString()
            }
        }
        if (artwork == null && entry.audioUrl.startsWith("/")) {
            val parent = File(entry.audioUrl).parentFile
            val coverFile = parent?.listFiles()?.firstOrNull { f ->
                f.isFile && f.nameWithoutExtension.lowercase() in COVER_NAMES &&
                    LocalAudioFormats.extensionOf(f.name) in IMAGE_EXTENSIONS
            }
            if (coverFile != null && coverFile.canRead()) {
                val art = File(artDir, LocalMusicNaming.stableId(coverFile.absolutePath) + ".img")
                if (!art.exists()) runCatching { coverFile.copyTo(art, overwrite = false) }
                if (art.exists()) artwork = Uri.fromFile(art).toString()
            }
        }
        if (artwork == null && entry.mediaStoreAlbumId != null) {
            val msArtUri = ContentUris.withAppendedId(
                Uri.parse("content://media/external/audio/albumart"),
                entry.mediaStoreAlbumId,
            )
            runCatching {
                context.contentResolver.openInputStream(msArtUri)?.use { input ->
                    val art = File(artDir, LocalMusicNaming.stableId("album:${entry.mediaStoreAlbumId}") + ".img")
                    if (!art.exists()) art.outputStream().use { out -> input.copyTo(out) }
                    if (art.exists() && art.length() > 0L) artwork = Uri.fromFile(art).toString()
                }
            }
        }
        if (artwork == null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val uri = entry.docUri ?: entry.mediaStoreAlbumId?.let {
                ContentUris.withAppendedId(MediaStore.Audio.Albums.EXTERNAL_CONTENT_URI, it)
            }
            if (uri != null) {
                runCatching {
                    val bitmap = context.contentResolver.loadThumbnail(uri, android.util.Size(512, 512), null)
                    val art = File(artDir, LocalMusicNaming.stableId(uri.toString()) + ".img")
                    art.outputStream().use { out ->
                        bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, out)
                    }
                    if (art.exists() && art.length() > 0L) artwork = Uri.fromFile(art).toString()
                }
            }
        }

        val fallback = LocalMusicNaming.fromFileName(entry.displayName)
        return GeneratedTrack(
            name = title ?: fallback.title,
            artist = artist ?: fallback.artist ?: UNKNOWN_ARTIST,
            album = album,
            artworkUrl = artwork,
            url = entry.audioUrl,
            trackNumber = trackNumber,
            discNumber = discNumber,
            albumArtist = albumArtist,
            durationMs = durationMs,
            lrcUri = entry.lrcUri,
        )
    }

    private fun legacyCopiedAudioFiles(): List<File> = root.listFiles { file ->
        val extension = LocalAudioFormats.extensionOf(file.name)
        LocalAudioFormats.isSupported(file.name) || extension in LocalAudioFormats.UNSUPPORTED_AUDIO ||
            file.name.endsWith(".part")
    }.orEmpty().asList()

    fun cleanupOrphansAsync() {
        scope.launch {
            mutex.withLock {
                runCatching { cleanupOrphans() }.onFailure { Log.w(TAG, "Orphan cleanup failed", it) }
            }
        }
    }

    private suspend fun cleanupOrphans() = playlistRepository.withTrackReferenceLease {
        val playlists = playlistRepository.playlistTrackListsWhileTrackReferenceLeaseHeld()
        val tracks = playlists.flatten()
        val playlistUrls = tracks.map(GeneratedTrack::url)
        offlineRepository.withTrackUrls { offlineUrls ->
            deleteUnreferencedManagedMedia(
                managedMediaDirs.flatMap { it.listFiles().orEmpty().asList() } + legacyCopiedAudioFiles(),
                playlistUrls + offlineUrls,
            )
        }
        if (playlists.isEmpty()) return@withTrackReferenceLease
        val audioUrls = tracks.filter { it.isLocalFile() }.mapTo(mutableSetOf(), GeneratedTrack::url)
        val art = tracks.mapNotNull { it.artworkUrl }
            .filter { it.startsWith("file://") }
            .mapTo(mutableSetOf()) { Uri.parse(it).lastPathSegment.orEmpty() }

        for (directory in artworkDirs) {
            directory.listFiles()?.forEach { file -> if (file.name !in art) file.delete() }
        }
        saveStringMap(KEY_TRACK_FOLDERS, _trackFolders.value.filterKeys { it in audioUrls }) {
            _trackFolders.value = it
        }
        saveStringMap(KEY_TRACK_LRC_URIS, _trackLrcUris.value.filterKeys { it in audioUrls }) {
            _trackLrcUris.value = it
        }
    }

    private fun deleteUnreferencedManagedMedia(files: List<File>, playlistUrls: Collection<String>) {
        if (files.isEmpty()) return
        val retained = playlistUrls.mapTo(HashSet()) { File(LocalOfflineRepository.normalizeUrl(it)) }
        files.forEach { file ->
            val ownedMedia = file.parentFile != videoAudioDir || file.extension == "mp3"
            if (ownedMedia && file !in retained && file.isFile && !file.delete()) {
                Log.w(TAG, "Could not delete an unused saved local media file")
            }
        }
    }

    /** Bytes used by local artwork and app-owned media. */
    fun storageBytes(): Long = root.walkTopDown().filter { it.isFile }.sumOf { it.length() }

    fun getFolderForTrack(trackUrl: String): Uri? =
        _trackFolders.value[trackUrl]?.let(Uri::parse)

    private fun loadFolders(): List<Uri> =
        prefs.getString(KEY_FOLDERS, null)
            ?.split('\n')
            ?.filter { it.isNotBlank() }
            ?.map(Uri::parse)
            .orEmpty()

    private fun saveFolders(folders: List<Uri>) {
        prefs.edit().putString(KEY_FOLDERS, folders.joinToString("\n")).apply()
        _folders.value = folders
    }

    private fun loadStringMap(key: String): Map<String, String> =
        prefs.getString(key, null)
            ?.lineSequence()
            ?.mapNotNull { line ->
                val idx = line.indexOf('\t')
                if (idx > 0) line.substring(0, idx) to line.substring(idx + 1) else null
            }
            ?.toMap()
            .orEmpty()

    private inline fun saveStringMap(
        key: String,
        map: Map<String, String>,
        publish: (Map<String, String>) -> Unit,
    ) {
        val serialized = map.entries.joinToString("\n") { "${it.key}\t${it.value}" }
        prefs.edit().putString(key, serialized).apply()
        publish(map)
    }

    companion object {
        private const val TAG = "LocalMusicLibrary"
        const val DIR = LocalAudioFormats.IMPORT_DIR
        private const val ART_DIR = "art"
        private const val VIDEO_ART_DIR = "video-art"
        private const val PREFS = "local_music"
        private const val KEY_FOLDERS = "folders"
        private const val KEY_TRACK_FOLDERS = "track_folders"
        private const val KEY_TRACK_LRC_URIS = "track_lrc_uris"
        private const val KEY_AUTO_SCAN = "auto_scan_enabled"
        private const val KEY_FILTER_NON_MUSIC = "filter_non_music_audio"
        private const val MAX_DEPTH = 24
        private const val COPY_BUFFER = 256 * 1024
        const val UNKNOWN_ARTIST = "Unknown artist"
        private val COVER_NAMES = setOf("cover", "folder", "front", "album", "albumart")
        private val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp")
    }
}

internal fun videoAudioDirectory(filesDir: File): File = File(filesDir, "${LocalMusicLibrary.DIR}/video-audio")

internal fun importedVideoDirectory(filesDir: File): File = File(filesDir, "${LocalMusicLibrary.DIR}/video")

internal fun requireExistingVideoAudio(filesDir: File, url: String) {
    val file = File(LocalOfflineRepository.normalizeUrl(url))
    if (file.parentFile == importedVideoDirectory(filesDir) && (!file.isFile || file.length() == 0L)) {
        throw FileNotFoundException("Saved video is unavailable")
    }
    if (file.extension == "mp3" && file.parentFile == videoAudioDirectory(filesDir) && !file.isFile) {
        throw FileNotFoundException("Converted audio is unavailable")
    }
}

/** Pure filtering and metadata parsing helpers (unit-tested). */
object LocalMusicFilters {
    private const val MIN_MUSIC_DURATION_MS = 30_000L
    private val NON_MUSIC_PATH_TOKENS = listOf(
        "/alarms/",
        "/notifications/",
        "/ringtones/",
        "/podcasts/",
        "/audiobooks/",
        "/voice recorder/",
        "/voicerecorder/",
        "/call recordings/",
        "/callrecordings/",
        "/soundrecorder/",
        "/recordings/",
        "whatsapp voice notes",
        "whatsapp audio",
        "/telegram audio/",
    )

    fun isNonMusicAudio(
        filePathOrRelative: String,
        durationMs: Long?,
        isAlarm: Boolean = false,
        isNotification: Boolean = false,
        isRingtone: Boolean = false,
        isPodcast: Boolean = false,
        isMusic: Boolean? = null,
        isRecording: Boolean = false,
        isAudiobook: Boolean = false,
    ): Boolean {
        if (isMusic == false || isAlarm || isNotification || isRingtone || isPodcast || isRecording || isAudiobook) return true
        val norm = "/" + filePathOrRelative.replace('\\', '/').lowercase().trimStart('/')
        if (NON_MUSIC_PATH_TOKENS.any { token -> norm.contains(token) }) return true
        val directories = norm.substringBeforeLast('/').split('/')
            .map { it.replace(PATH_SEPARATORS, "") }
        if (directories.any { it in RECORDING_FOLDERS }) return true
        if (RECORDING_FILE_NAME.containsMatchIn(norm.substringAfterLast('/'))) return true
        // Skip <30s SFX/voice clips only when duration was actually probed (>0);
        // keep duration == 0/null so DSD/ALAC containers aren't falsely rejected.
        if (durationMs != null && durationMs > 0L && durationMs < MIN_MUSIC_DURATION_MS) return true
        return false
    }

    private val PATH_SEPARATORS = Regex("[ _-]")
    private val RECORDING_FOLDERS = setOf(
        "recording", "recordings", "recorder", "soundrecorder", "voicerecorder",
        "callrecording", "callrecordings", "callrecorder", "voicenotes", "voicememos",
    )
    private val RECORDING_FILE_NAME = Regex("^(?:ptt[-_]\\d|(?:call|voice)[-_ ](?:record(?:ing)?[-_ ])?\\d|rec(?:ording)?[-_ ]\\d)")

    fun shouldScanDevice(selectedFolderCount: Int, autoScanEnabled: Boolean): Boolean =
        selectedFolderCount == 0 && autoScanEnabled

    fun isWithinFolder(path: String, folder: String): Boolean {
        val normalizedPath = path.replace('\\', '/').trimEnd('/')
        val normalizedFolder = folder.replace('\\', '/').trimEnd('/')
        return normalizedFolder.isNotBlank() &&
            (normalizedPath == normalizedFolder || normalizedPath.startsWith(
                if (normalizedFolder.endsWith(':')) normalizedFolder else "$normalizedFolder/",
            ))
    }

    fun parseNumberPart(raw: String?): Int? {
        if (raw.isNullOrBlank()) return null
        val lead = raw.trim().substringBefore('/').substringBefore(' ').trim()
        return lead.toIntOrNull()?.takeIf { it > 0 }
    }

    /**
     * Unpacks MediaStore's `disc * 1000 + track` encoding when [explicitDisc] is missing.
     * Returns `(discNumber, trackNumber)`.
     */
    fun splitPackedTrackDisc(rawTrack: Int?, explicitDisc: Int?): Pair<Int?, Int?> {
        if (rawTrack == null || rawTrack <= 0) return explicitDisc to null
        if (explicitDisc == null && rawTrack >= 1000) {
            val disc = rawTrack / 1000
            val track = rawTrack % 1000
            return disc.takeIf { it > 0 } to track.takeIf { it > 0 }
        }
        return explicitDisc to rawTrack
    }
}

/** Pure helpers (unit-tested). */
object LocalMusicNaming {
    data class Names(val title: String, val artist: String?)

    /**
     * Fallback when a file has no tags: "01 - Artist - Title.flac" ->
     * (Title, Artist); "Artist - Title.mp3" -> (Title, Artist); else the
     * bare file name as title. A leading track number is dropped.
     */
    fun fromFileName(fileName: String): Names {
        val base = fileName.substringAfterLast('/').substringBeforeLast('.').trim()
        val withoutNumber = base.replace(LEADING_TRACK_NUMBER, "").trim().ifEmpty { base }
        val parts = withoutNumber.split(" - ").map { it.trim() }.filter { it.isNotEmpty() }
        return if (parts.size >= 2) {
            Names(title = parts.drop(1).joinToString(" - "), artist = parts.first())
        } else {
            Names(title = withoutNumber, artist = null)
        }
    }

    fun stableId(key: String): String = stableId(key.toByteArray(Charsets.UTF_8))

    fun stableId(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-1").digest(bytes)
            .joinToString("") { "%02x".format(it) }
            .take(24)

    private val LEADING_TRACK_NUMBER = Regex("^\\d{1,3}\\s*[-._)]?\\s+")
}
