package com.earhaven.rebuild

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ContentResolver
import android.content.Intent
import android.content.res.AssetFileDescriptor
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.CancellationSignal
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.earhaven.rebuild.audio.BoundedMetadataSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

private const val READ_ONLY = Intent.FLAG_GRANT_READ_URI_PERMISSION
private const val PERSISTABLE = Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
private const val VIDEO_PROBE_BYTES = 8 * 1024 * 1024

@Composable
internal fun rememberSavedVideoPicker(model: ListeningModel): () -> Unit {
    val fallback = stringResource(R.string.video_title)
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val data = result.data
            val uri = data?.data
            if (data == null || uri == null) model.notice = R.string.video_unavailable
            else model.importLocalVideo(uri, data.flags, fallback)
        }
    }
    return {
        try {
            picker.launch(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                type = "video/mp4"
                addCategory(Intent.CATEGORY_OPENABLE)
                putExtra(Intent.EXTRA_LOCAL_ONLY, true)
                addFlags(READ_ONLY or PERSISTABLE)
            })
        } catch (_: ActivityNotFoundException) {
            model.notice = R.string.video_unavailable
        } catch (_: SecurityException) {
            model.notice = R.string.video_unavailable
        }
    }
}

/**
 * A successful inspection is not a promise of flawless hardware playback. Use the
 * same read-only descriptor path for admission and each subsequent decoder open.
 * Neither metadata parser receives a URL or a path. Each has a bounded byte budget.
 */
internal fun inspectSavedVideo(file: AssetFileDescriptor, signal: CancellationSignal): Float {
    signal.throwIfCanceled()
    val reader = MediaMetadataRetriever()
    val aspect = try {
        reader.setDataSource(BoundedMetadataSource(file, signal, VIDEO_PROBE_BYTES))
        fun field(key: Int) = reader.extractMetadata(key)
        checkNotNull(SavedVideoPolicy.displayAspect(
            field(MediaMetadataRetriever.METADATA_KEY_MIMETYPE),
            field(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0,
            field(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0,
            field(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0,
            field(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L,
            field(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) == "yes",
            field(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) == "yes",
        ))
    } finally {
        reader.release()
    }
    signal.throwIfCanceled()
    val extractor = MediaExtractor()
    try {
        extractor.setDataSource(BoundedMetadataSource(file, signal, VIDEO_PROBE_BYTES))
        val count = extractor.trackCount
        check(count in 2..64)
        val codecs = MediaCodecList(MediaCodecList.REGULAR_CODECS)
        var sound = false
        var image = false
        for (index in 0 until count) {
            signal.throwIfCanceled()
            val format = extractor.getTrackFormat(index)
            val type = format.getString(MediaFormat.KEY_MIME) ?: continue
            if (type.startsWith("audio/") && !sound) sound = codecs.findDecoderForFormat(format) != null
            if (type.startsWith("video/") && !image) image = codecs.findDecoderForFormat(format) != null
            if (sound && image) break
        }
        check(sound && image)
    } finally {
        extractor.release()
    }
    signal.throwIfCanceled()
    return aspect
}

internal suspend fun inspectPickedVideo(resolver: ContentResolver, uri: Uri, fallback: String): String? = try {
    withTimeoutOrNull(8_000L) {
        withContext(Dispatchers.IO) {
            suspendCancellableCoroutine<String> { pending ->
                val signal = CancellationSignal()
                pending.invokeOnCancellation { signal.cancel() }
                pending.resumeWith(runCatching {
                    check(LocalVideoPolicy.accepts(resolver.getType(uri)))
                    signal.throwIfCanceled()
                    checkNotNull(resolver.openAssetFileDescriptor(uri, "r", signal)).use { file ->
                        inspectSavedVideo(file, signal)
                    }
                    val title = runCatching {
                        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null, signal)
                            ?.use { if (it.moveToFirst()) safeFolderLabel(it.getString(0)) else null }
                    }.getOrNull()
                    signal.throwIfCanceled()
                    title ?: fallback
                })
            }
        }
    }
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (_: Exception) {
    null
}

internal fun retainVideoRead(
    resolver: ContentResolver, uri: Uri, flags: Int, prior: VideoReadGrant?, validated: Boolean,
): VideoReadGrant? = SavedVideoPolicy.retain(
    prior, validated, flags and READ_ONLY != 0, flags and PERSISTABLE != 0,
    hasExactRead = { resolver.persistedUriPermissions.any { it.isReadPermission && it.uri == uri } },
    takeRead = { resolver.takePersistableUriPermission(uri, READ_ONLY) },
)
