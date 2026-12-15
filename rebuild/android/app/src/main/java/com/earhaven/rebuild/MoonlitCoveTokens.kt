package com.earhaven.rebuild

import kotlin.math.pow

internal const val MOONLIT_COVE_ID = "moonlit-cove-v1"

internal data class MoonlitColors(
    val background: Int, val foreground: Int, val accent: Int, val onAccent: Int,
) {
    fun isReadable(minimum: Double = 4.5): Boolean =
        listOf(background, foreground, accent, onAccent).all { it in 0..0xFFFFFF } &&
            sRgbContrast(background, foreground) >= minimum &&
            sRgbContrast(background, accent) >= minimum &&
            sRgbContrast(accent, onAccent) >= minimum
}

internal object MoonlitCove {
    // First-party constants pinned to rebuild/plugins/theme/moonlit-cove.json. Not a runtime loader.
    private val light = MoonlitColors(0xF1F7F7, 0x102D37, 0x176570, 0xFFFFFF)
    private val dark = MoonlitColors(0x0C202A, 0xEBF7F7, 0x80D5D4, 0x082B32)

    fun colors(darkMode: Boolean, highContrast: Boolean): MoonlitColors {
        val pinned = if (darkMode) dark else light
        // High-contrast presentation reuses the pinned readable text pair for controls.
        return if (highContrast) pinned.copy(accent = pinned.foreground, onAccent = pinned.background) else pinned
    }

    fun isApplied(stored: Any?): Boolean = stored == MOONLIT_COVE_ID
}

internal fun sRgbContrast(first: Int, second: Int): Double {
    fun luminance(rgb: Int): Double {
        fun channel(shift: Int): Double {
            val v = (rgb ushr shift and 255) / 255.0
            return if (v <= .04045) v / 12.92 else ((v + .055) / 1.055).pow(2.4)
        }
        return .2126 * channel(16) + .7152 * channel(8) + .0722 * channel(0)
    }
    val a = luminance(first)
    val b = luminance(second)
    return (maxOf(a, b) + .05) / (minOf(a, b) + .05)
}
