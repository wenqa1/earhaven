package com.lastwave.app.data.videoimport

import de.sciss.jump3r.mp3.BitStream
import de.sciss.jump3r.mp3.GainAnalysis
import de.sciss.jump3r.mp3.ID3Tag
import de.sciss.jump3r.mp3.Lame
import de.sciss.jump3r.mp3.MPEGMode
import de.sciss.jump3r.mp3.Presets
import de.sciss.jump3r.mp3.Quantize
import de.sciss.jump3r.mp3.QuantizePVT
import de.sciss.jump3r.mp3.Reservoir
import de.sciss.jump3r.mp3.Takehiro
import de.sciss.jump3r.mp3.VBRTag
import de.sciss.jump3r.mp3.Version
import de.sciss.jump3r.mpg.Common
import de.sciss.jump3r.mpg.Interface
import de.sciss.jump3r.mpg.MPGLib
import java.io.Closeable
import java.io.IOException
import java.io.OutputStream
import java.nio.ByteBuffer

/** Streams native-endian PCM from MediaCodec without Java Sound or a whole-file PCM buffer. */
internal class PcmMp3Writer(
    sampleRate: Int,
    private val channels: Int,
    title: String,
    artwork: ByteArray?,
    private val output: OutputStream,
) : Closeable {
    private val lame = Lame()
    private val tags = ID3Tag()
    private val flags = lame.lame_init()
    private val left = IntArray(FRAMES_PER_BLOCK)
    private val right = IntArray(FRAMES_PER_BLOCK)
    // LAME requires at least 1.25 * frames + 7200 bytes.
    private val encoded = ByteArray(13_000)
    private var hasSamples = false

    init {
        try {
            require(channels in 1..2 && sampleRate > 0)
            connectEncoderModules()
            flags.num_channels = channels
            flags.in_samplerate = sampleRate
            flags.mode = if (channels == 1) MPEGMode.MONO else MPEGMode.JOINT_STEREO
            flags.brate = if (sampleRate < 32_000) 96 else if (channels == 1) 128 else 192
            flags.quality = 3
            flags.bWriteVbrTag = false
            flags.write_id3tag_automatic = false
            tags.id3tag_init(flags)
            checkEncoded(lame.lame_init_params(flags))
            writeTags(title, artwork)
        } catch (error: Exception) {
            lame.lame_close(flags)
            throw error
        }
    }

    fun write(pcm: ByteBuffer, checkCancelled: () -> Unit) {
        val bytesPerFrame = channels * Short.SIZE_BYTES
        require(pcm.remaining() % bytesPerFrame == 0) { "Incomplete PCM frame" }
        while (pcm.hasRemaining()) {
            checkCancelled()
            val frames = minOf(FRAMES_PER_BLOCK, pcm.remaining() / bytesPerFrame)
            for (index in 0 until frames) {
                left[index] = pcm.short.toInt() shl 16
                if (channels == 2) right[index] = pcm.short.toInt() shl 16
            }
            val count = checkEncoded(lame.lame_encode_buffer_int(flags, left, right, frames, encoded, 0, encoded.size))
            output.write(encoded, 0, count)
            hasSamples = true
        }
    }

    fun finish() {
        if (!hasSamples) throw IOException("Audio track produced no PCM")
        val count = checkEncoded(lame.lame_encode_flush(flags, encoded, 0, encoded.size))
        output.write(encoded, 0, count)
    }

    override fun close() {
        lame.lame_close(flags)
    }

    private fun writeTags(title: String, artwork: ByteArray?) {
        tags.id3tag_v2_only(flags)
        checkEncoded(tags.id3tag_set_textinfo_ucs2(flags, "TIT2", "\uFEFF$title"))
        if (artwork != null && !tags.id3tag_set_albumart(flags, artwork, artwork.size)) {
            throw IOException("MP3 encoder rejected the artwork")
        }
        val size = checkEncoded(tags.lame_get_id3v2_tag(flags, ByteArray(0), 0))
        val buffer = ByteArray(size)
        val written = checkEncoded(tags.lame_get_id3v2_tag(flags, buffer, size))
        if (written != size) throw IOException("Incomplete MP3 tags")
        output.write(buffer)
    }

    private fun connectEncoderModules() {
        val gain = GainAnalysis()
        val bits = BitStream()
        val presets = Presets()
        val quantization = Quantize()
        val privateQuantization = QuantizePVT()
        val vbr = VBRTag()
        val version = Version()
        val reservoir = Reservoir()
        val takehiro = Takehiro()
        val mpg = MPGLib()
        val mpgInterface = Interface()
        val mpgCommon = Common()

        lame.setModules(gain, bits, presets, privateQuantization, quantization, vbr, version, tags, mpg)
        bits.setModules(gain, mpg, version, vbr)
        tags.setModules(bits, version)
        presets.setModules(lame)
        quantization.setModules(bits, reservoir, privateQuantization, takehiro)
        privateQuantization.setModules(takehiro, reservoir, lame.enc.psy)
        reservoir.setModules(bits)
        takehiro.setModules(privateQuantization)
        vbr.setModules(lame, bits, version)
        mpg.setModules(mpgInterface, mpgCommon)
        mpgInterface.setModules(vbr, mpgCommon)
    }

    private fun checkEncoded(result: Int): Int {
        if (result < 0) throw IOException("MP3 encoder failed ($result)")
        return result
    }

    private companion object {
        const val FRAMES_PER_BLOCK = 4096
    }
}
