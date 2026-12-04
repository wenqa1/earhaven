package com.lastwave.app.data.videoimport

import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import com.google.common.truth.Truth.assertThat
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkConstructor
import io.mockk.unmockkConstructor
import io.mockk.verify
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE, application = android.app.Application::class)
class VideoAudioDecoderTest {
    @Test
    fun leavesAPlayableStereoTrackSelectedAfterSkippingSurroundAndUnreadableTracks() {
        val extractor = mockk<MediaExtractor>(relaxed = true)
        val formats = listOf(6, 2, 2, 2).map { channels ->
            MediaFormat.createAudioFormat("audio/mp4a-latm", 44_100, channels)
        }
        var selected: Int? = null
        every { extractor.trackCount } returns formats.size
        every { extractor.getTrackFormat(any()) } answers { formats[firstArg()] }
        every { extractor.selectTrack(any()) } answers { selected = firstArg() }
        every { extractor.selectTrack(1) } throws IllegalArgumentException("Unreadable audio track")
        every { extractor.unselectTrack(any()) } answers { selected = null }
        every { extractor.sampleTime } returns -23_220L
        every { extractor.sampleSize } answers { if (selected == 2) -1L else 128L }

        mockkConstructor(MediaCodecList::class)
        try {
            every { anyConstructed<MediaCodecList>().findDecoderForFormat(any()) } returns "test.aac"
            assertThat(selectVideoAudioTrack(extractor)).isEqualTo(AudioTrackSelection(3, "test.aac"))
            assertThat(selected).isEqualTo(3)
            verify(exactly = 0) { extractor.selectTrack(0) }
            verify(exactly = 1) { extractor.unselectTrack(2) }
        } finally {
            unmockkConstructor(MediaCodecList::class)
        }
    }
}
