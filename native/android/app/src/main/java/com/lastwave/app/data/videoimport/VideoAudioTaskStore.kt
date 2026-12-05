package com.lastwave.app.data.videoimport

import androidx.annotation.StringRes
import com.lastwave.app.R
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
internal data class SavedVideoAudioTask(
    val id: String,
    val title: String,
    val durationMs: Long,
    val source: String? = null,
    val artwork: String? = null,
    val releaseReadPermission: Boolean = false,
    val snapshotDigest: String? = null,
    val resultPath: String? = null,
    val artworkReady: Boolean = true,
    val failure: VideoAudioFailure? = null,
)

@Serializable
internal enum class VideoAudioFailure(@StringRes val message: Int) {
    READ(R.string.video_audio_read_failed),
    COVER(R.string.video_audio_cover_failed),
    NOT_VIDEO(R.string.video_audio_no_video),
    NO_AUDIO(R.string.video_audio_no_audio),
    UNSUPPORTED_AUDIO(R.string.video_audio_unsupported),
    CONVERSION(R.string.video_audio_convert_failed),
}

internal class VideoAudioTaskStore(private val directory: File) {
    private val task = File(directory, "task.json")
    private val discarded = File(directory, "discarded")
    val snapshot = File(directory, "source.part")
    val staging = File(directory, "audio.part")

    fun load(): SavedVideoAudioTask? = try {
        Json.decodeFromString(task.readText())
    } catch (_: FileNotFoundException) {
        null
    } catch (_: SerializationException) {
        null
    }

    fun save(value: SavedVideoAudioTask) {
        replace(task, Json.encodeToString(value).encodeToByteArray())
    }

    fun adoptSnapshot(preview: File) {
        Files.move(preview.toPath(), snapshot.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    fun markDiscarded() {
        replace(discarded, byteArrayOf())
    }

    private fun replace(destination: File, bytes: ByteArray) {
        if (!directory.isDirectory && !directory.mkdirs() && !directory.isDirectory) {
            throw IOException("Could not open conversion storage")
        }
        val pending = pendingWrite(destination)
        try {
            pending.outputStream().use { output ->
                output.write(bytes)
                output.fd.sync()
            }
            Files.move(pending.toPath(), destination.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            pending.delete()
        }
    }

    private fun pendingWrite(destination: File): File = File(directory, "${destination.name}.new")

    fun isDiscarded(): Boolean = discarded.isFile

    fun clearParts() {
        delete(snapshot)
        delete(staging)
    }

    fun removeInterruptedParts(keepSnapshot: Boolean) {
        if (!keepSnapshot) delete(snapshot)
        delete(staging)
        delete(pendingWrite(task))
        delete(pendingWrite(discarded))
    }

    fun clear() {
        removeInterruptedParts(keepSnapshot = false)
        delete(task)
        delete(discarded)
    }

    private fun delete(file: File) {
        if (!file.delete() && file.exists()) throw IOException("Could not clear video conversion")
    }
}
