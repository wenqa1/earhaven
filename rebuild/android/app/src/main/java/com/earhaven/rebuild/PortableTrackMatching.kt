package com.earhaven.rebuild

import java.util.UUID

/** Set only by a future envelope decoder, not inferred from a filename. */
internal enum class PortableMatchFormat { FULL_V10, FULL_V11, PLAYLIST_MIRROR_V4 }

internal data class PortableFingerprint(val sha256: String, val sizeBytes: Long?) {
    init { require(valid(sha256, sizeBytes)) }

    companion object {
        private val HEX = Regex("[0-9a-f]{64}")
        private fun valid(hex: String, size: Long?) = hex.length == 64 && HEX.matches(hex) && (size == null || size > 0)
        fun checked(hex: String, size: Long? = null): PortableFingerprint? =
            if (valid(hex, size)) PortableFingerprint(hex, size) else null
    }
}

internal data class PortableFingerprintRow(val id: UUID, val fingerprint: PortableFingerprint?)
internal sealed interface PortableTrackMatch {
    data class Matched(val candidate: UUID) : PortableTrackMatch
    data object Unverified : PortableTrackMatch
    data object Missing : PortableTrackMatch
    data object Ambiguous : PortableTrackMatch
    data object SizeMismatch : PortableTrackMatch
    data object UnknownReference : PortableTrackMatch
}

internal class PortableTrackMatches(bySource: Map<UUID, PortableTrackMatch>) {
    private val matches = bySource.toMap()
    operator fun get(source: UUID): PortableTrackMatch = matches[source] ?: PortableTrackMatch.UnknownReference
    fun members(order: List<UUID>): List<Pair<UUID, PortableTrackMatch>> {
        require(order.size <= PortableTrackMatching.MAX_ROWS)
        return order.distinct().map { it to this[it] }
    }
}

internal object PortableTrackMatching {
    const val MAX_ROWS = 8_192

    /** Pure preview: no URI, paths, titles, credentials, filesystem or writes. */
    fun preview(format: PortableMatchFormat, source: List<PortableFingerprintRow>, local: List<PortableFingerprintRow>): PortableTrackMatches {
        val refs = uniqueRows(source)
        require(local.size <= MAX_ROWS)
        if (format != PortableMatchFormat.FULL_V11) return PortableTrackMatches(refs.mapValues { PortableTrackMatch.Unverified })
        val candidates = uniqueRows(local).entries.filter { it.value != null }.groupBy { checkNotNull(it.value).sha256 }
        val sourceCounts = refs.values.mapNotNull { it?.sha256 }.groupingBy { it }.eachCount()
        return PortableTrackMatches(refs.mapValues { (_, mark) ->
            if (mark == null) return@mapValues PortableTrackMatch.Unverified
            val alternatives = candidates[mark.sha256].orEmpty()
            when {
                sourceCounts.getValue(mark.sha256) != 1 || alternatives.size > 1 -> PortableTrackMatch.Ambiguous
                alternatives.isEmpty() -> PortableTrackMatch.Missing
                else -> {
                    val candidate = alternatives.single()
                    val size = checkNotNull(candidate.value).sizeBytes
                    if (size != null && mark.sizeBytes != null && size != mark.sizeBytes) PortableTrackMatch.SizeMismatch
                    else PortableTrackMatch.Matched(candidate.key)
                }
            }
        })
    }

    private fun uniqueRows(rows: List<PortableFingerprintRow>): Map<UUID, PortableFingerprint?> {
        require(rows.size <= MAX_ROWS)
        val known = linkedMapOf<UUID, PortableFingerprint?>()
        for (row in rows) {
            if (row.id in known) require(known[row.id] == row.fingerprint)
            else known[row.id] = row.fingerprint
        }
        return known
    }
}
