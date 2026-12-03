package com.lastwave.app.data.videoimport

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.MpegAudioUtil
import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin

@OptIn(UnstableApi::class)
class PcmMp3WriterTest {
    @Test
    fun `contains a Unicode title and MPEG frames readable by Media3`() {
        for (channels in 1..2) {
            val sampleRate = if (channels == 1) 22_050 else 44_100
            val pcm = ByteBuffer.allocate(sampleRate * channels * 2).order(ByteOrder.nativeOrder())
            for (sampleIndex in 0 until sampleRate) {
                val value = (sin(sampleIndex * 440.0 * 2 * PI / sampleRate) * 9_000).toInt().toShort()
                repeat(channels) { pcm.putShort(value) }
            }
            pcm.flip()
            val output = ByteArrayOutputStream()
            val title = "静听合成音频"
            PcmMp3Writer(sampleRate, channels, title, null, output).use { writer ->
                writer.write(pcm) {}
                writer.finish()
            }

            val mp3 = output.toByteArray()
            assertThat(String(mp3, 0, 3, Charsets.US_ASCII)).isEqualTo("ID3")
            val tagsSize = mp3.slice(6..9).fold(0) { size, byte -> (size shl 7) + (byte.toInt() and 127) }
            val headerEnd = 10 + tagsSize
            val tags = mp3.copyOfRange(10, headerEnd)
            assertThat(tags.toList().windowed(title.length * 2).contains(title.toByteArray(Charsets.UTF_16BE).toList())).isTrue()
            var offset = headerEnd
            var frames = 0
            while (offset <= mp3.size - 4) {
                val header = MpegAudioUtil.Header()
                assertThat(header.setForHeaderData(ByteBuffer.wrap(mp3, offset, 4).int)).isTrue()
                assertThat(header.channels).isEqualTo(channels)
                frames++
                offset += header.frameSize
            }
            assertThat(frames).isGreaterThan(20)
            assertThat(offset).isEqualTo(mp3.size)
        }
    }

    @Test
    fun `cannot finish an MP3 that only contains metadata`() {
        PcmMp3Writer(44_100, 1, "Empty", null, ByteArrayOutputStream()).use { writer ->
            assertThrows(IOException::class.java) { writer.finish() }
        }
    }
}
