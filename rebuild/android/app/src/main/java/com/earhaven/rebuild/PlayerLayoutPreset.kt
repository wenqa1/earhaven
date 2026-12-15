package com.earhaven.rebuild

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
