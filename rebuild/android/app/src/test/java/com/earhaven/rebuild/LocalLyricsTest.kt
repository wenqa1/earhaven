package com.earhaven.rebuild

import java.io.ByteArrayInputStream
import java.io.IOException
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test

class LocalLyricsTest {
    private fun parse(s: String) = parseLocalLyrics(s.encodeToByteArray())
    private fun ready(s: String) = parse(s) as LocalLyricParse.Ready

    @Test fun strictUtf8AndBomUtf16NormalizeIdenticallyAndReparse() {
        val input = "[00:01.00]夜航👩‍🎤\r\n[00:02.00]Second\r"
        val expected = ready(input)
        val encodings = listOf(
            byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + input.encodeToByteArray(),
            byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + input.toByteArray(Charsets.UTF_16LE),
            byteArrayOf(0xFE.toByte(), 0xFF.toByte()) + input.toByteArray(Charsets.UTF_16BE),
        )
        encodings.forEach { assertEquals(expected, parseLocalLyrics(it)) }
        assertEquals("[00:01.00]夜航👩‍🎤\n[00:02.00]Second\n", expected.normalizedText)
        assertEquals(expected, parse(expected.normalizedText))
    }

    @Test fun timingOffsetsAndEqualGroupsRemainStableAcrossSeeks() {
        val source = "[offset:+400]\n[0:02.5][00:00.100][0:02.5]迟到\n[00:02.500]译文\n" +
            "[00:01.001]先\n[00:01.000]\n[offset:-500]\n[offset:+999999]"
        val cues = (ready(source).lyrics as LocalLyrics.Timed).cues
        assertEquals(listOf(0L, 500L, 501L, 2_000L, 2_000L), cues.map { it.timeMs })
        assertEquals(listOf("迟到", "", "先", "迟到", "译文"), cues.map { it.text })
        assertEquals(3..4, activeLyricRange(cues, 2_000L))
        assertEquals(1..1, activeLyricRange(cues, 500L))
        assertEquals(0..0, activeLyricRange(cues, 100L))
        assertNull(activeLyricRange(cues, -1L))
    }

    @Test fun ordinaryPunctuationAndLiteralMarkupRemainPlain() {
        val input = "[ti:title]\n[00:73.4]malformed\n\n[Chorus]\n\n<Text> https://example.invalid"
        val result = ready(input).lyrics as LocalLyrics.Plain
        assertEquals(listOf("[Chorus]", "", "<Text> https://example.invalid"), result.lines)
        assertEquals(LocalLyricParse.Rejected(LocalLyricError.Empty), parse("[00:99.0]not a cue"))
        val parsed = (ready("[000:03]one\n[1:00.05]two\n[2:00.005]three").lyrics as LocalLyrics.Timed).cues
        assertEquals(listOf(3_000L, 60_050L, 120_005L), parsed.map { it.timeMs })
    }

    @Test fun malformedBomUnsafeControlsOrBinaryFailWithoutGuessingEncoding() {
        assertEquals(LocalLyricParse.Rejected(LocalLyricError.InvalidEncoding), parseLocalLyrics(byteArrayOf(0xC3.toByte(), 0x28)))
        assertEquals(LocalLyricParse.Rejected(LocalLyricError.InvalidEncoding), parseLocalLyrics(byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0x21)))
        assertEquals(LocalLyricParse.Rejected(LocalLyricError.InvalidText), parse("abc\u0000def"))
        assertEquals(LocalLyricParse.Rejected(LocalLyricError.InvalidText), parse("歌\u202E"))
    }

    @Test fun bytesRowsScalarsAndCueFanoutAreBounded() {
        val large = LocalLyricParse.Rejected(LocalLyricError.TooLarge)
        assertEquals(large, parseLocalLyrics(ByteArray(MAX_LYRIC_BYTES + 1)))
        assertEquals(large, parse("x\n".repeat(MAX_LYRIC_LINES + 1)))
        assertEquals(large, parse("夜".repeat(MAX_LYRIC_LINE_POINTS + 1)))
        assertTrue(parse("🎧".repeat(MAX_LYRIC_LINE_POINTS)) is LocalLyricParse.Ready)
        assertEquals(large, parse("[00:01]".repeat(MAX_LYRIC_STAMPS_PER_LINE + 1) + "song"))
        val row = (0 until MAX_LYRIC_STAMPS_PER_LINE).joinToString("") { "[00:${it.toString().padStart(2, '0')}]" } + "song\n"
        assertEquals(large, parse(row.repeat(MAX_LYRIC_CUES / MAX_LYRIC_STAMPS_PER_LINE + 1)))
        assertThrows(IOException::class.java) { readBoundedLyrics(ByteArrayInputStream(ByteArray(MAX_LYRIC_BYTES + 1))) }
    }

    @Test fun privateReplacementIsByOpaqueIdAndKeepsTheOriginal() {
        val root = Files.createTempDirectory("lyrics-regression").toFile()
        try {
            val source = root.resolve("sample.lrc").apply { writeText("[00:01]sample") }
            val original = source.readBytes()
            val a = LocalTrackId.create()
            val b = LocalTrackId.create()
            val store = LocalLyricsStore(root.resolve("private"))
            assertNull(store.read(a))
            store.write(a, original)
            store.write(a, "better lines".encodeToByteArray())
            assertNull(store.read(b))
            assertThrows(IllegalArgumentException::class.java) { store.write(a, ByteArray(MAX_LYRIC_BYTES + 1)) }
            assertArrayEquals("better lines".encodeToByteArray(), store.read(a))
            store.remove(a)
            assertNull(store.read(a))
            assertArrayEquals(original, source.readBytes())
        } finally {
            root.deleteRecursively()
        }
    }
}
