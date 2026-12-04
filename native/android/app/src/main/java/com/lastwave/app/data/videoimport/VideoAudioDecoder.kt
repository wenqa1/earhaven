package com.lastwave.app.data.videoimport

import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat

internal data class AudioTrackSelection(val index: Int, val decoderName: String)

/** Leaves the chosen track selected, with its first sample ready for decoding. */
internal fun selectVideoAudioTrack(extractor: MediaExtractor): AudioTrackSelection {
    val audioTracks = (0 until extractor.trackCount).filter { index ->
        extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME).orEmpty().startsWith("audio/")
    }
    if (audioTracks.isEmpty()) throw VideoAudioException(VideoAudioProblem.NO_AUDIO)

    val codecs = MediaCodecList(MediaCodecList.REGULAR_CODECS)
    for (index in audioTracks) {
        val format = extractor.getTrackFormat(index)
        if (format.containsKey(MediaFormat.KEY_CHANNEL_COUNT) &&
            format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) !in 1..2
        ) continue
        val decoder = runCatching { codecs.findDecoderForFormat(format) }.getOrNull() ?: continue
        try {
            extractor.selectTrack(index)
        } catch (_: RuntimeException) {
            continue
        }
        val hasSample = try {
            extractor.sampleSize > 0
        } catch (_: RuntimeException) {
            false
        }
        if (hasSample) return AudioTrackSelection(index, decoder)
        extractor.unselectTrack(index)
    }
    throw VideoAudioException(VideoAudioProblem.UNSUPPORTED_AUDIO)
}
