package com.pcxx.earhaven.nativeapp

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.media.MediaMetadataRetriever
import android.os.Build
import java.io.File
import java.io.IOException
import java.io.InputStream
import kotlin.math.roundToInt

private const val MaxCoverSide = 640
private const val MaxCoverDecodeSide = MaxCoverSide * 2

internal fun prepareVideoCovers(
    files: VideoImportFiles,
    durationMs: Long,
    cancelled: () -> Boolean,
    onProgress: (Double) -> Unit,
): PreparedVideoImport {
    val positions = videoFramePositions(durationMs)
    val candidates = mutableListOf<Long>()
    var auto: Long? = null
    val retriever = MediaMetadataRetriever()
    try {
        val readable = try {
            files.source.inputStream().use { retriever.setDataSource(it.fd) }
            true
        } catch (_: RuntimeException) {
            false
        }
        positions.forEachIndexed { index, position ->
            checkImportCancelled(cancelled)
            val file = files.frame(position)
            if (!file.isFile) {
                val bitmap = if (readable) videoFrameAt(retriever, position) else null
                if (bitmap != null) {
                    val scaled = bitmap.scaleAndRecycle()
                    try {
                        checkImportCancelled(cancelled)
                        file.writeCover(scaled)
                    } finally {
                        scaled.recycle()
                    }
                } else {
                    extractVideoCoverWithFFmpeg(files.source, position, file, cancelled)
                }
            }
            if (file.isFile) {
                candidates += position
                if (auto == null && file.hasAutoCoverDetail()) auto = position
            }
            onProgress((index + 1.0) / positions.size)
        }
    } finally {
        retriever.release()
    }
    checkImportCancelled(cancelled)
    files.writeAutoFrame(auto)
    return PreparedVideoImport(candidates, auto)
}

internal fun stageCustomVideoCover(destination: File, openPhoto: () -> InputStream) {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    openPhoto().use { BitmapFactory.decodeStream(it, null, bounds) }
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw IOException("Unable to read cover image")
    val options = BitmapFactory.Options().apply { inSampleSize = 1 }
    while (maxOf(bounds.outWidth, bounds.outHeight) / options.inSampleSize > MaxCoverDecodeSide) {
        options.inSampleSize *= 2
    }
    val orientation = try {
        openPhoto().use {
            ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        }
    } catch (_: IOException) {
        ExifInterface.ORIENTATION_NORMAL
    }
    val bitmap = openPhoto().use { BitmapFactory.decodeStream(it, null, options) }
        ?: throw IOException("Unable to decode cover image")
    val scaled = bitmap.scaleAndRecycle()
    val oriented = scaled.applyOrientationAndRecycle(orientation)
    try {
        destination.writeCover(oriented)
    } finally {
        oriented.recycle()
    }
}

private fun videoFrameAt(retriever: MediaMetadataRetriever, positionMs: Long): Bitmap? = try {
    val timeUs = positionMs * 1000L
    val option = MediaMetadataRetriever.OPTION_CLOSEST
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
        retriever.getScaledFrameAtTime(timeUs, option, MaxCoverSide, MaxCoverSide)
    } else {
        retriever.getFrameAtTime(timeUs, option)
    }
} catch (_: RuntimeException) {
    null
}

private fun Bitmap.scaleAndRecycle(): Bitmap {
    val longestSide = maxOf(width, height)
    if (longestSide <= MaxCoverSide) return this
    val scale = MaxCoverSide.toDouble() / longestSide
    return try {
        Bitmap.createScaledBitmap(
            this, (width * scale).roundToInt().coerceAtLeast(1), (height * scale).roundToInt().coerceAtLeast(1), true,
        )
    } finally {
        recycle()
    }
}

private fun Bitmap.applyOrientationAndRecycle(orientation: Int): Bitmap {
    val transform = Matrix()
    when (orientation) {
        ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> transform.setScale(-1f, 1f)
        ExifInterface.ORIENTATION_ROTATE_180 -> transform.setRotate(180f)
        ExifInterface.ORIENTATION_FLIP_VERTICAL -> transform.setScale(1f, -1f)
        ExifInterface.ORIENTATION_TRANSPOSE -> {
            transform.setRotate(90f)
            transform.postScale(-1f, 1f)
        }
        ExifInterface.ORIENTATION_ROTATE_90 -> transform.setRotate(90f)
        ExifInterface.ORIENTATION_TRANSVERSE -> {
            transform.setRotate(-90f)
            transform.postScale(-1f, 1f)
        }
        ExifInterface.ORIENTATION_ROTATE_270 -> transform.setRotate(-90f)
        else -> return this
    }
    val oriented = Bitmap.createBitmap(this, 0, 0, width, height, transform, true)
    if (oriented !== this) recycle()
    return oriented
}

private fun File.writeCover(bitmap: Bitmap) = writeImportFile { output ->
    if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 88, output)) throw IOException("Unable to write cover image")
}

private fun File.hasAutoCoverDetail(): Boolean {
    val options = BitmapFactory.Options().apply { inSampleSize = 8 }
    val bitmap = BitmapFactory.decodeFile(absolutePath, options) ?: return false
    return try {
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        for (index in pixels.indices) {
            val rgb = pixels[index]
            val red = rgb shr 16 and 255
            val green = rgb shr 8 and 255
            val blue = rgb and 255
            pixels[index] = (299 * red + 587 * green + 114 * blue) / 1000
        }
        isAutoCoverCandidate(pixels)
    } finally {
        bitmap.recycle()
    }
}

internal fun videoFramePositions(durationMs: Long): List<Long> {
    if (durationMs <= 0) return listOf(0L)
    val safeDuration = durationMs.coerceAtMost(Long.MAX_VALUE / 1000)
    return buildList {
        listOf(5, 15, 25, 40, 55, 70, 85).forEach { percent -> add(safeDuration * percent / 100) }
        add(minOf(10_000L, safeDuration - 1))
    }.distinct()
}

internal fun isAutoCoverCandidate(luminance: IntArray): Boolean {
    if (luminance.isEmpty()) return false
    val mean = luminance.average()
    if (mean < 18.0) return false
    val variance = luminance.sumOf { (it - mean) * (it - mean) } / luminance.size
    return variance >= 96.0
}
