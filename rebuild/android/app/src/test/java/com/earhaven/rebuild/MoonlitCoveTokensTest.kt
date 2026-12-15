package com.earhaven.rebuild

import org.junit.Assert.*
import org.junit.Test

class MoonlitCoveTokensTest {
    @Test fun exactPinnedLightAndDarkTokens() {
        assertEquals(MoonlitColors(0xF1F7F7, 0x102D37, 0x176570, 0xFFFFFF), MoonlitCove.colors(false, false))
        assertEquals(MoonlitColors(0x0C202A, 0xEBF7F7, 0x80D5D4, 0x082B32), MoonlitCove.colors(true, false))
        for (dark in listOf(false, true)) assertTrue(MoonlitCove.colors(dark, false).isReadable())
    }

    @Test fun highContrastPreservesCanvasAndTextAndStrengthensAccents() {
        for (dark in listOf(false, true)) {
            val current = MoonlitCove.colors(dark, false)
            val high = MoonlitCove.colors(dark, true)
            assertEquals(current.background, high.background)
            assertEquals(current.foreground, high.foreground)
            assertEquals(current.foreground, high.accent)
            assertEquals(current.background, high.onAccent)
            assertTrue(high.isReadable(7.0))
            assertTrue(sRgbContrast(high.accent, high.background) > sRgbContrast(current.accent, current.background))
        }
    }

    @Test fun validatorRejectsTransparentOrIllegibleColors() {
        val pinned = MoonlitCove.colors(false, false)
        assertFalse(pinned.copy(accent = 0x01000000).isReadable())
        assertFalse(pinned.copy(accent = -1).isReadable())
        assertFalse(pinned.copy(foreground = pinned.background).isReadable())
        assertFalse(pinned.copy(onAccent = pinned.accent).isReadable())
    }

    @Test fun storedThemeRequiresExactOptInAndUnknownValuesFallback() {
        assertTrue(MoonlitCove.isApplied(MOONLIT_COVE_ID))
        for (value in listOf(null, false, "moonlit-cove-v2", "Moonlit Cove", "theme.example.moonlit-cove")) {
            assertFalse(MoonlitCove.isApplied(value))
        }
    }
}
