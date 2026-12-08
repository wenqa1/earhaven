package com.lastwave.app.data.videoimport

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.CancellationSignal
import android.os.SystemClock
import android.provider.OpenableColumns
import com.lastwave.app.R
import com.lastwave.app.data.generate.GeneratedTrack
import com.lastwave.app.data.localmusic.LocalMusicLibrary
import com.lastwave.app.data.localmusic.LocalOfflineRepository
import com.lastwave.app.data.webdav.WEBDAV_SCHEME
import com.lastwave.app.playback.MediaType
import com.lastwave.app.playback.PlayableTrack
import com.lastwave.app.util.AppLocaleManager
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

internal data class VideoCoverFrame(val timeMs: Long, val bitmap: Bitmap)

internal class VideoAudioSnapshot(val file: File, val digest: ByteArray)

internal data class VideoAudioSource(
    val uri: Uri,
    val title: String,
    val durationMs: Long,
    val frames: List<VideoCoverFrame>,
    val suggestedFrame: VideoCoverFrame?,
    val snapshot: VideoAudioSnapshot? = null,
    val filename: String? = null,
    val savedTrack: GeneratedTrack? = null,
) {
    val currentArtwork: String? get() = savedTrack?.artworkUrl
}

internal enum class VideoAudioProblem { NOT_VIDEO, NO_AUDIO, UNSUPPORTED_AUDIO }

internal class VideoAudioException(val problem: VideoAudioProblem) : IOException()

internal class VideoAudioImporter @Inject constructor(
    @ApplicationContext private val context: Context,
    private val library: LocalMusicLibrary,
    private val videoUriPermissions: LocalVideoUriPermissions = LocalVideoUriPermissions(context),
) {
    suspend fun savedConversion(uri: Uri): GeneratedTrack? = withContext(Dispatchers.IO) {
        cleanupStaleVideoAudioStagingFiles(context.cacheDir)
        if (!library.hasVideoAudioRevisions(uri)) return@withContext null
        library.findConvertedVideoAudio(uri, readSourceDigest(uri))
    }

    suspend fun savedConversion(uri: Uri, digest: ByteArray): GeneratedTrack? =
        library.findConvertedVideoAudio(uri, digest)

    suspend fun savedResult(path: String): GeneratedTrack? = library.findConvertedVideoAudioByPath(path)

    suspend fun snapshot(uri: Uri, destination: File): ByteArray = withContext(Dispatchers.IO) {
        readSourceDigest(uri, destination)
    }

    suspend fun originalVideoTrack(uri: Uri, knownVideo: VideoAudioSource? = null): PlayableTrack =
        withContext(Dispatchers.IO) {
            if (uri.scheme != ContentResolver.SCHEME_CONTENT) throw IOException("Expected a document video URI")
            val known = knownVideo?.takeIf { it.uri == uri && it.snapshot == null }
            val title = known?.title ?: videoTitle(readDocumentName(uri))
            videoUriPermissions.take(uri)
            PlayableTrack(
                title = title,
                artist = AppLocaleManager.wrap(context).getString(R.string.local_video_title),
                playbackUrl = uri.toString(),
                durationMs = known?.durationMs?.takeIf { it > 0L },
                mediaType = MediaType.LOCAL_VIDEO,
            )
        }

    suspend fun inspect(uri: Uri, snapshot: VideoAudioSnapshot? = null): VideoAudioSource = withContext(Dispatchers.IO) {
        if (snapshot == null && uri.scheme != ContentResolver.SCHEME_CONTENT) throw IOException("Expected a document video URI")
        val filename = if (snapshot == null) readDocumentName(uri) else uri.lastPathSegment
        inspectSource(uri, snapshot, filename, forMp3 = true)
    }

    suspend fun inspectForImport(uri: Uri, snapshot: VideoAudioSnapshot? = null): VideoAudioSource {
        var localPreview: File? = null
        try {
            return withContext(Dispatchers.IO) {
                val filename = when (uri.scheme) {
                    ContentResolver.SCHEME_CONTENT -> readDocumentName(uri)
                    WEBDAV_SCHEME -> uri.lastPathSegment
                    else -> throw IOException("Expected a document or WebDAV video")
                }
                val preview = snapshot ?: run {
                    cleanupStaleVideoAudioStagingFiles(context.cacheDir)
                    val file = File.createTempFile("video-audio-import-", ".part", context.cacheDir)
                    localPreview = file
                    VideoAudioSnapshot(file, readSourceDigest(uri, file))
                }
                val inspected = inspectSource(uri, preview, filename, forMp3 = false)
                val saved = library.findSavedVideoRevision(uri, preview.digest)
                if (saved == null) inspected else inspected.copy(title = saved.name, savedTrack = saved)
            }
        } catch (error: Exception) {
            localPreview?.delete()
            throw error
        }
    }

    suspend fun importVideo(source: VideoAudioSource, cover: Bitmap?): GeneratedTrack = withContext(Dispatchers.IO) {
        val snapshot = source.snapshot ?: throw IOException("Video preview is unavailable")
        library.storeImportedVideo(
            source.uri, snapshot.digest, snapshot.file, source.filename, source.title, source.durationMs,
            cover?.let(::encodeCover),
        )
    }

    suspend fun inspectSavedVideo(url: String): VideoAudioSource = withContext(Dispatchers.IO) {
        val track = library.findSavedVideo(url) ?: throw FileNotFoundException("Saved video is unavailable")
        val file = File(LocalOfflineRepository.normalizeUrl(track.url))
        inspectSource(Uri.fromFile(file), null, file.name, forMp3 = false).copy(title = track.name, savedTrack = track)
    }

    suspend fun saveVideoCover(url: String, cover: Bitmap): GeneratedTrack = withContext(Dispatchers.IO) {
        library.updateImportedVideoCover(url, encodeCover(cover))
    }

    private suspend fun inspectSource(
        uri: Uri,
        snapshot: VideoAudioSnapshot?,
        filename: String?,
        forMp3: Boolean,
    ): VideoAudioSource {
        val trackDuration = withExtractor({ extractor ->
            if (snapshot == null) extractor.setDataSource(context, uri, null)
            else snapshot.file.inputStream().use { extractor.setDataSource(it.fd) }
        }) { extractor ->
            val formats = (0 until extractor.trackCount).map(extractor::getTrackFormat)
            val videoIndex = formats.indices.firstOrNull { index ->
                formats[index].getString(MediaFormat.KEY_MIME).orEmpty().startsWith("video/") &&
                    (forMp3 || extractor.hasSamples(index))
            } ?: throw VideoAudioException(VideoAudioProblem.NOT_VIDEO)
            val audioIndex = if (forMp3) {
                selectVideoAudioTrack(extractor).index
            } else {
                formats.indices.firstOrNull { index ->
                    formats[index].getString(MediaFormat.KEY_MIME).orEmpty().startsWith("audio/") &&
                        extractor.hasSamples(index)
                } ?: throw VideoAudioException(VideoAudioProblem.NO_AUDIO)
            }
            (formats[videoIndex].durationUs() ?: formats[audioIndex].durationUs() ?: 0L) / 1000L
        }
        val coroutine = currentCoroutineContext()
        var durationMs = trackDuration
        val middleFirst = withRetriever(uri, snapshot) { retriever ->
            durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()?.takeIf { it > 0 } ?: trackDuration
            if (durationMs <= 0L) emptyList() else {
                listOf(durationMs / 2, durationMs / 4, durationMs - durationMs / 4)
                    .map { it.coerceIn(0, durationMs - 1) }
                    .distinct()
                    .mapNotNull { time ->
                        coroutine.ensureActive()
                        readFrame(retriever, time)
                    }
            }
        }.orEmpty()
        return VideoAudioSource(uri, videoTitle(filename), durationMs, middleFirst.sortedBy { it.timeMs },
            middleFirst.maxByOrNull { coverScore(it.bitmap) }, snapshot, filename)
    }

    suspend fun frameAt(source: VideoAudioSource, timeMs: Long): VideoCoverFrame? = withContext(Dispatchers.IO) {
        if (source.durationMs <= 0) return@withContext null
        withRetriever(source.uri, source.snapshot) { readFrame(it, timeMs.coerceIn(0, source.durationMs - 1)) }
    }

    suspend fun readPhoto(uri: Uri): Bitmap = withContext(Dispatchers.IO) {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
            val size = info.size
            val scale = minOf(1.0, COVER_SIZE.toDouble() / maxOf(size.width, size.height))
            decoder.setTargetSize((size.width * scale).roundToInt().coerceAtLeast(1),
                (size.height * scale).roundToInt().coerceAtLeast(1))
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
    }

    suspend fun convert(
        uri: Uri,
        title: String,
        durationMs: Long,
        snapshot: File,
        sourceDigest: ByteArray,
        artwork: ByteArray?,
        staging: File,
        onProgress: (Int) -> Unit,
        onSaving: suspend () -> Unit,
    ): GeneratedTrack = withContext(Dispatchers.IO) {
        try {
            library.findConvertedVideoAudio(uri, sourceDigest)?.let { return@withContext it }
            decodeToMp3(snapshot, title, durationMs, artwork, staging, onProgress)
            currentCoroutineContext().ensureActive()
            onSaving()
            library.storeConvertedVideoAudio(uri, sourceDigest, staging, title)
        } finally {
            staging.delete()
        }
    }

    private suspend fun readSourceDigest(uri: Uri, snapshot: File? = null): ByteArray = coroutineScope {
        if (uri.scheme != ContentResolver.SCHEME_CONTENT) throw IOException("Expected a document video URI")
        val signal = CancellationSignal()
        val openInput = AtomicReference<Closeable>()
        val operation = coroutineContext
        val closeOnCancellation = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                if (!operation.isActive) {
                    withContext(NonCancellable + Dispatchers.IO) {
                        runCatching { openInput.getAndSet(null)?.close() }
                        signal.cancel()
                    }
                }
            }
        }
        try {
            val descriptor = context.contentResolver.openAssetFileDescriptor(uri, "r", signal)
                ?: throw FileNotFoundException("Video document unavailable")
            openInput.set(descriptor)
            ensureActive()
            val source = descriptor.createInputStream()
            if (!openInput.compareAndSet(descriptor, source)) {
                source.close()
                ensureActive()
                throw IOException("Video document closed")
            }
            snapshot?.let(::FileOutputStream).use { output ->
                val digest = MessageDigest.getInstance("SHA-256")
                val buffer = ByteArray(256 * 1024)
                while (true) {
                    ensureActive()
                    val count = source.read(buffer)
                    if (count < 0) break
                    digest.update(buffer, 0, count)
                    output?.write(buffer, 0, count)
                }
                ensureActive()
                output?.fd?.sync()
                digest.digest()
            }
        } catch (error: Exception) {
            ensureActive()
            throw error
        } finally {
            runCatching { openInput.getAndSet(null)?.close() }
            closeOnCancellation.cancel()
        }
    }

    suspend fun export(track: GeneratedTrack, destination: Uri) = withContext(Dispatchers.IO) {
        File(track.url).inputStream().use { input ->
            val output = context.contentResolver.openOutputStream(destination, "w")
                ?: throw IOException("MP3 export destination unavailable")
            output.use { input.copyTo(it) }
        }
    }

    private suspend fun decodeToMp3(
        snapshot: File,
        title: String,
        durationMs: Long,
        artwork: ByteArray?,
        staging: File,
        onProgress: (Int) -> Unit,
    ) {
        val coroutine = currentCoroutineContext()
        withExtractor({ extractor -> snapshot.inputStream().use { extractor.setDataSource(it.fd) } }) { extractor ->
            val selection = selectVideoAudioTrack(extractor)
            val trackIndex = selection.index
            val format = extractor.getTrackFormat(trackIndex)
            val codec = try {
                MediaCodec.createByCodecName(selection.decoderName)
            } catch (_: IOException) {
                throw VideoAudioException(VideoAudioProblem.UNSUPPORTED_AUDIO)
            } catch (_: IllegalArgumentException) {
                throw VideoAudioException(VideoAudioProblem.UNSUPPORTED_AUDIO)
            }
            var started = false
            try {
                format.setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                codec.configure(format, null, null, 0)
                codec.start()
                started = true
                staging.outputStream().buffered().use { output ->
                    var writer: PcmMp3Writer? = null
                    var encodingRate = 0
                    var encodingChannels = 0
                    var inputEnded = false
                    var outputEnded = false
                    var lastProgress = 0
                    var lastCodecActivity = SystemClock.elapsedRealtime()
                    val info = MediaCodec.BufferInfo()
                    try {
                        while (!outputEnded) {
                            coroutine.ensureActive()
                            var queuedInput = false
                            if (!inputEnded) {
                                val index = codec.dequeueInputBuffer(0)
                                if (index >= 0) {
                                    inputEnded = queueAudioInput(codec, extractor, index)
                                    queuedInput = true
                                    lastCodecActivity = SystemClock.elapsedRealtime()
                                }
                            }
                            val bufferIndex = codec.dequeueOutputBuffer(info, if (queuedInput) 0 else CODEC_TIMEOUT_US)
                            if (bufferIndex >= 0) {
                                try {
                                    if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                                        val pcm = codec.getOutputBuffer(bufferIndex)
                                            ?: throw IOException("Decoder output buffer unavailable")
                                        pcm.limit(info.offset + info.size)
                                        pcm.position(info.offset)
                                        pcm.order(ByteOrder.nativeOrder())
                                        val decoded = codec.getOutputFormat(bufferIndex)
                                        val rate = decoded.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                                        val channels = decoded.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                                        val pcmEncoding = if (decoded.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                                            decoded.getInteger(MediaFormat.KEY_PCM_ENCODING)
                                        } else AudioFormat.ENCODING_PCM_16BIT
                                        if (channels !in 1..2 || pcmEncoding != AudioFormat.ENCODING_PCM_16BIT) {
                                            throw VideoAudioException(VideoAudioProblem.UNSUPPORTED_AUDIO)
                                        }
                                        val encoder = writer ?: PcmMp3Writer(rate, channels, title, artwork, output).also {
                                            writer = it
                                            encodingRate = rate
                                            encodingChannels = channels
                                        }
                                        if (rate != encodingRate || channels != encodingChannels) {
                                            throw VideoAudioException(VideoAudioProblem.UNSUPPORTED_AUDIO)
                                        }
                                        encoder.write(pcm) { coroutine.ensureActive() }
                                        if (durationMs > 0L) {
                                            val percent = (info.presentationTimeUs / 10.0 / durationMs)
                                                .toInt().coerceIn(0, 99)
                                            if (percent > lastProgress) {
                                                lastProgress = percent
                                                onProgress(percent)
                                            }
                                        }
                                    }
                                    outputEnded = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                                    lastCodecActivity = SystemClock.elapsedRealtime()
                                } finally {
                                    codec.releaseOutputBuffer(bufferIndex, false)
                                }
                            }
                            if (SystemClock.elapsedRealtime() - lastCodecActivity > CODEC_IDLE_LIMIT_MS) {
                                throw IOException("Video audio decoder timed out")
                            }
                        }
                        val encoder = writer ?: throw IOException("Video audio decoder produced no output")
                        encoder.finish()
                    } finally {
                        writer?.close()
                    }
                }
            } finally {
                if (started) runCatching { codec.stop() }
                codec.release()
            }
        }
    }

    private fun queueAudioInput(codec: MediaCodec, extractor: MediaExtractor, index: Int): Boolean {
        val input = codec.getInputBuffer(index) ?: throw IOException("Decoder input buffer unavailable")
        input.clear()
        val size = extractor.readSampleData(input, 0)
        if (size < 0) {
            codec.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            return true
        }
        codec.queueInputBuffer(index, 0, size, extractor.sampleTime.coerceAtLeast(0), 0)
        extractor.advance()
        return false
    }

    private fun MediaExtractor.hasSamples(index: Int): Boolean {
        selectTrack(index)
        return try {
            // A valid initial sample can have a negative timestamp, such as AAC priming.
            sampleSize > 0L
        } finally {
            unselectTrack(index)
        }
    }

    private inline fun <T> withExtractor(open: (MediaExtractor) -> Unit, block: (MediaExtractor) -> T): T {
        val extractor = MediaExtractor()
        try {
            open(extractor)
            return block(extractor)
        } finally {
            extractor.release()
        }
    }

    private inline fun <T> withRetriever(
        uri: Uri,
        snapshot: VideoAudioSnapshot?,
        block: (MediaMetadataRetriever) -> T,
    ): T? {
        val retriever = MediaMetadataRetriever()
        try {
            try {
                if (snapshot == null) retriever.setDataSource(context, uri)
                else snapshot.file.inputStream().use { retriever.setDataSource(it.fd) }
            } catch (_: RuntimeException) {
                return null
            }
            return block(retriever)
        } finally {
            retriever.release()
        }
    }

    private fun readFrame(retriever: MediaMetadataRetriever, timeMs: Long): VideoCoverFrame? =
        try {
            retriever.getScaledFrameAtTime(timeMs * 1000, MediaMetadataRetriever.OPTION_CLOSEST, COVER_SIZE, COVER_SIZE)
                ?.let { VideoCoverFrame(timeMs, it) }
        } catch (_: RuntimeException) {
            null
        }

    private fun readDocumentName(uri: Uri): String? =
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }

    private fun videoTitle(name: String?): String =
        name.orEmpty().substringBeforeLast('.').filterNot(Char::isISOControl).trim().take(120)
            .ifBlank { AppLocaleManager.wrap(context).getString(R.string.video_audio_default_title) }

    private fun MediaFormat.durationUs(): Long? =
        if (containsKey(MediaFormat.KEY_DURATION)) getLong(MediaFormat.KEY_DURATION).takeIf { it > 0L } else null

    internal fun encodeCover(bitmap: Bitmap): ByteArray {
        val output = ByteArrayOutputStream()
        for (quality in intArrayOf(87, 70, 50)) {
            output.reset()
            if (bitmap.compress(Bitmap.CompressFormat.JPEG, quality, output) && output.size() <= MAX_ART_BYTES) {
                return output.toByteArray()
            }
        }
        throw IOException("Could not encode selected cover")
    }

    private fun coverScore(bitmap: Bitmap): Int {
        var sum = 0
        var dark = 0
        var min = 255
        var max = 0
        for (y in 1..8) for (x in 1..8) {
            val pixel = bitmap.getPixel(x * bitmap.width / 9, y * bitmap.height / 9)
            val brightness = ((pixel shr 16 and 255) * 3 + (pixel shr 8 and 255) * 6 + (pixel and 255)) / 10
            sum += brightness
            min = minOf(min, brightness)
            max = maxOf(max, brightness)
            if (brightness < 24) dark++
        }
        return minOf(sum / 64, 84) + (max - min) / 3 - dark * 2
    }

    private companion object {
        const val COVER_SIZE = 512
        const val MAX_ART_BYTES = 128 * 1024
        const val CODEC_TIMEOUT_US = 10_000L
        const val CODEC_IDLE_LIMIT_MS = 20_000L
    }
}
private const val VIDEO_AUDIO_STAGING_MAX_AGE_MS = 24 * 60 * 60 * 1000L

internal fun cleanupStaleVideoAudioStagingFiles(cacheDir: File, nowMillis: Long = System.currentTimeMillis()): Int {
    val cutoff = nowMillis - VIDEO_AUDIO_STAGING_MAX_AGE_MS
    return cacheDir.listFiles().orEmpty()
        .filter { it.name.startsWith("video-audio-") && it.name.endsWith(".part") && it.lastModified() < cutoff }
        .count(File::delete)
}
