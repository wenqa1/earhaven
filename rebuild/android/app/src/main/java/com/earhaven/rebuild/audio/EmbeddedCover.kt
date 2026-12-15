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
import com.earhaven.rebuild.LocalTrackTags
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

private const val MAX_METADATA_READ = 12 * 1024 * 1024
private const val MAX_TAG_METADATA_READ = 2 * 1024 * 1024
private const val MAX_PICTURE_BYTES = 6 * 1024 * 1024
private const val MAX_SOURCE_EDGE = 16_384
private const val MAX_SOURCE_PIXELS = 64_000_000L
private const val MAX_COVER_EDGE = 1024
private const val MAX_COVER_BYTES = MAX_COVER_EDGE * MAX_COVER_EDGE * 4

// Limit concurrent native decodes during rapid track changes. Never cache URIs or artwork here.
private val artworkWorker = Dispatchers.IO.limitedParallelism(1)
private val tagWorker = Dispatchers.IO.limitedParallelism(1)

/** Reads only a picker-granted document. Missing, unsupported or revoked art uses the UI fallback. */
internal suspend fun loadEmbeddedCover(context: Context, uri: Uri): Bitmap? {
    if (uri.scheme != ContentResolver.SCHEME_CONTENT || uri.authority.isNullOrBlank()) return null
    return withContext(artworkWorker) {
        try {
            val bytes = readGrantedMetadata(context.applicationContext.contentResolver, uri, MAX_METADATA_READ) {
                it.embeddedPicture
            }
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

/** Text only, read through the same bounded picker-granted descriptor as artwork. */
internal suspend fun loadEmbeddedTags(context: Context, uri: Uri): LocalTrackTags? {
    if (uri.scheme != ContentResolver.SCHEME_CONTENT || uri.authority.isNullOrBlank()) return null
    return try {
        withTimeoutOrNull(2_500L) {
            withContext(tagWorker) {
                readGrantedMetadata(context.applicationContext.contentResolver, uri, MAX_TAG_METADATA_READ) { reader ->
                    LocalTrackTags.fromEmbedded(
                        reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE),
                        reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST),
                        reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM),
                    )
                }
            }
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }
}

private suspend fun <T> readGrantedMetadata(
    resolver: ContentResolver,
    uri: Uri,
    limit: Int,
    extract: (MediaMetadataRetriever) -> T,
): T? = suspendCancellableCoroutine { pending ->
    val signal = CancellationSignal()
    pending.invokeOnCancellation { signal.cancel() }
    pending.resumeWith(runCatching {
        resolver.openAssetFileDescriptor(uri, "r", signal)?.use { asset ->
            signal.throwIfCanceled()
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(BoundedMetadataSource(asset, signal, limit))
                signal.throwIfCanceled()
                extract(retriever)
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
internal class BoundedMetadataSource(
    private val asset: AssetFileDescriptor,
    private val signal: CancellationSignal,
    limit: Int,
) : MediaDataSource() {
    private val length = asset.length
    private var remaining = limit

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
