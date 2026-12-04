package com.lastwave.app.data.videoimport

import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat

internal data class AudioTrackSelection(val index: Int, val decoderName: String)

internal fun selectVideoAudioTrack(extractor: MediaExtractor): AudioTrackSelection {
    val audioTracks = (0 until extractor.trackCount).filter { index ->
        extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME).orEmpty().startsWith("audio/")
    }
    if (audioTracks.isEmpty()) throw VideoAudioException(VideoAudioProblem.NO_AUDIO)

    val codecs = MediaCodecList(MediaCodecList.REGULAR_CODECS)
    return audioTracks.firstNotNullOfOrNull { index ->
        runCatching { codecs.findDecoderForFormat(extractor.getTrackFormat(index)) }
            .getOrNull()?.let { name -> AudioTrackSelection(index, name) }
    } ?: throw VideoAudioException(VideoAudioProblem.UNSUPPORTED_AUDIO)
}
