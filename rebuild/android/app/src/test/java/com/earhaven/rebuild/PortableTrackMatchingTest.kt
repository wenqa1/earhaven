package com.earhaven.rebuild

import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class PortableTrackMatchingTest {
    private val a = checkNotNull(PortableFingerprint.checked("f8bd8d89a7118e1dd6106af812d39c75d77b38d64ac947687f765e880d7b9a65", 88_244))
    private val b = checkNotNull(PortableFingerprint.checked("93502ea7e77e6a5b1396078d8fb7be08636af82c4a3c2436c472624bacce06e1", 88_244))
    private val from = UUID(0, 1)
    private val sibling = UUID(0, 2)
    private val to = UUID(0, 3)
    private val other = UUID(0, 4)
    private val source = PortableFingerprintRow(from, a)
    private val target = PortableFingerprintRow(to, a)
    private fun preview(rows: List<PortableFingerprintRow>, targets: List<PortableFingerprintRow>) =
        PortableTrackMatching.preview(PortableMatchFormat.FULL_V11, rows, targets)

    @Test fun oneMatchFansOutWithoutDoubleAddingInsideAList() {
        val m = preview(listOf(source, source, PortableFingerprintRow(sibling, b)), listOf(target, target))
        assertEquals(PortableTrackMatch.Matched(to), m[from])
        assertEquals(PortableTrackMatch.Missing, m[sibling])
        assertEquals(PortableTrackMatch.UnknownReference, m[other])
        assertEquals(listOf(sibling to PortableTrackMatch.Missing, from to PortableTrackMatch.Matched(to)), m.members(listOf(sibling, from, from)))
        assertEquals(listOf(from to PortableTrackMatch.Matched(to)), m.members(listOf(from)))
    }

    @Test fun ambiguityOnEitherSideNeverPicksAFirstWinner() {
        val both = preview(listOf(source, PortableFingerprintRow(sibling, a)), listOf(target))
        assertEquals(PortableTrackMatch.Ambiguous, both[from])
        assertEquals(PortableTrackMatch.Ambiguous, both[sibling])
        assertEquals(PortableTrackMatch.Ambiguous, preview(listOf(source), listOf(target, PortableFingerprintRow(other, a)))[from])
    }

    @Test fun oldAndMirrorNeverAutoMatchEvenIfAPortableHashIsProvided() {
        for (format in listOf(PortableMatchFormat.FULL_V10, PortableMatchFormat.PLAYLIST_MIRROR_V4)) {
            assertEquals(PortableTrackMatch.Unverified, PortableTrackMatching.preview(format, listOf(source), listOf(target))[from])
        }
        assertEquals(PortableTrackMatch.Unverified, preview(listOf(PortableFingerprintRow(from, null)), listOf(target))[from])
    }

    @Test fun byteCountNeverActsAsAFingerprint() {
        assertEquals(PortableTrackMatch.SizeMismatch, preview(listOf(source), listOf(target.copy(fingerprint = a.copy(sizeBytes = 88_243))))[from])
        assertEquals(PortableTrackMatch.Missing, preview(listOf(source), listOf(target.copy(fingerprint = b)))[from])
        assertEquals(PortableTrackMatch.Matched(to), preview(listOf(source), listOf(target.copy(fingerprint = a.copy(sizeBytes = null))))[from])
    }

    @Test fun boundsAndConflictingOpaqueIdsFailClosed() {
        assertThrows(IllegalArgumentException::class.java) { preview(listOf(source, source.copy(fingerprint = b)), listOf(target)) }
        assertThrows(IllegalArgumentException::class.java) { preview(listOf(source), listOf(target, target.copy(fingerprint = b))) }
        assertThrows(IllegalArgumentException::class.java) { preview(List(PortableTrackMatching.MAX_ROWS + 1) { source }, emptyList()) }
        assertNull(PortableFingerprint.checked("file:///fixture-only/source.wav"))
        assertNull(PortableFingerprint.checked(a.sha256, 0))
        assertNull(PortableFingerprint.checked(a.sha256.uppercase()))
    }
}
