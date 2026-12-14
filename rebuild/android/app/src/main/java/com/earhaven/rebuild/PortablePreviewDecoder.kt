package com.earhaven.rebuild

import java.nio.charset.CharacterCodingException
import java.util.UUID

internal sealed interface PortablePreviewResult {
    class Ready(val preview: PortableLibraryPreview) : PortablePreviewResult
    enum class Rejected : PortablePreviewResult { UNSUPPORTED, MALFORMED, LIMIT }
}

/**
 * Anonymous, session-local preview. Positions, not old IDs, identify lists and
 * groups. No names, paths, credentials, JSON or settings survive projection.
 * A missing (null) section means "not supplied", never "clear this section".
 */
internal class PortableLibraryPreview(
    val format: PortableMatchFormat,
    val customPlaylists: List<List<UUID>>,
    val skippedPlaylists: Int,
    val offline: PortableOfflinePreview?,
    private val rows: List<PortableFingerprintRow>,
) {
    fun matches(local: List<PortableFingerprintRow>): PortableTrackMatches =
        PortableTrackMatching.preview(format, rows, local)
}

internal class PortableOfflinePreview(
    val catalog: List<UUID>?,
    val favorites: List<UUID>?,
    val playlists: List<List<UUID>?>?,
    val categories: PortableCategoryPreview?,
)

internal class PortableCategoryPreview(
    val groups: List<Kind>?,
    val assignments: List<Assignment>?,
) {
    enum class Kind { CREATOR, TAG }
    class Assignment(
        val track: UUID,
        val creatorIndex: Int?,
        val tagIndices: List<Int>?,
        val unknownGroups: Int,
    )
}

/** CPU-only. Call off the UI thread; the eventual picker must bound reads too. */
internal object PortablePreviewDecoder {
    const val MAX_BYTES = 2 * 1024 * 1024
    private val fullKeys = setOf(
        "type", "schemaVersion", "createdAt", "appVersion", "prefs", "playlists",
        "recommendationExclusions", "extraStores", "localOffline",
    )
    private val mirrorKeys = setOf(
        "type", "schemaVersion", "updatedAtMillis", "installSignature", "installMarker", "playlists",
    )

    fun decode(input: ByteArray): PortablePreviewResult {
        if (input.size > MAX_BYTES) return PortablePreviewResult.Rejected.LIMIT
        return try {
            val budget = PreviewBudget()
            val root = PreviewJson(input.decodeToString(throwOnInvalidSequence = true), budget).read().obj()
            val type = root["type"].text()
            val version = root["schemaVersion"].int64()
            val format = when {
                type == "lastwave-backup" && version == 10L -> PortableMatchFormat.FULL_V10
                type in setOf("lastwave-backup", "earhaven-backup") && version == 11L -> PortableMatchFormat.FULL_V11
                type in setOf("lastwave-playlists", "earhaven-playlists") && version == 4L ->
                    PortableMatchFormat.PLAYLIST_MIRROR_V4
                else -> return PortablePreviewResult.Rejected.UNSUPPORTED
            }
            if (format == PortableMatchFormat.PLAYLIST_MIRROR_V4) {
                valid(root.keys.all { it in mirrorKeys })
                root["updatedAtMillis"].int64()
            } else {
                valid(root.keys.all { it in fullKeys })
                root["createdAt"].int64()
                root["appVersion"].text()
                root["prefs"].obj() // Check shape, never project preferences.
            }
            PortablePreviewResult.Ready(Projection(format, budget).project(root))
        } catch (_: CharacterCodingException) {
            PortablePreviewResult.Rejected.MALFORMED
        } catch (failure: PreviewFailure) {
            failure.reason
        }
    }
}

private class Projection(private val format: PortableMatchFormat, private val budget: PreviewBudget) {
    // Separate namespaces: a StoredTrack URL can never borrow a pendingMedia fingerprint.
    private val stored = mutableMapOf<String, UUID>()
    private val offline = mutableMapOf<String, UUID>()
    private val rows = mutableListOf<PortableFingerprintRow>()
    private val scope = UUID.randomUUID().mostSignificantBits
    private var count = 0

    private fun fresh(): UUID {
        bounded(++count <= PortableTrackMatching.MAX_ROWS)
        return UUID(scope, count.toLong())
    }

    private fun reference(raw: Any?): UUID = offline.getOrPut(raw.referenceKey()) { fresh() }

    fun project(root: Map<*, *>): PortableLibraryPreview {
        val mirror = format == PortableMatchFormat.PLAYLIST_MIRROR_V4
        val ids = mutableSetOf<Long>()
        val all = root["playlists"].array()
        bounded(all.size <= 256)
        val custom = all.mapNotNull { item ->
            val list = item.obj()
            valid(ids.add(list["id"].int64()))
            list["title"].text()
            list["subtitle"].text()
            list["createdAtMillis"].int64()
            val mode = list["mode"].referenceKey()
            valid(if (mirror) "tracksJson" !in list else "tracks" !in list)
            val tracks = if (mirror) list["tracks"].array()
            else PreviewJson(list["tracksJson"].text(), budget).read().array()
            // Built-in, remote and generated lists are never interpreted as instructions.
            if (mode != "custom") {
                tracks.forEach { it.obj() }
                return@mapNotNull null
            }
            tracks.map(::storedID).distinct()
        }
        val library = root["localOffline"]?.obj()?.get("library")?.obj()?.let(::library)
        return PortableLibraryPreview(format, custom, all.size - custom.size, library, rows.toList())
    }

    private fun storedID(track: Any?): UUID {
        val url = track.obj()["url"]?.text()?.takeUnless { it.isBlank() }?.referenceKey()
        fun next() = fresh().also { rows += PortableFingerprintRow(it, null) }
        return if (url == null) next() else stored.getOrPut(url) { next() }
    }

    private fun library(library: Map<*, *>): PortableOfflinePreview {
        val catalog = library["pendingMedia"]?.obj()?.map { (key, record) ->
            val id = reference(key)
            val media = record.obj()
            media["title"].text()
            media["artist"].text()
            val fingerprint = if (format == PortableMatchFormat.FULL_V11) {
                val bytes = media["contentSizeBytes"]?.int64()
                valid(bytes == null || bytes > 0)
                media["contentSha256"]?.let {
                    valid(pending.matches(key.text()))
                    PortableFingerprint.checked(it.text(), bytes) ?: malformed()
                }
            } else null
            rows += PortableFingerprintRow(id, fingerprint)
            id
        }
        // A reference without a catalog record stays UnknownReference, not Unverified.
        val favorites = library["likedUrls"]?.array()?.map(::reference)?.distinct()
        val ids = mutableSetOf<String>()
        val lists = library["playlists"]?.array()?.also { bounded(it.size <= 256) }?.map { item ->
            val list = item.obj()
            valid(ids.add(list["id"].referenceKey()))
            list["name"].text()
            list["trackUrls"]?.array()?.map(::reference)?.distinct()
        }
        val categories = library["categories"]?.obj()?.let(::categories)
        return PortableOfflinePreview(catalog, favorites, lists, categories)
    }

    private fun categories(data: Map<*, *>): PortableCategoryPreview {
        val indices = mutableMapOf<String, Int>()
        val groups = data["groups"]?.array()?.also { bounded(it.size <= 256) }?.mapIndexed { index, item ->
            val group = item.obj()
            valid(indices.put(group["id"].referenceKey(), index) == null)
            group["name"].text()
            when (group["kind"].text()) {
                "CREATOR" -> PortableCategoryPreview.Kind.CREATOR
                "TAG" -> PortableCategoryPreview.Kind.TAG
                else -> malformed()
            }
        }
        val assignments = data["tracks"]?.obj()?.map { (key, item) ->
            val entry = item.obj()
            var unknown = 0
            fun resolve(id: Any?, expected: PortableCategoryPreview.Kind): Int? {
                val index = indices[id.referenceKey()]
                if (index == null) unknown++ else valid(groups?.get(index) == expected)
                return index
            }
            val creator = entry["creatorId"]?.let { resolve(it, PortableCategoryPreview.Kind.CREATOR) }
            val tags = entry["tagIds"]?.array()?.mapNotNull { resolve(it, PortableCategoryPreview.Kind.TAG) }?.distinct()
            PortableCategoryPreview.Assignment(reference(key), creator, tags, unknown)
        }
        return PortableCategoryPreview(groups, assignments)
    }

    companion object {
        private val pending = Regex("pending-local:[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}")
    }
}

private class PreviewFailure(val reason: PortablePreviewResult.Rejected) : Exception()
private fun malformed(): Nothing = throw PreviewFailure(PortablePreviewResult.Rejected.MALFORMED)
private fun valid(condition: Boolean) { if (!condition) malformed() }
private fun bounded(condition: Boolean) { if (!condition) throw PreviewFailure(PortablePreviewResult.Rejected.LIMIT) }
private fun Any?.obj() = this as? Map<*, *> ?: malformed()
private fun Any?.array() = this as? List<*> ?: malformed()
private fun Any?.text() = this as? String ?: malformed()
private fun Any?.referenceKey() = text().also { bounded(it.length <= 4096); valid(it.isNotBlank()) }
private class PreviewNumber(val token: String)
private fun Any?.int64() = (this as? PreviewNumber)?.token?.toLongOrNull() ?: malformed()
private class PreviewBudget(var remaining: Int = 100_000)

/**
 * Android and JVM org.json disagree on duplicates and permissive syntax.
 * Use one strict JSON grammar with the same budget for all tracksJson values.
 */
private class PreviewJson(private val source: String, private val budget: PreviewBudget) {
    private var at = 0
    private fun peek() = source.getOrNull(at)
    private fun take(c: Char): Boolean {
        if (peek() != c) return false
        at++
        return true
    }
    private fun space() { while (take(' ') || take('\n') || take('\r') || take('\t')) { /* skip */ } }

    fun read(): Any? {
        val result = value(0)
        space()
        valid(at == source.length)
        return result
    }

    private fun value(depth: Int): Any? {
        bounded(--budget.remaining >= 0)
        space()
        return when (peek()) {
            '{' -> {
                bounded(depth < 16)
                at++
                val result = linkedMapOf<String, Any?>()
                space()
                if (!take('}')) {
                    do {
                        bounded(result.size < PortableTrackMatching.MAX_ROWS)
                        space()
                        val key = string(4096)
                        valid(!result.containsKey(key))
                        space()
                        valid(take(':'))
                        result[key] = value(depth + 1)
                        space()
                    } while (take(','))
                    valid(take('}'))
                }
                result
            }
            '[' -> {
                bounded(depth < 16)
                at++
                val result = mutableListOf<Any?>()
                space()
                if (!take(']')) {
                    do {
                        bounded(result.size < PortableTrackMatching.MAX_ROWS)
                        result.add(value(depth + 1))
                        space()
                    } while (take(','))
                    valid(take(']'))
                }
                result
            }
            '"' -> string(256 * 1024)
            't' -> literal("true", true)
            'f' -> literal("false", false)
            'n' -> literal("null", null)
            else -> number()
        }
    }

    private fun literal(token: String, value: Boolean?): Boolean? {
        valid(source.startsWith(token, at))
        at += token.length
        return value
    }

    private fun number(): PreviewNumber {
        val start = at
        fun digits() {
            val first = at
            while (at < source.length && source[at] in '0'..'9') at++
            valid(first < at)
        }
        take('-')
        if (!take('0')) digits()
        if (take('.')) digits()
        if (take('E') || take('e')) {
            if (!take('+')) take('-')
            digits()
        }
        bounded(at - start <= 128)
        return PreviewNumber(source.substring(start, at))
    }

    private fun string(limit: Int): String {
        valid(take('"'))
        val out = StringBuilder()
        var needsLow = false
        while (!take('"')) {
            bounded(out.length < limit)
            val ch = source.getOrNull(at++) ?: malformed()
            valid(ch >= ' ')
            val decoded = if (ch != '\\') ch else when (val escape = source.getOrNull(at++) ?: malformed()) {
                '"', '\\', '/' -> escape
                'b' -> '\b'
                'f' -> '\u000c'
                'n' -> '\n'
                'r' -> '\r'
                't' -> '\t'
                'u' -> {
                    var code = 0
                    repeat(4) {
                        val digit = source.getOrNull(at++) ?: malformed()
                        valid(digit in '0'..'9' || digit in 'a'..'f' || digit in 'A'..'F')
                        code = code * 16 + digit.digitToInt(16)
                    }
                    code.toChar()
                }
                else -> malformed()
            }
            valid(needsLow == decoded.isLowSurrogate())
            needsLow = decoded.isHighSurrogate()
            out.append(decoded)
        }
        valid(!needsLow)
        return out.toString()
    }
}
