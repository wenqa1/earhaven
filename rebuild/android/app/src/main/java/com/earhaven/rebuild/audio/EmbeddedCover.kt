package com.earhaven.rebuild.audio

import android.content.ContentResolver
import android.content.Context
import android.content.res.AssetFileDescriptor
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaDataSource
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.CancellationSignal
import android.system.Os
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

private const val MAX_METADATA_READ = 12 * 1024 * 1024
private const val MAX_PICTURE_BYTES = 6 * 1024 * 1024
private const val MAX_SOURCE_EDGE = 16_384
private const val MAX_SOURCE_PIXELS = 64_000_000L
private const val MAX_COVER_EDGE = 1024
private const val MAX_COVER_BYTES = MAX_COVER_EDGE * MAX_COVER_EDGE * 4

// Limit concurrent native decodes during rapid track changes. Never cache URIs or artwork here.
private val artworkWorker = Dispatchers.IO.limitedParallelism(1)

/** Reads only a picker-granted document. Missing, unsupported or revoked art uses the UI fallback. */
internal suspend fun loadEmbeddedCover(context: Context, uri: Uri): Bitmap? {
    if (uri.scheme != ContentResolver.SCHEME_CONTENT || uri.authority.isNullOrBlank()) return null
    return withContext(artworkWorker) {
        try {
            val bytes = readPicture(context.applicationContext.contentResolver, uri)
                ?: return@withContext null
            ensureActive()
            if (bytes.size !in 1..MAX_PICTURE_BYTES) return@withContext null

            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
            val width = options.outWidth
            val height = options.outHeight
            if (width !in 1..MAX_SOURCE_EDGE || height !in 1..MAX_SOURCE_EDGE ||
                width.toLong() * height > MAX_SOURCE_PIXELS
            ) return@withContext null

            options.inJustDecodeBounds = false
            options.inScaled = false
            options.inPreferredConfig = Bitmap.Config.ARGB_8888
            options.inSampleSize = 1
            while (maxOf(width, height) > MAX_COVER_EDGE * options.inSampleSize) {
                options.inSampleSize *= 2
            }
            ensureActive()
            val cover = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
                ?: return@withContext null
            if (cover.width > MAX_COVER_EDGE || cover.height > MAX_COVER_EDGE ||
                cover.allocationByteCount > MAX_COVER_BYTES
            ) {
                cover.recycle()
                return@withContext null
            }
            cover
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Do not expose paths, provider messages or decoder errors in logs or the interface.
            null
        }
    }
}

private suspend fun readPicture(resolver: ContentResolver, uri: Uri): ByteArray? =
    suspendCancellableCoroutine { pending ->
        val signal = CancellationSignal()
        pending.invokeOnCancellation { signal.cancel() }
        pending.resumeWith(runCatching {
            resolver.openAssetFileDescriptor(uri, "r", signal)?.use { asset ->
                signal.throwIfCanceled()
                val retriever = MediaMetadataRetriever()
                try {
                    retriever.setDataSource(ArtworkSource(asset, signal))
                    signal.throwIfCanceled()
                    retriever.embeddedPicture
                } finally {
                    retriever.release()
                }
            }
        })
    }

/**
 * A read budget limits metadata scanning before embeddedPicture creates its byte array. Random
 * access still allows an MP4 tag at the end of a long track. Respect a provider's subfile range.
 */
private class ArtworkSource(
    private val asset: AssetFileDescriptor,
    private val signal: CancellationSignal,
) : MediaDataSource() {
    private val length = asset.length
    private var remaining = MAX_METADATA_READ

    override fun getSize(): Long = length

    @Synchronized
    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (size == 0) return 0
        if (signal.isCanceled || remaining <= 0 || position < 0 ||
            position > Long.MAX_VALUE - asset.startOffset
        ) return -1
        val available = if (length < 0) Long.MAX_VALUE else length - position
        if (available <= 0) return -1
        val count = minOf(size, remaining, available.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
        val read = try {
            Os.pread(asset.fileDescriptor, buffer, offset, count, asset.startOffset + position)
        } catch (_: Exception) {
            return -1 // Non-seekable or unavailable document.
        }
        if (read <= 0) return -1
        remaining -= read
        return read
    }

    // The enclosing use block owns the descriptor.
    @Synchronized
    override fun close() {
        remaining = 0
    }
}
