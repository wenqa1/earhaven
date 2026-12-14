package com.earhaven.rebuild

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

internal const val MAX_LYRIC_BYTES = 256 * 1024
internal const val MAX_LYRIC_LINES = 4_096
internal const val MAX_LYRIC_LINE_POINTS = 1_024
internal const val MAX_LYRIC_CUES = 4_096
internal const val MAX_LYRIC_STAMPS_PER_LINE = 16
internal const val MAX_LYRIC_OFFSET_MS = 60_000L

internal data class LocalLyricCue(val timeMs: Long, val text: String, val sourceOrder: Int)
internal sealed interface LocalLyrics {
    data class Timed(val cues: List<LocalLyricCue>) : LocalLyrics
    data class Plain(val lines: List<String>) : LocalLyrics
}
internal enum class LocalLyricError { TooLarge, InvalidEncoding, InvalidText, Empty }
internal sealed interface LocalLyricParse {
    data class Ready(val lyrics: LocalLyrics, val normalizedText: String) : LocalLyricParse
    data class Rejected(val error: LocalLyricError) : LocalLyricParse
}

private val clockTag = Regex("\\[([0-9]{1,3}):([0-9]{2})(?:\\.([0-9]{1,3}))?\\]")
private val timeLike = Regex("^\\[[0-9]+:")
private val offsetTag = Regex("^\\[offset:\\s*([+-]?[0-9]{1,8})\\s*\\]$", RegexOption.IGNORE_CASE)
private val lyricMetadata = Regex("^\\[(?:ti|ar|al|au|by|length|offset|re|ve|la):", RegexOption.IGNORE_CASE)

internal fun parseLocalLyrics(bytes: ByteArray): LocalLyricParse {
    if (bytes.size > MAX_LYRIC_BYTES) return LocalLyricParse.Rejected(LocalLyricError.TooLarge)
    val encoding = when {
        bytes.hasHead(0xEF, 0xBB, 0xBF) -> Charsets.UTF_8 to 3
        bytes.hasHead(0xFF, 0xFE) -> Charsets.UTF_16LE to 2
        bytes.hasHead(0xFE, 0xFF) -> Charsets.UTF_16BE to 2
        else -> Charsets.UTF_8 to 0
    }
    val decoded = try {
        encoding.first.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes, encoding.second, bytes.size - encoding.second)).toString()
    } catch (_: CharacterCodingException) {
        return LocalLyricParse.Rejected(LocalLyricError.InvalidEncoding)
    }
    val text = decoded.replace("\r\n", "\n").replace('\r', '\n')
    if (text.encodeToByteArray().size > MAX_LYRIC_BYTES) return LocalLyricParse.Rejected(LocalLyricError.TooLarge)
    if (text.any { (it.isISOControl() && it != '\n' && it != '\t') || it == '\u061C' ||
            it in '\u200E'..'\u200F' || it in '\u202A'..'\u202E' || it in '\u2066'..'\u2069'
        }
    ) return LocalLyricParse.Rejected(LocalLyricError.InvalidText)

    var offset = 0L
    var lineCount = 0
    val cues = mutableListOf<LocalLyricCue>()
    val plain = mutableListOf<String>()
    val source = text.lineSequence().iterator()
    while (source.hasNext()) {
        val raw = source.next()
        if (raw.isEmpty() && !source.hasNext()) break
        if (++lineCount > MAX_LYRIC_LINES || Character.codePointCount(raw, 0, raw.length) > MAX_LYRIC_LINE_POINTS) {
            return LocalLyricParse.Rejected(LocalLyricError.TooLarge)
        }
        val line = raw.trim()
        if (lyricMetadata.containsMatchIn(line)) {
            offsetTag.matchEntire(line)?.groupValues?.get(1)?.toLongOrNull()
                ?.takeIf { it in -MAX_LYRIC_OFFSET_MS..MAX_LYRIC_OFFSET_MS }?.let { offset = it }
            continue
        }
        var cursor = 0
        var count = 0
        val stamps = linkedSetOf<Long>()
        var malformedTime = false
        while (cursor < line.length && line[cursor] == '[') {
            val match = clockTag.matchAt(line, cursor)
            if (match == null) {
                malformedTime = timeLike.containsMatchIn(line.substring(cursor))
                break
            }
            val seconds = match.groupValues[2].toInt()
            if (seconds !in 0..59) { malformedTime = true; break }
            if (++count > MAX_LYRIC_STAMPS_PER_LINE) return LocalLyricParse.Rejected(LocalLyricError.TooLarge)
            val fraction = match.groupValues[3].padEnd(3, '0').toLong()
            stamps += match.groupValues[1].toLong() * 60_000L + seconds * 1_000L + fraction
            cursor = match.range.last + 1
            while (cursor < line.length && (line[cursor] == ' ' || line[cursor] == '\t')) cursor++
        }
        if (malformedTime) continue
        if (stamps.isEmpty()) plain += raw
        else {
            if (cues.size + stamps.size > MAX_LYRIC_CUES) return LocalLyricParse.Rejected(LocalLyricError.TooLarge)
            val body = line.substring(cursor).trim()
            stamps.forEach { cues += LocalLyricCue(it, body, cues.size) }
        }
    }
    if (cues.any { it.text.isNotBlank() }) {
        val shifted = cues.map { it.copy(timeMs = (it.timeMs + offset).coerceAtLeast(0L)) }
            .sortedWith(compareBy<LocalLyricCue> { it.timeMs }.thenBy { it.sourceOrder })
        return LocalLyricParse.Ready(LocalLyrics.Timed(shifted), text)
    }
    val lines = plain.dropWhile { it.isBlank() }.dropLastWhile { it.isBlank() }
    return if (lines.isEmpty()) LocalLyricParse.Rejected(LocalLyricError.Empty)
    else LocalLyricParse.Ready(LocalLyrics.Plain(lines), text)
}

/** Latest timestamp group at or before the actual playhead, never a seek operation. */
internal fun activeLyricRange(cues: List<LocalLyricCue>, positionMs: Long): IntRange? {
    var low = 0
    var high = cues.size
    while (low < high) {
        val middle = low + (high - low) / 2
        if (cues[middle].timeMs <= positionMs) low = middle + 1 else high = middle
    }
    if (low == 0) return null
    var first = low - 1
    while (first > 0 && cues[first - 1].timeMs == cues[low - 1].timeMs) first--
    return first until low
}

private fun ByteArray.hasHead(vararg prefix: Int): Boolean =
    size >= prefix.size && prefix.indices.all { (this[it].toInt() and 255) == prefix[it] }
