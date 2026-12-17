package com.earhaven.rebuild

import kotlin.math.roundToInt

internal enum class PlayerLayoutPreset(val stored: String) {
    Immersive("immersive"), Compact("compact"), LyricsFirst("lyrics-first");

    companion object {
        val Default = Immersive
        fun fromStored(value: Any?): PlayerLayoutPreset = entries.firstOrNull { it.stored == value } ?: Default
    }
}

/** A draft is only a presentation choice, never playback state. */
internal data class PlayerLayoutSelection(
    val saved: PlayerLayoutPreset = PlayerLayoutPreset.Default,
    val draft: PlayerLayoutPreset? = null,
) {
    val visible: PlayerLayoutPreset get() = draft ?: saved
    fun preview(preset: PlayerLayoutPreset): PlayerLayoutSelection = copy(draft = preset)
    fun cancel(): PlayerLayoutSelection = copy(draft = null)
    fun apply(): PlayerLayoutSelection = PlayerLayoutSelection(visible)
}

internal fun usePlayerLayoutColumns(widthDp: Float, heightDp: Float, fontScale: Float, fromLeft: Boolean): Boolean =
    fromLeft && widthDp.isFinite() && heightDp.isFinite() && fontScale.isFinite() &&
        widthDp >= 840f && heightDp >= 500f && fontScale in 1f..1.35f

/** A bounded viewport budget, not an instruction to crop or change the active decoder. */
internal fun videoLayoutHeight(preset: PlayerLayoutPreset, availableHeightDp: Float): Float {
    val height = availableHeightDp.takeIf { it.isFinite() && it > 0 } ?: 360f
    val picture = when (preset) {
        PlayerLayoutPreset.Immersive -> height - 136f
        PlayerLayoutPreset.Compact -> height * .43f
        PlayerLayoutPreset.LyricsFirst -> height * .50f
    }
    return picture.coerceIn(128f, 1_400f)
}

/** Use the remaining safe room, including short landscape rather than a device label. */
internal fun useVideoLayoutColumns(widthDp: Float, heightDp: Float, fontScale: Float): Boolean =
    widthDp.isFinite() && heightDp.isFinite() && fontScale.isFinite() && heightDp > 0f &&
        widthDp >= 600f && widthDp >= heightDp * 1.18f && fontScale in 1f..1.35f

/** Fit the source without stretch or crop; the missing metadata placeholder is 16:9. */
internal fun fittedVideoSize(ratio: Float?, maxWidth: Int, maxHeight: Int): Pair<Int, Int> {
    val aspect = ratio?.takeIf { it in .05f..20f } ?: (16f / 9f)
    val width = maxWidth.coerceAtLeast(1)
    val height = maxHeight.coerceAtLeast(1)
    return minOf(width, (height * aspect).roundToInt().coerceAtLeast(1)) to
        minOf(height, (width / aspect).roundToInt().coerceAtLeast(1))
}

internal fun playerLyricExcerpt(document: LocalLyrics?, positionMs: Long): List<String> = when (document) {
    is LocalLyrics.Plain -> document.lines.asSequence().filter { it.isNotBlank() }.take(3).toList()
    is LocalLyrics.Timed -> {
        val range = activeLyricRange(document.cues, positionMs)
        if (range == null) emptyList()
        else document.cues.subList(range.first, minOf(range.last + 1, range.first + 3))
            .map { it.text }.filter { it.isNotBlank() }
    }
    null -> emptyList()
}
