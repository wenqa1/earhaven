package com.pcxx.earhaven.nativeapp

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Process
import android.provider.OpenableColumns
import android.util.AtomicFile
import androidx.media3.common.util.UnstableApi
import androidx.media3.inspector.MediaExtractorCompat
import com.pcxx.earhaven.nativeapp.data.toAudioItem
import com.pcxx.earhaven.nativeapp.data.db.AudioEntity
import com.pcxx.earhaven.nativeapp.data.db.AudioLocationEntity
import com.pcxx.earhaven.nativeapp.data.db.CoverEntity
import com.pcxx.earhaven.nativeapp.data.db.LibraryDatabase
import com.pcxx.earhaven.nativeapp.data.db.PlaybackProgressEntity
import com.pcxx.earhaven.nativeapp.data.db.PlayerStateEntity
import com.pcxx.earhaven.nativeapp.domain.AudioItem
import com.pcxx.earhaven.nativeapp.domain.ImportOutcome
import com.pcxx.earhaven.nativeapp.domain.ImportStage
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.io.OutputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.Callable

internal data class LibrarySnapshot(val items: List<AudioItem>, val playback: SavedPlayback)

internal data class SavedPlayback(
    val currentId: String?,
    val positionMs: Long,
    val queueIds: List<String>,
    val locationId: String?,
)

internal data class PlaybackSource(val locationId: String, val uri: Uri)

internal data class PlaybackCheckpoint(
    val audioId: String,
    val positionMs: Long,
    val durationMs: Long,
    val queueIds: List<String>? = null,
    val locationId: String? = null,
)

/** Callers perform database and file work on their storage executors. */
internal class LibraryStore(context: Context, private val database: LibraryDatabase) {
    private val app = context.applicationContext
    private val dao = database.libraryDao()
    private val audioDirectory = File(app.filesDir, "imported_audio")
    private val artworkDirectory = File(app.filesDir, "audio_artwork")
    private val videoDirectory = File(app.filesDir, "video_imports")

    private companion object {
        /** Serializes imports and recovery across every store in this app process. */
        val importRecoveryLock = Any()
    }

    fun load(): LibrarySnapshot {
        cleanupOrphans()
        return database.runInTransaction(Callable {
            val covers = dao.selectedCovers().associateBy(CoverEntity::audioId)
            val items = dao.listAudio().map { audio ->
                val artwork = covers[audio.id]?.path?.let { childFile(artworkDirectory, it) }
                audio.toAudioItem(artwork?.takeIf(File::isFile)?.absolutePath)
            }
            LibrarySnapshot(items, readSavedPlayback())
        })
    }

    fun readPlayback(): SavedPlayback = database.runInTransaction(Callable(::readSavedPlayback))

    private fun readSavedPlayback(): SavedPlayback {
        val active = dao.readPlayerState()
        val audioId = active?.audioId
        val locationId = active?.locationId
        val position = if (audioId != null && locationId != null) savedPosition(audioId, locationId) else 0L
        return SavedPlayback(audioId, position, dao.readQueue(), locationId)
    }

    fun readPosition(audioId: String, locationId: String): Long = database.runInTransaction(Callable {
        savedPosition(audioId, locationId)
    })

    private fun savedPosition(audioId: String, locationId: String): Long {
        if (dao.location(locationId)?.audioId != audioId) return 0L
        val progress = dao.readProgress(locationId) ?: return 0L
        return resumePosition(progress.positionMs, dao.audio(audioId)?.durationMs ?: 0L)
    }

    fun resolveAudio(audioId: String, preferredLocationId: String? = null): PlaybackSource? {
        val locations = dao.listLocations(audioId).filter { it.isAvailable && it.localPath != null }
        return locations.sortedByDescending { it.id == preferredLocationId }.firstNotNullOfOrNull { location ->
            location.localPath?.let(::playableUri)?.let { PlaybackSource(location.id, it) }
        }
    }

    private fun playableUri(path: String): Uri? {
        if (path.startsWith("content://")) {
            val uri = Uri.parse(path)
            val granted = app.contentResolver.persistedUriPermissions.any { it.isReadPermission && it.uri == uri } ||
                app.checkUriPermission(uri, Process.myPid(), Process.myUid(), Intent.FLAG_GRANT_READ_URI_PERMISSION) ==
                PackageManager.PERMISSION_GRANTED
            if (!granted) return null
            val readable = try {
                app.contentResolver.openAssetFileDescriptor(uri, "r")?.use { true } == true
            } catch (_: IOException) {
                false
            } catch (_: SecurityException) {
                false
            }
            return uri.takeIf { readable }
        }
        val file = childFile(audioDirectory, path)?.takeIf(File::isFile) ?: return null
        return Uri.fromFile(file)
    }

    private fun importedFile(dedupeKey: String): File {
        require(dedupeKey.matches(Regex("[a-f0-9]{64}"))) { "Invalid audio content identifier" }
        return File(audioDirectory, dedupeKey)
    }

    private fun childFile(directory: File, name: String): File? = File(directory, name).takeIf {
        name.isNotEmpty() && name != "." && name != ".." && it.name == name
    }

    fun importFile(uri: Uri, name: String, cancelled: () -> Boolean): ImportOutcome = synchronized(importRecoveryLock) {
        cleanupOrphans()
        importFileLocked(uri, name, cancelled)
    }

    private fun importFileLocked(uri: Uri, name: String, cancelled: () -> Boolean): ImportOutcome {
        checkSelectedUri(uri)
        checkImportCancelled(cancelled)
        ensureAudioDirectory()
        val temporary = File.createTempFile("pending-", ".part", audioDirectory)
        try {
            val copied = openSelectedMedia(uri).use { input ->
                FileOutputStream(temporary).use { output ->
                    copyAndDigest(input, output, cancelled).also { output.fd.sync() }
                }
            }
            return registerPreparedAudio(temporary, copied.id, name, cancelled)
        } finally {
            temporary.delete()
        }
    }

    fun videoWorkFiles(jobId: String): VideoImportFiles = VideoImportFiles.inWorkspace(videoDirectory, jobId)

    fun stageVideoInput(uri: Uri?, jobId: String, cancelled: () -> Boolean) {
        checkImportCancelled(cancelled)
        val files = videoWorkFiles(jobId)
        if (files.source.isFile && files.sourceDigest() != null) return
        val original = uri ?: throw VideoImportException(ImportOutcome.PermissionDenied)
        checkSelectedUri(original)
        files.createDirectory()
        files.source.writeImportFile { output ->
            val copied = openSelectedMedia(original).use { input -> copyAndDigest(input, output, cancelled) }
            checkImportCancelled(cancelled)
            // Publish the digest first. The finished source marks both files ready for a restarted worker.
            files.writeSourceDigest(copied.id)
        }
    }

    fun prepareVideo(
        jobId: String,
        cancelled: () -> Boolean,
        onProgress: (ImportStage, Double) -> Unit,
    ): PreparedVideoImport {
        checkImportCancelled(cancelled)
        val files = videoWorkFiles(jobId)
        val id = files.sourceDigest() ?: throw VideoImportException(ImportOutcome.ReadFailed)
        if (!files.source.isFile) throw VideoImportException(ImportOutcome.ReadFailed)
        synchronized(importRecoveryLock) {
            val existing = dao.audioByDedupeKey(id)
            if (existing != null && hasAvailableLocalAudio(existing, id)) {
                throw VideoImportException(ImportOutcome.Duplicate)
            }
        }
        onProgress(ImportStage.PROBING, 0.16)
        val prepared = prepareVideoMedia(files, cancelled, onProgress)
        if (!hasAudioSamples(files.audio)) {
            files.audio.delete()
            throw VideoImportException(ImportOutcome.TranscodeFailed)
        }
        return prepared
    }

    fun stageVideoCover(uri: Uri, jobId: String) {
        checkSelectedUri(uri)
        val files = videoWorkFiles(jobId)
        files.createDirectory()
        stageCustomVideoCover(files.customCover) { openSelectedMedia(uri) }
    }

    fun saveVideo(
        jobId: String,
        name: String,
        selection: VideoCoverSelection,
        candidatePositionsMs: List<Long>,
        cancelled: () -> Boolean,
    ): ImportOutcome = synchronized(importRecoveryLock) {
        checkImportCancelled(cancelled)
        cleanupOrphans()
        val files = videoWorkFiles(jobId)
        val id = files.sourceDigest() ?: throw VideoImportException(ImportOutcome.SaveFailed)
        val existing = dao.audioByDedupeKey(id)
        if (existing != null && hasAvailableLocalAudio(existing, id)) {
            // The original worker may have died just after committing this job's audio and cover.
            return@synchronized if (existing.id == jobId) ImportOutcome.Imported else ImportOutcome.Duplicate
        }
        if (!files.audio.isFile) throw VideoImportException(ImportOutcome.SaveFailed)
        val cover = files.resolveCover(selection, candidatePositionsMs)
        ensureAudioDirectory()
        val temporary = File.createTempFile("pending-", ".part", audioDirectory)
        try {
            files.audio.inputStream().use { input ->
                FileOutputStream(temporary).use { output ->
                    copyAndDigest(input, output, cancelled)
                    output.fd.sync()
                }
            }
            registerPreparedAudio(temporary, id, name, cancelled, jobId, cover)
        } finally {
            temporary.delete()
        }
    }

    private fun ensureAudioDirectory() {
        if (!audioDirectory.isDirectory && !audioDirectory.mkdirs()) throw IOException("Unable to create audio storage")
    }

    private fun checkSelectedUri(uri: Uri) {
        if (uri.scheme != "content" && uri.scheme != "file") throw ImportFileException(ImportOutcome.ReadFailed)
    }

    private fun hasAvailableLocalAudio(audio: AudioEntity, id: String): Boolean =
        dao.localLocationAt(audio.id, id)?.isAvailable == true && importedFile(id).isFile

    private fun registerPreparedAudio(
        temporary: File,
        id: String,
        name: String,
        cancelled: () -> Boolean,
        videoJobId: String? = null,
        videoCover: ResolvedVideoCover? = null,
    ): ImportOutcome {
        checkImportCancelled(cancelled)
        val target = importedFile(id)
        val existing = dao.audioByDedupeKey(id)
        if (existing != null && hasAvailableLocalAudio(existing, id)) return ImportOutcome.Duplicate
        if (target.exists()) {
            val valid = target.isFile && if (videoJobId == null) sha256File(target) == id else hasAudioSamples(target)
            if (!valid) throw ImportFileException(ImportOutcome.SaveFailed)
        }
        if (!hasAudioSamples(temporary)) throw ImportFileException(ImportOutcome.InvalidAudio)
        val fallbackTitle = name.substringBeforeLast('.').trim().ifEmpty { name }
        val metadata = try {
            metadata(temporary, fallbackTitle)
        } catch (_: RuntimeException) {
            Metadata(fallbackTitle, "未知作者", 0L, null)
        }
        val artwork = File(artworkDirectory, "$id.jpg")
        val kind = videoCover?.mode?.name?.lowercase() ?: "auto"
        var targetCreated = false
        var artworkCreated = false
        var marker: File? = null
        try {
            checkImportCancelled(cancelled)
            marker = createPendingImportMarker(id)
            if (!target.exists()) {
                if (!temporary.renameTo(target)) throw IOException("Unable to finish audio copy")
                targetCreated = true
            }
            val hadArtwork = artwork.isFile
            val selectedCover = existing?.let { dao.selectedCover(it.id) }
            val writtenArtworkName = if (videoJobId == null) {
                if (selectedCover == null || selectedCover.path == artwork.name) writeArtwork(id, metadata.artwork) else null
            } else if (videoCover != null && selectedCover == null) {
                if (!artworkDirectory.isDirectory && !artworkDirectory.mkdirs()) {
                    throw IOException("Unable to create artwork storage")
                }
                artwork.writeImportFile { output -> videoCover.file.inputStream().use { it.copyTo(output) } }
                artwork.name
            } else {
                null
            }
            artworkCreated = writtenArtworkName != null && !hadArtwork && artwork.isFile
            checkImportCancelled(cancelled)
            val now = System.currentTimeMillis()
            val newAudio = database.runInTransaction(Callable {
                val registered = dao.audioByDedupeKey(id)
                val audioId = registered?.id ?: videoJobId ?: UUID.randomUUID().toString()
                if (registered == null) {
                    val origin = if (videoJobId == null) "local_audio" else "video"
                    dao.upsertAudio(AudioEntity(audioId, metadata.title, metadata.artist, metadata.durationMs,
                        origin, id, kind, null, now))
                }
                val registeredLocation = dao.localLocationAt(audioId, id)
                dao.upsertLocation(registeredLocation?.copy(isAvailable = true) ?: AudioLocationEntity(
                    UUID.randomUUID().toString(), audioId, id, null, null, true, now,
                ))
                if (writtenArtworkName != null && dao.selectedCover(audioId) == null) {
                    dao.upsertCover(CoverEntity(UUID.randomUUID().toString(), audioId, kind,
                        writtenArtworkName, videoCover?.positionMs, true, now))
                    dao.updateCoverMode(audioId, kind)
                }
                registered == null
            })
            marker.delete()
            marker = null
            return if (newAudio) ImportOutcome.Imported else ImportOutcome.Restored
        } finally {
            val registered = runCatching { dao.hasLocalPath(id) }.getOrNull()
            if (registered == true) {
                marker?.delete()
            } else if (registered == false) {
                if (targetCreated) target.delete()
                if (artworkCreated && runCatching { !hasArtworkReference(id) }.getOrDefault(false)) artwork.delete()
                if (!target.isFile && !artwork.isFile) marker?.delete()
            }
        }
    }

    private fun createPendingImportMarker(id: String): File {
        check(id.matches(Regex("^[a-f0-9]{64}$"))) { "Invalid audio identifier" }
        val marker = File(audioDirectory, pendingImportMarkerName(id))
        if (marker.exists()) throw IOException("This audio is already being imported")
        if (!marker.createNewFile()) throw IOException("Unable to start audio import")
        try {
            FileOutputStream(marker).use { output ->
                output.write(System.currentTimeMillis().toString().toByteArray())
                output.fd.sync()
            }
        } catch (error: IOException) {
            marker.delete()
            throw error
        }
        return marker
    }

    private fun sha256File(file: File, cancelled: () -> Boolean = { false }): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                checkImportCancelled(cancelled)
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /** Import and recovery share a process-wide lock, so pending files cannot be live here. */
    private fun cleanupOrphans() = synchronized(importRecoveryLock) {
        // With the process-wide lock held, any marker here belongs to an interrupted import.
        val registeredIds = dao.localPaths().toHashSet()
        val referencedArtwork = dao.artworkPaths().toHashSet()
        audioDirectory.listFiles()
            ?.mapNotNull { file -> pendingImportId(file.name)?.let { it to file } }
            ?.forEach { (id, marker) ->
                var audioRemoved = !shouldDeletePendingImport(id, registeredIds)
                if (!audioRemoved) {
                    val audio = importedFile(id)
                    audioRemoved = !audio.exists() || audio.delete()
                }
                val artworkName = "$id.jpg"
                var artworkRemoved = artworkName in referencedArtwork
                if (!artworkRemoved) {
                    val image = File(artworkDirectory, artworkName)
                    artworkRemoved = !image.exists() || image.delete()
                }
                val artworkPart = File(artworkDirectory, "$artworkName.part")
                val artworkPartRemoved = !artworkPart.exists() || artworkPart.delete()
                if (audioRemoved && artworkRemoved && artworkPartRemoved) marker.delete()
            }
        audioDirectory.listFiles()
            ?.filter { isPendingImportPart(it.name) }
            ?.forEach(File::delete)
    }

    private fun hasArtworkReference(id: String): Boolean = dao.hasArtworkPath("$id.jpg")

    fun save(checkpoint: PlaybackCheckpoint, updateCurrent: Boolean = true): Boolean =
        database.runInTransaction(Callable {
            val location = checkpoint.locationId?.let(dao::location) ?: return@Callable false
            if (location.audioId != checkpoint.audioId) return@Callable false
            val position = boundedPosition(checkpoint.positionMs, checkpoint.durationMs)
            dao.upsertProgress(PlaybackProgressEntity(location.id, position, System.currentTimeMillis()))
            if (updateCurrent) {
                dao.upsertPlayerState(PlayerStateEntity(1, checkpoint.audioId, location.id))
                if (checkpoint.durationMs > 0) dao.updateDuration(checkpoint.audioId, checkpoint.durationMs)
                checkpoint.queueIds?.let(dao::replaceQueue)
            }
            true
        })

    fun displayName(uri: Uri, ordinal: Int): String {
        val name = try {
            app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null }
        } catch (_: Exception) {
            null
        }
        return importDisplayName(name, ordinal)
    }

    private fun openSelectedMedia(uri: Uri): InputStream = try {
        app.contentResolver.openInputStream(uri) ?: throw ImportFileException(ImportOutcome.ReadFailed)
    } catch (_: SecurityException) {
        throw ImportFileException(ImportOutcome.PermissionDenied)
    } catch (_: IllegalArgumentException) {
        throw ImportFileException(ImportOutcome.ReadFailed)
    } catch (_: IOException) {
        throw ImportFileException(ImportOutcome.ReadFailed)
    }

    @androidx.annotation.OptIn(UnstableApi::class)
    private fun hasAudioSamples(file: File): Boolean {
        val extractor = MediaExtractorCompat(app)
        try {
            extractor.setDataSource(file.absolutePath)
            var selectedAudio = false
            for (trackIndex in 0 until extractor.trackCount) {
                val mime = extractor.getTrackFormat(trackIndex).getString(MediaFormat.KEY_MIME)
                if (mime?.startsWith("audio/") == true) {
                    extractor.selectTrack(trackIndex)
                    selectedAudio = true
                }
            }
            return selectedAudio && extractor.sampleTrackIndex >= 0 && extractor.sampleSize > 0
        } catch (_: IOException) {
            return false
        } catch (_: RuntimeException) {
            return false
        } finally {
            extractor.release()
        }
    }

    private data class Metadata(
        val title: String,
        val artist: String,
        val durationMs: Long,
        val artwork: ByteArray?,
    )

    private fun metadata(file: File, fallbackTitle: String): Metadata {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(file.absolutePath)
            fun text(key: Int) = retriever.extractMetadata(key)?.trim()?.takeIf(String::isNotEmpty)
            val picture = runCatching { retriever.embeddedPicture }.getOrNull()
            return Metadata(
                title = text(MediaMetadataRetriever.METADATA_KEY_TITLE) ?: fallbackTitle,
                artist = text(MediaMetadataRetriever.METADATA_KEY_ARTIST) ?: "未知作者",
                durationMs = text(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.coerceAtLeast(0) ?: 0,
                artwork = picture?.takeIf { it.size <= 8 * 1024 * 1024 },
            )
        } finally {
            retriever.release()
        }
    }

    private fun writeArtwork(id: String, bytes: ByteArray?): String? {
        val name = "$id.jpg"
        val target = File(artworkDirectory, name)
        if (target.isFile) return name
        if (bytes == null) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val options = BitmapFactory.Options()
        while (maxOf(bounds.outWidth, bounds.outHeight) / options.inSampleSize.coerceAtLeast(1) > 640) {
            options.inSampleSize = options.inSampleSize.coerceAtLeast(1) * 2
        }
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: return null
        var output: FileOutputStream? = null
        val atomic = AtomicFile(target)
        try {
            if (!artworkDirectory.isDirectory && !artworkDirectory.mkdirs()) return null
            output = atomic.startWrite()
            if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 88, output)) {
                throw IOException("Unable to encode artwork")
            }
            atomic.finishWrite(output)
            return name
        } catch (_: IOException) {
            output?.let(atomic::failWrite)
            return null
        } finally {
            bitmap.recycle()
        }
    }
}


internal fun pendingImportMarkerName(id: String): String = ".pending-$id.import"

internal fun pendingImportId(name: String): String? =
    Regex("^\\.pending-([a-f0-9]{64})\\.import$").matchEntire(name)?.groupValues?.get(1)

internal fun shouldDeletePendingImport(id: String, registeredIds: Set<String>): Boolean =
    id.matches(Regex("^[a-f0-9]{64}$")) && id !in registeredIds

internal fun isPendingImportPart(name: String): Boolean =
    name.startsWith("pending-") && name.endsWith(".part")

internal data class CopiedAudio(val id: String, val byteCount: Long)

internal fun copyAndDigest(
    input: InputStream,
    output: OutputStream,
    cancelled: () -> Boolean = { false },
): CopiedAudio {
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(64 * 1024)
    var total = 0L
    while (true) {
        if (cancelled()) throw InterruptedIOException("Import cancelled")
        val count = try {
            input.read(buffer)
        } catch (_: SecurityException) {
            throw ImportFileException(ImportOutcome.PermissionDenied)
        } catch (_: IOException) {
            throw ImportFileException(ImportOutcome.ReadFailed)
        }
        if (count < 0) break
        output.write(buffer, 0, count)
        digest.update(buffer, 0, count)
        total += count
    }
    if (total == 0L) throw ImportFileException(ImportOutcome.EmptyFile)
    return CopiedAudio(digest.digest().joinToString("") { "%02x".format(it) }, total)
}

internal fun boundedPosition(positionMs: Long, durationMs: Long): Long =
    if (durationMs > 0) positionMs.coerceIn(0, durationMs) else positionMs.coerceAtLeast(0)

internal fun resumePosition(positionMs: Long, durationMs: Long): Long =
    if (positionMs < 0 || durationMs > 0 && positionMs >= durationMs) 0 else positionMs
