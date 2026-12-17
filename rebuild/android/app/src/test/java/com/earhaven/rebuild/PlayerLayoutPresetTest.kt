package com.earhaven.rebuild

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerLayoutPresetTest {
    @Test fun savedValueRoundTripsAndUnknownValuesFallBack() {
        assertEquals(3, PlayerLayoutPreset.entries.map { it.stored }.distinct().size)
        for (preset in PlayerLayoutPreset.entries) assertEquals(preset, PlayerLayoutPreset.fromStored(preset.stored))
        for (invalid in listOf(null, 1, "newer-layout", "Compact")) {
            assertEquals(PlayerLayoutPreset.Immersive, PlayerLayoutPreset.fromStored(invalid))
        }
    }

    @Test fun previewAndResetStayTemporaryUntilExplicitApply() {
        val saved = PlayerLayoutSelection(PlayerLayoutPreset.Compact)
        val draft = saved.preview(PlayerLayoutPreset.LyricsFirst)
        assertEquals(PlayerLayoutPreset.Compact, draft.saved)
        assertEquals(PlayerLayoutPreset.LyricsFirst, draft.visible)
        assertEquals(saved, draft.cancel())
        val applied = draft.apply()
        assertEquals(PlayerLayoutPreset.LyricsFirst, applied.saved)
        assertNull(applied.draft)
        val reset = applied.preview(PlayerLayoutPreset.Default)
        assertEquals(applied, reset.cancel())
        assertEquals(PlayerLayoutSelection(), reset.apply())
    }

    @Test fun wideRequiresUsableSpaceReadingDirectionAndTypeSize() {
        assertTrue(usePlayerLayoutColumns(840f, 500f, 1.35f, true))
        assertFalse(usePlayerLayoutColumns(839f, 500f, 1f, true))
        assertFalse(usePlayerLayoutColumns(900f, 499f, 1f, true))
        assertFalse(usePlayerLayoutColumns(900f, 900f, 2f, true))
        assertFalse(usePlayerLayoutColumns(900f, 900f, 1f, false))
        assertFalse(usePlayerLayoutColumns(Float.POSITIVE_INFINITY, 900f, 1f, true))
        assertFalse(usePlayerLayoutColumns(900f, 900f, Float.NaN, true))
    }

    @Test fun allVideoPresetsKeepANonzeroBoundedFrame() {
        val wide = PlayerLayoutPreset.entries.map { videoLayoutHeight(it, 1_000f) }
        assertEquals(3, wide.toSet().size)
        assertTrue(wide[0] > wide[2] && wide[2] > wide[1])
        for (height in listOf(-1f, 50f, 400f, Float.POSITIVE_INFINITY, Float.NaN, 10_000f)) {
            assertTrue(PlayerLayoutPreset.entries.all { videoLayoutHeight(it, height) in 128f..1_400f })
        }
    }

    @Test fun watchColumnsFollowSafeWindowAndTypeSize() {
        assertTrue(useVideoLayoutColumns(600f, 310f, 1f))
        assertTrue(useVideoLayoutColumns(920f, 650f, 1.35f))
        for ((width, height, scale) in listOf(Triple(320f, 640f, 1f), Triple(360f, 690f, 2f),
            Triple(599f, 310f, 1f), Triple(600f, 960f, 1f), Triple(840f, 850f, 1f),
            Triple(1280f, 720f, 2f), Triple(Float.NaN, 800f, 1f), Triple(800f, 0f, 1f))) {
            assertFalse(useVideoLayoutColumns(width, height, scale))
        }
    }

    @Test fun videoFrameLetterboxesBothOrientationsWithoutClipping() {
        assertEquals(510 to 287, fittedVideoSize(16f / 9f, 510, 600))
        assertEquals(352 to 198, fittedVideoSize(16f / 9f, 530, 198))
        assertEquals(158 to 280, fittedVideoSize(9f / 16f, 296, 280))
        assertEquals(287 to 287, fittedVideoSize(1f, 510, 287))
        assertEquals(510 to 287, fittedVideoSize(Float.NaN, 510, 600))
        assertEquals(510 to 287, fittedVideoSize(null, 510, 600))
        for (ratio in listOf(.05f, .42f, 9f / 16f, 1f, 4f / 3f, 16f / 9f, 2.4f, 20f)) {
            for (width in listOf(248, 294, 334, 510, 820)) for (height in listOf(104, 180, 287, 440, 650)) {
                val (w, h) = fittedVideoSize(ratio, width, height)
                assertTrue(w in 1..width && h in 1..height)
                assertTrue(w == width || h == height)
                assertTrue(kotlin.math.abs(w - h * ratio) <= .51f * maxOf(1f, ratio))
            }
        }
    }

    @Test fun lyricsExcerptDoesNotExposeFutureCuesOrPlainTextBeyondThreeLines() {
        val lrc = LocalLyrics.Timed(listOf(
            LocalLyricCue(1_000, "First", 0), LocalLyricCue(1_000, "Another language", 1),
            LocalLyricCue(2_000, "", 2), LocalLyricCue(3_000, "Next", 3),
        ))
        assertEquals(emptyList<String>(), playerLyricExcerpt(lrc, 900))
        assertEquals(listOf("First", "Another language"), playerLyricExcerpt(lrc, 1_700))
        assertEquals(emptyList<String>(), playerLyricExcerpt(lrc, 2_500))
        assertEquals(listOf("Next"), playerLyricExcerpt(lrc, 3_000))
        assertEquals(listOf("A", "B", "C"), playerLyricExcerpt(LocalLyrics.Plain(listOf("", "A", "B", "C", "D")), 120))
        assertEquals(emptyList<String>(), playerLyricExcerpt(null, 120))
    }
}
