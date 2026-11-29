package com.pcxx.earhaven.nativeapp

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import android.util.AtomicFile
import androidx.media3.common.util.UnstableApi
import androidx.media3.inspector.MediaExtractorCompat
import com.pcxx.earhaven.nativeapp.domain.AudioItem
import com.pcxx.earhaven.nativeapp.domain.ImportOutcome
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.io.OutputStream
import java.security.MessageDigest

internal data class LibrarySnapshot(val items: List<AudioItem>, val playback: SavedPlayback)

internal data class SavedPlayback(
    val currentId: String?,
    val positionMs: Long,
    val queueIds: List<String>,
)

internal data class PlaybackCheckpoint(
    val audioId: String,
    val positionMs: Long,
    val durationMs: Long,
    val queueIds: List<String>? = null,
)

/** Callers perform database and file work on their storage executors. */
internal class LibraryStore(context: Context) : AutoCloseable {
    private val app = context.applicationContext
    private val database = LibraryDatabase(app)
    private val audioDirectory = File(app.filesDir, "imported_audio")
    private val artworkDirectory = File(app.filesDir, "audio_artwork")

    private companion object {
        /** Serializes imports and recovery across every store in this app process. */
        val importRecoveryLock = Any()
    }

    fun load(): LibrarySnapshot {
        cleanupOrphans()
        val db = database.readableDatabase
        val items = mutableListOf<AudioItem>()
        db.rawQuery(
            "SELECT id, title, artist, duration_ms, artwork_name FROM audio " +
                "ORDER BY imported_at DESC, id",
            null,
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val artwork = cursor.getString(4)?.let { File(artworkDirectory, it) }
                items += AudioItem(
                    id = cursor.getString(0),
                    title = cursor.getString(1),
                    artist = cursor.getString(2),
                    durationMs = cursor.getLong(3),
                    artworkPath = artwork?.takeIf(File::isFile)?.absolutePath,
                )
            }
        }
        return LibrarySnapshot(items, readPlayback())
    }

    fun readPlayback(): SavedPlayback {
        val db = database.readableDatabase
        db.beginTransactionNonExclusive()
        try {
            val currentId = db.rawQuery(
                "SELECT audio_id FROM player_state WHERE singleton = 1",
                null,
            ).use { if (it.moveToFirst()) it.getString(0) else null }
            val queueIds = mutableListOf<String>()
            db.rawQuery("SELECT audio_id FROM play_queue ORDER BY position", null).use {
                while (it.moveToNext()) queueIds += it.getString(0)
            }
            val playback = SavedPlayback(currentId, currentId?.let(::readPosition) ?: 0L, queueIds)
            db.setTransactionSuccessful()
            return playback
        } finally {
            db.endTransaction()
        }
    }

    fun readPosition(id: String): Long = database.readableDatabase.rawQuery(
        "SELECT p.position_ms, a.duration_ms FROM playback_progress p " +
            "JOIN audio a ON a.id = p.audio_id WHERE p.audio_id = ?",
        arrayOf(id),
    ).use {
        if (it.moveToFirst()) resumePosition(it.getLong(0), it.getLong(1)) else 0L
    }

    fun audioFile(id: String): File {
        require(id.matches(Regex("[a-f0-9]{64}"))) { "Invalid audio identifier" }
        return File(audioDirectory, id)
    }

    fun importFile(uri: Uri, name: String, cancelled: () -> Boolean): ImportOutcome = synchronized(importRecoveryLock) {
        cleanupOrphans()
        importFileLocked(uri, name, cancelled)
    }

    private fun importFileLocked(uri: Uri, name: String, cancelled: () -> Boolean): ImportOutcome {
        if (uri.scheme != "content" && uri.scheme != "file") throw ImportFileException(ImportOutcome.ReadFailed)
        if (cancelled()) throw InterruptedIOException("Import cancelled")
        if (!audioDirectory.isDirectory && !audioDirectory.mkdirs()) {
            throw IOException("Unable to create audio storage")
        }
        val temporary = File.createTempFile("pending-", ".part", audioDirectory)
        var copiedId: String? = null
        var target: File? = null
        var targetCreated = false
        var artwork: File? = null
        var artworkCreated = false
        var marker: File? = null
        try {
            val copied = openSelectedAudio(uri).use { input ->
                FileOutputStream(temporary).use { output ->
                    copyAndDigest(input, output, cancelled).also { output.fd.sync() }
                }
            }
            if (cancelled()) throw InterruptedIOException("Import cancelled")
            copiedId = copied.id
            target = audioFile(copied.id)
            val db = database.writableDatabase
            val exists = db.rawQuery("SELECT 1 FROM audio WHERE id = ?", arrayOf(copied.id))
                .use { it.moveToFirst() }
            if (exists && target.isFile) return ImportOutcome.Duplicate
            if (target.exists() && !target.isFile) throw ImportFileException(ImportOutcome.SaveFailed)
            if (target.isFile && sha256File(target) != copied.id) {
                throw IOException("Existing audio copy does not match its content identifier")
            }
            if (!hasAudioSamples(temporary)) throw ImportFileException(ImportOutcome.InvalidAudio)
            val fallbackTitle = name.substringBeforeLast('.').trim().ifEmpty { name }
            val metadata = try {
                metadata(temporary, fallbackTitle)
            } catch (_: RuntimeException) {
                Metadata(fallbackTitle, "未知作者", 0L, null)
            }
            if (cancelled()) throw InterruptedIOException("Import cancelled")
            marker = createPendingImportMarker(copied.id)
            if (!target.exists()) {
                if (!temporary.renameTo(target)) {
                    throw IOException("Unable to finish audio copy")
                }
                targetCreated = true
            }
            val artworkName = "${copied.id}.jpg"
            val hadArtwork = File(artworkDirectory, artworkName).isFile
            val writtenArtworkName = writeArtwork(copied.id, metadata.artwork)
            if (writtenArtworkName != null) {
                artwork = File(artworkDirectory, writtenArtworkName)
                artworkCreated = !hadArtwork && artwork.isFile
            }
            if (cancelled()) throw InterruptedIOException("Import cancelled")
            val values = ContentValues().apply {
                put("id", copied.id)
                put("title", metadata.title)
                put("artist", metadata.artist)
                put("duration_ms", metadata.durationMs)
                put("artwork_name", writtenArtworkName)
                put("imported_at", System.currentTimeMillis())
            }
            val inserted = db.insertWithOnConflict("audio", null, values, SQLiteDatabase.CONFLICT_IGNORE) != -1L
            if (!inserted && !isRegistered(copied.id)) throw ImportFileException(ImportOutcome.SaveFailed)
            marker.delete()
            marker = null
            return if (inserted) ImportOutcome.Imported else ImportOutcome.Restored
        } finally {
            temporary.delete()
            val id = copiedId
            if (id != null) {
                val registered = runCatching { isRegistered(id) }.getOrNull()
                if (registered == true) {
                    marker?.delete()
                } else if (registered == false) {
                    if (targetCreated) target?.delete()
                    if (artworkCreated && runCatching { !hasArtworkReference(id) }.getOrDefault(false)) {
                        artwork?.delete()
                    }
                    val remainingOwnedFiles = target?.isFile == true || artwork?.isFile == true
                    if (!remainingOwnedFiles) marker?.delete()
                }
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

    private fun sha256File(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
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
        val db = database.readableDatabase
        val registeredIds = mutableSetOf<String>()
        db.rawQuery("SELECT id FROM audio", null).use { cursor ->
            while (cursor.moveToNext()) registeredIds += cursor.getString(0)
        }
        val referencedArtwork = mutableSetOf<String>()
        db.rawQuery("SELECT artwork_name FROM audio WHERE artwork_name IS NOT NULL", null).use { cursor ->
            while (cursor.moveToNext()) referencedArtwork += cursor.getString(0)
        }
        audioDirectory.listFiles()
            ?.mapNotNull { file -> pendingImportId(file.name)?.let { it to file } }
            ?.forEach { (id, marker) ->
                var audioRemoved = !shouldDeletePendingImport(id, registeredIds)
                if (!audioRemoved) {
                    val audio = audioFile(id)
                    audioRemoved = !audio.exists() || audio.delete()
                }
                val artworkName = "$id.jpg"
                var artworkRemoved = artworkName in referencedArtwork
                if (!artworkRemoved) {
                    val image = File(artworkDirectory, artworkName)
                    artworkRemoved = !image.exists() || image.delete()
                }
                if (audioRemoved && artworkRemoved) marker.delete()
            }
        audioDirectory.listFiles()
            ?.filter { isPendingImportPart(it.name) }
            ?.forEach(File::delete)
    }

    private fun isRegistered(id: String): Boolean = database.readableDatabase.rawQuery(
        "SELECT 1 FROM audio WHERE id = ?",
        arrayOf(id),
    ).use { it.moveToFirst() }

    private fun hasArtworkReference(id: String): Boolean = database.readableDatabase.rawQuery(
        "SELECT 1 FROM audio WHERE id = ? AND artwork_name = ?",
        arrayOf(id, "$id.jpg"),
    ).use { it.moveToFirst() }

    fun save(checkpoint: PlaybackCheckpoint, updateCurrent: Boolean = true): Boolean {
        val db = database.writableDatabase
        db.beginTransaction()
        try {
            val exists = db.rawQuery(
                "SELECT 1 FROM audio WHERE id = ?",
                arrayOf(checkpoint.audioId),
            ).use { it.moveToFirst() }
            if (!exists) return false
            val position = boundedPosition(checkpoint.positionMs, checkpoint.durationMs)
            db.insertWithOnConflict(
                "playback_progress", null,
                ContentValues().apply {
                    put("audio_id", checkpoint.audioId)
                    put("position_ms", position)
                    put("updated_at", System.currentTimeMillis())
                },
                SQLiteDatabase.CONFLICT_REPLACE,
            )
            if (!updateCurrent) {
                db.setTransactionSuccessful()
                return true
            }
            db.insertWithOnConflict(
                "player_state", null,
                ContentValues().apply {
                    put("singleton", 1)
                    put("audio_id", checkpoint.audioId)
                },
                SQLiteDatabase.CONFLICT_REPLACE,
            )
            if (checkpoint.durationMs > 0) {
                db.update("audio", ContentValues().apply {
                    put("duration_ms", checkpoint.durationMs)
                }, "id = ?", arrayOf(checkpoint.audioId))
            }
            checkpoint.queueIds?.let { ids ->
                db.delete("play_queue", null, null)
                db.compileStatement(
                    "INSERT OR IGNORE INTO play_queue(position, audio_id) " +
                        "SELECT ?, id FROM audio WHERE id = ?",
                ).use { insert ->
                    ids.distinct().forEachIndexed { index, id ->
                        insert.bindLong(1, index.toLong())
                        insert.bindString(2, id)
                        insert.executeInsert()
                    }
                }
            }
            db.setTransactionSuccessful()
            return true
        } finally {
            db.endTransaction()
        }
    }

    override fun close() = database.close()

    fun displayName(uri: Uri, ordinal: Int): String {
        val name = try {
            app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null }
        } catch (_: Exception) {
            null
        }
        return importDisplayName(name, ordinal)
    }

    private fun openSelectedAudio(uri: Uri): InputStream = try {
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

private class LibraryDatabase(context: Context) : SQLiteOpenHelper(context, "native_library.db", null, 1) {
    override fun onConfigure(db: SQLiteDatabase) = db.setForeignKeyConstraintsEnabled(true)

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE audio (id TEXT PRIMARY KEY, title TEXT NOT NULL, artist TEXT NOT NULL, " +
            "duration_ms INTEGER NOT NULL DEFAULT 0 CHECK(duration_ms >= 0), artwork_name TEXT, imported_at INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE playback_progress (audio_id TEXT PRIMARY KEY REFERENCES audio(id) ON DELETE CASCADE, " +
            "position_ms INTEGER NOT NULL CHECK(position_ms >= 0), updated_at INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE player_state (singleton INTEGER PRIMARY KEY CHECK(singleton = 1), " +
            "audio_id TEXT REFERENCES audio(id) ON DELETE SET NULL)")
        db.execSQL("CREATE TABLE play_queue (position INTEGER PRIMARY KEY CHECK(position >= 0), " +
            "audio_id TEXT NOT NULL UNIQUE REFERENCES audio(id) ON DELETE CASCADE)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        throw IOException("Unsupported library schema upgrade")
    }
}
