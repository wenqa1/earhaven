package com.earhaven.rebuild

import java.util.Locale

internal data class LocalTrackTags(val title: String?, val artist: String?, val album: String?) {
    val credits: String? get() = listOfNotNull(artist, album).joinToString(" · ").ifEmpty { null }

    companion object {
        fun fromEmbedded(title: String?, artist: String?, album: String?): LocalTrackTags? {
            val value = LocalTrackTags(cleanTag(title), cleanTag(artist), cleanTag(album))
            return value.takeIf { it.title != null || it.artist != null || it.album != null }
        }
    }
}

private val spaces = Regex("[\\p{Z}\\s]+")
private val audioSuffixes = setOf("MP3", "M4A", "AAC", "FLAC", "OGG", "OPUS", "WAV", "WMA", "ALAC", "AIFF", "AIF")
internal fun audioFileSuffix(filename: String): String? = filename.substringAfterLast('.', "")
    .uppercase(Locale.ROOT).takeIf { it in audioSuffixes }

internal fun audioDisplayTitle(filename: String, tags: LocalTrackTags?): String = tags?.title
    ?: if (audioFileSuffix(filename) == null) filename else filename.substringBeforeLast('.').ifBlank { filename }

// Bound the input before normalization; preserve joiners used by legitimate titles.
private fun cleanTag(raw: String?): String? {
    val bounded = raw?.take(1024) ?: return null
    val normalized = buildString {
        for (character in bounded) {
            when {
                character.isWhitespace() -> append(' ')
                character == '\u200C' || character == '\u200D' -> append(character)
                character.isISOControl() ||
                    Character.getType(character) == Character.FORMAT.toInt() -> Unit
                else -> append(character)
            }
        }
    }.replace(spaces, " ").trim().take(256).trimEnd()
    val value = if (normalized.lastOrNull()?.isHighSurrogate() == true) normalized.dropLast(1).trimEnd() else normalized
    if (value.isEmpty() || value.startsWith('/') || value.startsWith('\\') || "://" in value ||
        value.getOrNull(1) == ':' && value.getOrNull(2) in listOf('\\', '/')
    ) return null
    return value
}
