package com.earhaven.rebuild

import java.util.Locale

internal const val MAX_FOLDER_PROVIDER_ROWS = 384
internal const val MAX_FOLDER_AUDIO_PREVIEW = 96

private val folderAudioExtensions = setOf("mp3", "m4a", "aac", "wav", "wave", "flac", "ogg", "oga", "opus", "aif", "aiff", "alac")
private val genericMime = setOf("", "application/octet-stream", "application/unknown")

/** MIME for ordinary audio or a supported suffix for provider-declared generic binary. */
internal fun isFolderAudio(mime: String?, displayName: String?, directory: Boolean, virtual: Boolean): Boolean {
    if (directory || virtual) return false
    val type = mime.orEmpty().trim().lowercase(Locale.ROOT)
    if (type.startsWith("audio/") && type.length > 6) return true
    if (type !in genericMime) return false
    val suffix = displayName.orEmpty().substringAfterLast('.', "").lowercase(Locale.ROOT)
    return suffix in folderAudioExtensions
}

internal fun validOpaqueDocumentId(value: String): Boolean = value.isNotEmpty() && value.length <= 1024 &&
    value.none { it == '\u0000' || it.isISOControl() }

/** Display label only. Never use it to form a URI, recover a grant or identify a song. */
internal fun safeFolderLabel(value: String?): String? {
    val bounded = value?.take(320) ?: return null
    val label = bounded.filterNot {
        it.isISOControl() || it == '\u061C' || it in '\u200E'..'\u200F' ||
            it in '\u202A'..'\u202E' || it in '\u2066'..'\u2069'
    }.trim().take(160)
    if (label.isEmpty()) return null
    return if (label.last().isHighSurrogate()) label.dropLast(1).ifBlank { null } else label
}
