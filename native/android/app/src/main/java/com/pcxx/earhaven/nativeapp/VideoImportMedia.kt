package com.pcxx.earhaven.nativeapp

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.os.Build
import com.arthenica.ffmpegkit.FFmpegKitConfig
import com.arthenica.ffmpegkit.FFmpegSession
import com.arthenica.ffmpegkit.FFprobeSession
import com.arthenica.ffmpegkit.LogRedirectionStrategy
import com.arthenica.ffmpegkit.ReturnCode
import com.arthenica.ffmpegkit.Session
import com.arthenica.ffmpegkit.SessionState
import com.pcxx.earhaven.nativeapp.domain.ImportOutcome
import com.pcxx.earhaven.nativeapp.domain.ImportStage
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

// Import self-contained video files. Playlist and image-sequence demuxers can open other paths.
private const val VideoDemuxers = "mov,matroska,avi,flv,mpeg,mpegts,ogg,asf,mxf"

internal fun prepareVideoMedia(
    files: VideoImportFiles,
    cancelled: () -> Boolean,
    onProgress: (ImportStage, Double) -> Unit,
): PreparedVideoImport {
    val durationMs = readVideoDuration(files.source).takeIf { it > 0 }
        ?: probeVideo(files.source, cancelled).durationMs
    checkImportCancelled(cancelled)
    if (!files.audio.isFile) {
        onProgress(ImportStage.EXTRACTING, 0.20)
        extractVideoAudio(files, durationMs, cancelled) {
            onProgress(ImportStage.EXTRACTING, 0.20 + 0.55 * it)
        }
    }
    onProgress(ImportStage.COVERING, 0.80)
    return prepareVideoCovers(files, durationMs, cancelled) {
        onProgress(ImportStage.COVERING, 0.80 + 0.16 * it)
    }
}

private fun readVideoDuration(source: File): Long {
    val retriever = MediaMetadataRetriever()
    return try {
        source.inputStream().use { retriever.setDataSource(it.fd) }
        retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
            ?.coerceIn(0, Long.MAX_VALUE / 1000) ?: 0L
    } catch (_: IOException) {
        0L
    } catch (_: RuntimeException) {
        0L
    } finally {
        retriever.release()
    }
}

private fun extractVideoAudio(
    files: VideoImportFiles,
    durationMs: Long,
    cancelled: () -> Boolean,
    onProgress: (Double) -> Unit,
) {
    val temporary = File(files.directory, "audio.part")
    var reported = 0.0
    val reportTime: (Double) -> Unit = { timeMs ->
        if (durationMs > 0) {
            val fraction = (timeMs / durationMs).coerceIn(0.0, 1.0)
            if (fraction >= reported + 0.05) {
                reported = fraction
                onProgress(fraction)
            }
        }
    }
    try {
        if (!copyFirstAacTrack(files.source, temporary, cancelled, reportTime)) {
            if (!probeVideo(files.source, cancelled).hasAudio) throw VideoImportException(ImportOutcome.NoAudio)
            transcodeAudio(files.source, temporary, cancelled, reportTime)
        }
        checkImportCancelled(cancelled)
        if (temporary.length() == 0L) throw VideoImportException(ImportOutcome.TranscodeFailed)
        FileOutputStream(temporary, true).use { it.fd.sync() }
        temporary.moveImportFileTo(files.audio)
    } finally {
        temporary.delete()
    }
}

private fun copyFirstAacTrack(
    source: File,
    destination: File,
    cancelled: () -> Boolean,
    onProgress: (Double) -> Unit,
): Boolean {
    val extractor = MediaExtractor()
    return try {
        source.inputStream().use { extractor.setDataSource(it.fd) }
        val track = (0 until extractor.trackCount).firstOrNull { index ->
            extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
        } ?: return false
        val format = extractor.getTrackFormat(track)
        if (format.getString(MediaFormat.KEY_MIME) != MediaFormat.MIMETYPE_AUDIO_AAC) return false
        extractor.selectTrack(track)
        val capacity = if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
            format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE).coerceIn(64 * 1024, 1024 * 1024)
        } else {
            64 * 1024
        }
        val muxer = MediaMuxer(destination.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        try {
            val outputTrack = muxer.addTrack(format)
            muxer.start()
            val buffer = ByteBuffer.allocateDirect(capacity)
            val info = MediaCodec.BufferInfo()
            val firstTimeUs = extractor.sampleTime
            if (firstTimeUs < 0) return false
            // On API 26, advance() can succeed when it discards the final sample.
            // The next sample time is the reliable end-of-stream signal.
            while (true) {
                checkImportCancelled(cancelled)
                val sampleTimeUs = extractor.sampleTime
                if (sampleTimeUs < 0) break
                buffer.clear()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && extractor.sampleSize > buffer.capacity()) {
                    return false
                }
                val size = extractor.readSampleData(buffer, 0)
                if (size <= 0 || size > buffer.capacity()) return false
                val sampleFlags = extractor.sampleFlags
                if (sampleFlags and MediaExtractor.SAMPLE_FLAG_ENCRYPTED != 0) return false
                val bufferFlags = if (sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) {
                    MediaCodec.BUFFER_FLAG_KEY_FRAME
                } else {
                    0
                }
                val timeUs = sampleTimeUs - firstTimeUs
                info.set(0, size, timeUs, bufferFlags)
                muxer.writeSampleData(outputTrack, buffer, info)
                onProgress(timeUs / 1000.0)
                if (!extractor.advance()) break
            }
            muxer.stop()
        } finally {
            muxer.release()
        }
        true
    } catch (cancelledException: InterruptedIOException) {
        throw cancelledException
    } catch (_: IOException) {
        false
    } catch (_: RuntimeException) {
        false
    } finally {
        extractor.release()
    }
}

private data class VideoProbe(val hasAudio: Boolean, val durationMs: Long)

private fun probeVideo(source: File, cancelled: () -> Boolean): VideoProbe {
    val complete = CountDownLatch(1)
    val session = FFprobeSession.create(
        arrayOf(
            "-v", "quiet", "-protocol_whitelist", "file", "-format_whitelist", VideoDemuxers,
            "-select_streams", "a", "-show_entries", "stream=index:format=duration", "-of", "json", source.absolutePath,
        ),
        { complete.countDown() },
        null,
        LogRedirectionStrategy.NEVER_PRINT_LOGS,
    )
    checkImportCancelled(cancelled)
    FFmpegKitConfig.asyncFFprobeExecute(session)
    awaitMediaSession(session, complete, cancelled)
    if (!ReturnCode.isSuccess(session.returnCode)) throw VideoImportException(ImportOutcome.TranscodeFailed)
    val report = try {
        JSONObject(session.getAllLogsAsString(1000))
    } catch (_: JSONException) {
        throw VideoImportException(ImportOutcome.TranscodeFailed)
    }
    val seconds = report.optJSONObject("format")?.optDouble("duration") ?: 0.0
    val duration = if (seconds.isFinite() && seconds > 0) (seconds * 1000).toLong() else 0L
    return VideoProbe(report.optJSONArray("streams")?.length()?.let { it > 0 } == true, duration)
}

private fun transcodeAudio(
    source: File,
    destination: File,
    cancelled: () -> Boolean,
    onProgress: (Double) -> Unit,
) {
    val complete = CountDownLatch(1)
    val session = FFmpegSession.create(
        arrayOf(
            "-hide_banner", "-loglevel", "error", "-nostdin", "-xerror", "-y",
            "-protocol_whitelist", "file", "-format_whitelist", VideoDemuxers,
            "-i", source.absolutePath, "-map", "0:a:0", "-vn", "-map_metadata", "-1",
            "-c:a", "aac", "-b:a", "128k", "-f", "ipod", destination.absolutePath,
        ),
        { complete.countDown() },
        null,
        null,
        LogRedirectionStrategy.NEVER_PRINT_LOGS,
    )
    checkImportCancelled(cancelled)
    FFmpegKitConfig.asyncFFmpegExecute(session)
    // Read statistics after the app's wait, using the worker thread for progress writes.
    awaitMediaSession(session, complete, cancelled) {
        session.lastReceivedStatistics?.time?.let(onProgress)
    }
    if (!ReturnCode.isSuccess(session.returnCode)) throw VideoImportException(ImportOutcome.TranscodeFailed)
}

internal fun extractVideoCoverWithFFmpeg(
    source: File,
    positionMs: Long,
    destination: File,
    cancelled: () -> Boolean,
): Boolean {
    val temporary = File(destination.parentFile, "${destination.name}.part")
    val complete = CountDownLatch(1)
    val seconds = "${positionMs / 1000}.${(positionMs % 1000).toString().padStart(3, '0')}"
    val session = FFmpegSession.create(
        arrayOf(
            "-hide_banner", "-loglevel", "error", "-nostdin", "-y", "-ss", seconds,
            "-protocol_whitelist", "file", "-format_whitelist", VideoDemuxers,
            "-i", source.absolutePath, "-map", "0:V:0", "-frames:v", "1", "-an", "-sn",
            "-vf", "scale=640:640:force_original_aspect_ratio=decrease", "-threads", "1",
            "-c:v", "mjpeg", "-f", "image2", "-update", "1", temporary.absolutePath,
        ),
        { complete.countDown() },
        null,
        null,
        LogRedirectionStrategy.NEVER_PRINT_LOGS,
    )
    try {
        checkImportCancelled(cancelled)
        FFmpegKitConfig.asyncFFmpegExecute(session)
        awaitMediaSession(session, complete, cancelled)
        if (!ReturnCode.isSuccess(session.returnCode) || temporary.length() == 0L) return false
        FileOutputStream(temporary, true).use { it.fd.sync() }
        temporary.moveImportFileTo(destination)
        return true
    } finally {
        temporary.delete()
    }
}

private fun awaitMediaSession(
    session: Session,
    complete: CountDownLatch,
    cancelled: () -> Boolean,
    onUpdate: () -> Unit = {},
) {
    var stopped = false
    var interrupted = false
    var updateFailure: Exception? = null
    try {
        while (true) {
            stopped = stopped || cancelled()
            if (stopped && session.state == SessionState.RUNNING) session.cancel()
            try {
                if (complete.await(100, TimeUnit.MILLISECONDS)) break
            } catch (_: InterruptedException) {
                interrupted = true
                stopped = true
            }
            if (!stopped) {
                try {
                    onUpdate()
                } catch (error: Exception) {
                    updateFailure = error
                    stopped = true
                }
            }
        }
    } finally {
        if (interrupted) Thread.currentThread().interrupt()
    }
    updateFailure?.let { throw it }
    if (stopped) throw InterruptedIOException("Import cancelled")
    checkImportCancelled(cancelled)
}
