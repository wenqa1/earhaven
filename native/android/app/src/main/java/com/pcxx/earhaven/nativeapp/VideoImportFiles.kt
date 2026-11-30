package com.pcxx.earhaven.nativeapp

import com.pcxx.earhaven.nativeapp.domain.CoverMode
import com.pcxx.earhaven.nativeapp.domain.ImportOutcome
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

internal class VideoImportFiles private constructor(val directory: File) {
    val source = File(directory, "source.video")
    val audio = File(directory, "audio.m4a")
    val customCover = File(directory, "custom.jpg")
    private val digestFile = File(directory, "source.sha256")
    private val autoFrameFile = File(directory, "auto-frame")

    fun frame(positionMs: Long): File {
        require(positionMs >= 0)
        return File(directory, "frame-$positionMs.jpg")
    }

    fun sourceDigest(): String? = digestFile.takeIf(File::isFile)?.readText()?.takeIf {
        it.matches(Regex("[a-f0-9]{64}"))
    }

    fun writeSourceDigest(digest: String) = digestFile.writeImportFile { it.write(digest.toByteArray()) }

    fun autoFramePosition(): Long? = autoFrameFile.takeIf(File::isFile)?.readText()?.toLongOrNull()

    fun writeAutoFrame(positionMs: Long?) = autoFrameFile.writeImportFile {
        it.write(positionMs?.toString().orEmpty().toByteArray())
    }

    fun createDirectory() {
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("Unable to create video workspace")
    }

    fun resolveCover(selection: VideoCoverSelection, candidates: List<Long>): ResolvedVideoCover? {
        val position = when (selection) {
            VideoCoverSelection.Auto -> autoFramePosition() ?: return null
            is VideoCoverSelection.Frame -> selection.positionMs
            VideoCoverSelection.Custom -> null
        }
        if (position != null && position !in candidates) throw VideoImportException(ImportOutcome.SaveFailed)
        val cover = position?.let(::frame) ?: customCover
        if (!cover.isFile) throw VideoImportException(ImportOutcome.SaveFailed)
        return when (selection) {
            VideoCoverSelection.Auto -> ResolvedVideoCover(cover, CoverMode.AUTO, null)
            is VideoCoverSelection.Frame -> ResolvedVideoCover(cover, CoverMode.FRAME, position)
            VideoCoverSelection.Custom -> ResolvedVideoCover(cover, CoverMode.CUSTOM, null)
        }
    }

    companion object {
        fun inWorkspace(root: File, jobId: String): VideoImportFiles {
            require(runCatching { UUID.fromString(jobId).toString() == jobId }.getOrDefault(false))
            return VideoImportFiles(File(root, jobId))
        }
    }
}

internal data class PreparedVideoImport(
    val candidateFramePositionsMs: List<Long>,
    val selectedAutoFramePositionMs: Long?,
)

internal sealed interface VideoCoverSelection {
    data object Auto : VideoCoverSelection
    data object Custom : VideoCoverSelection
    data class Frame(val positionMs: Long) : VideoCoverSelection
}

internal data class ResolvedVideoCover(val file: File, val mode: CoverMode, val positionMs: Long?)

internal class VideoImportException(val outcome: ImportOutcome) : IOException()

internal fun checkImportCancelled(cancelled: () -> Boolean) {
    if (cancelled() || Thread.currentThread().isInterrupted) throw InterruptedIOException("Import cancelled")
}

internal fun File.writeImportFile(write: (FileOutputStream) -> Unit) {
    val temporary = File(parentFile, "$name.part")
    try {
        FileOutputStream(temporary).use { output ->
            write(output)
            output.fd.sync()
        }
        temporary.moveImportFileTo(this)
    } finally {
        temporary.delete()
    }
}

internal fun File.moveImportFileTo(destination: File) {
    Files.move(toPath(), destination.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
}
