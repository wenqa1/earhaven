package com.earhaven.rebuild

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream

/** In-memory counts only. Not a library model, import plan, or saved state. */
internal sealed interface PortableBackupReview {
    data class Summary(
        val format: PortableMatchFormat,
        val customPlaylists: Int,
        val skippedPlaylists: Int,
        val offlineSectionSupplied: Boolean,
        val offlinePlaylists: Int?,
        val favoriteTracks: Int?,
    ) : PortableBackupReview

    enum class Unavailable : PortableBackupReview { Read, Unsupported, Invalid, Limit }
}

/** Open exactly one stream, close it on every path, and discard the bytes and anonymous IDs. */
internal fun readPortableBackupReview(
    open: () -> InputStream?,
    checkActive: () -> Unit,
): PortableBackupReview {
    checkActive()
    val input = try {
        open()?.use { readPortableBackupBytes(it, checkActive) }
            ?: return PortableBackupReview.Unavailable.Read
    } catch (_: BackupReadLimit) {
        return PortableBackupReview.Unavailable.Limit
    } catch (_: IOException) {
        return PortableBackupReview.Unavailable.Read
    } catch (_: SecurityException) {
        return PortableBackupReview.Unavailable.Read
    } catch (_: IllegalArgumentException) {
        // A provider can reject a document it previously returned.
        return PortableBackupReview.Unavailable.Read
    }
    checkActive()
    return when (val result = PortablePreviewDecoder.decode(input)) {
        is PortablePreviewResult.Ready -> {
            val preview = result.preview
            PortableBackupReview.Summary(
                preview.format, preview.customPlaylists.size, preview.skippedPlaylists,
                preview.offline != null, preview.offline?.playlists?.size, preview.offline?.favorites?.size,
            )
        }
        PortablePreviewResult.Rejected.MALFORMED -> PortableBackupReview.Unavailable.Invalid
        PortablePreviewResult.Rejected.UNSUPPORTED -> PortableBackupReview.Unavailable.Unsupported
        PortablePreviewResult.Rejected.LIMIT -> PortableBackupReview.Unavailable.Limit
    }.also { checkActive() }
}

private fun readPortableBackupBytes(stream: InputStream, checkActive: () -> Unit): ByteArray {
    val limit = PortablePreviewDecoder.MAX_BYTES
    val scratch = ByteArray(8 * 1024)
    val output = ByteArrayOutputStream(scratch.size)
    while (output.size() < limit) {
        checkActive()
        val count = stream.read(scratch, 0, minOf(scratch.size, limit - output.size()))
        if (count < 0) return output.toByteArray()
        if (count == 0) {
            // Tolerate a provider that temporarily returns zero for a non-empty request.
            checkActive()
            val one = stream.read()
            if (one < 0) return output.toByteArray()
            output.write(one)
        } else output.write(scratch, 0, count)
    }
    checkActive()
    if (stream.read() != -1) throw BackupReadLimit()
    return output.toByteArray()
}

private class BackupReadLimit : IOException()
