package com.earhaven.rebuild

import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class LocalUserTagEditsTest {
    private val dream = tag(10)
    private val rain = tag(11)
    private val newTag = tag(12)
    private val a = track(21)
    private val b = track(22)
    private val parked = track(23)
    private val creator = LocalCreatorId(dream.value)
    private val retained = setOf(a, b)
    private val base = LocalTagSnapshot(tags = listOf(LocalUserTag(dream, "Café Rock"), LocalUserTag(rain, "雨夜")),
        tracks = mapOf(a to LocalTrackOrganization(creator, setOf(rain)), parked to LocalTrackOrganization(tagIds = setOf(dream))))

    @Test fun createNormalizesAndReplayIsUnchanged() {
        val request = LocalTagEdit.Create(newTag, "  夜间\u3000现场  ")
        val added = accepted(base, request)
        assertTrue(added.changed)
        assertEquals(base.tags + LocalUserTag(newTag, "夜间 现场"), added.snapshot.tags)
        assertSame(base.tracks, added.snapshot.tracks)
        unchanged(added.snapshot, request)
        rejected(added.snapshot, LocalTagEdit.Create(newTag, "另一个"), LocalTagIssue.IdConflict)
    }

    @Test fun renameKeepsIdentityAndRejectsEquivalentNameOnAnotherTag() {
        unchanged(base, LocalTagEdit.Rename(dream, "Cafe\u0301 Rock"))
        val renamed = accepted(base, LocalTagEdit.Rename(dream, "CAFÉ ROCK")).snapshot
        assertEquals(LocalUserTag(dream, "CAFÉ ROCK"), renamed.tags.first())
        assertSame(base.tracks, renamed.tracks)
        rejected(base, LocalTagEdit.Rename(dream, "  雨夜 "), LocalTagIssue.DuplicateName)
        rejected(base, LocalTagEdit.Create(newTag, "cafe\u0301 rock"), LocalTagIssue.DuplicateName)
        assertTrue(accepted(base, LocalTagEdit.Create(newTag, "Cafe Rock")).changed)
    }

    @Test fun batchOnlyUpdatesExactRequestedTagAndLeavesCreatorAndParkedRows() {
        val request = LocalTagEdit.SetMembership(dream, listOf(a, b, a), true)
        val added = accepted(base, request).snapshot
        assertEquals(LocalTrackOrganization(creator, setOf(rain, dream)), added.tracks[a])
        assertEquals(LocalTrackOrganization(tagIds = setOf(dream)), added.tracks[b])
        assertEquals(base.tracks[parked], added.tracks[parked])
        unchanged(added, request)
        val detach = LocalTagEdit.SetMembership(dream, listOf(b, a), false)
        val restored = accepted(added, detach).snapshot
        assertEquals(base, restored)
        unchanged(restored, detach)
    }

    @Test fun mixedInvalidSelectionRejectsCompletely() {
        for (present in listOf(true, false)) {
            rejected(base, LocalTagEdit.SetMembership(dream, listOf(a, parked), present), LocalTagIssue.TrackNotRetained)
        }
        rejected(base, LocalTagEdit.SetMembership(dream, emptyList(), true), LocalTagIssue.EmptySelection)
        rejected(base, LocalTagEdit.SetMembership(newTag, listOf(a), true), LocalTagIssue.MissingTag)
    }

    @Test fun unsupportedVersionAndInvalidNamesOrSnapshotsLeaveStateAlone() {
        listOf(" ", "a\nb", "a\u202Eb", "a\u2028b", "a\uD800", "a".repeat(81)).forEach {
            rejected(base, LocalTagEdit.Create(newTag, it), LocalTagIssue.InvalidName)
        }
        assertTrue(accepted(base, LocalTagEdit.Create(newTag, "👩\u200D🎧")).changed)
        val edit = LocalTagEdit.Create(newTag, "Valid")
        rejected(base.copy(version = 2), edit, LocalTagIssue.UnsupportedVersion)
        rejected(base.copy(tags = base.tags + LocalUserTag(dream, "Another")), edit, LocalTagIssue.InvalidSnapshot)
        rejected(base.copy(tracks = mapOf(a to LocalTrackOrganization(tagIds = setOf(newTag)))), edit, LocalTagIssue.InvalidSnapshot)
    }

    @Test fun boundedBatchesDoNotWriteAtCapacityAndExactReplayStillWorks() {
        val tags = base.copy(tags = List(MAX_LOCAL_USER_TAGS) { LocalUserTag(tag(100 + it), "Tag $it") }, tracks = emptyMap())
        rejected(tags, LocalTagEdit.Create(newTag, "New"), LocalTagIssue.Capacity)
        unchanged(tags, LocalTagEdit.Create(tag(100), "Tag 0"))
        val full = base.copy(tracks = (0 until MAX_LOCAL_TAGGED_TRACKS).associate {
            track(1000 + it) to LocalTrackOrganization(tagIds = setOf(dream))
        })
        rejected(full, LocalTagEdit.SetMembership(dream, listOf(a, b), true), LocalTagIssue.Capacity)
        rejected(base, LocalTagEdit.SetMembership(dream, List(MAX_LOCAL_TAG_SELECTION + 1) { a }, true), LocalTagIssue.Capacity)
    }

    @Test fun libraryFilterIntersectsExactIdsWithoutChangingScopeOrderOrRename() {
        val members = accepted(base, LocalTagEdit.SetMembership(dream, listOf(a, b), true)).snapshot
        val replacement = track(999)
        val visible = listOf(replacement, b, a)
        assertEquals(listOf(b, a), visible.filter { members.matchesLibraryFilter(dream, it) })
        assertEquals(visible, visible.filter { members.matchesLibraryFilter(null, it) })
        assertFalse(members.matchesLibraryFilter(dream, null))
        assertFalse(members.matchesLibraryFilter(newTag, a))
        assertTrue(members.matchesLibraryFilter(null, null))
        assertEquals(dream, LocalUserTagId.parse(dream.value.toString()))
        assertNull(LocalUserTagId.parse("1-0-0-0-1"))
        assertNull(LocalUserTagId.parse("AAAAAAAA-0000-0000-0000-000000000001"))

        val favoritesScope = visible.filter { it in setOf(a, replacement) }
        val textHits = setOf(a, replacement)
        assertEquals(listOf(a), favoritesScope.filter { members.matchesLibraryFilter(dream, it) && it in textHits })
        val renamed = accepted(members, LocalTagEdit.Rename(dream, "夜航")).snapshot
        assertTrue(renamed.matchesLibraryFilter(dream, a))
        val removed = accepted(renamed, LocalTagEdit.SetMembership(dream, listOf(a), false)).snapshot
        assertFalse(removed.matchesLibraryFilter(dream, a))
        assertTrue(removed.matchesLibraryFilter(dream, b))
        assertFalse(removed.matchesLibraryFilter(dream, replacement))
    }

    private fun tag(id: Int) = LocalUserTagId(UUID(0, id.toLong()))
    private fun track(id: Int) = checkNotNull(LocalTrackId.parse(UUID(0, id.toLong()).toString()))
    private fun accepted(before: LocalTagSnapshot, e: LocalTagEdit) =
        LocalUserTagEdits.apply(before, retained, e) as LocalTagEditResult.Accepted
    private fun unchanged(before: LocalTagSnapshot, e: LocalTagEdit) {
        val result = accepted(before, e)
        assertFalse(result.changed)
        assertSame(before, result.snapshot)
    }
    private fun rejected(before: LocalTagSnapshot, e: LocalTagEdit, reason: LocalTagIssue) {
        assertEquals(LocalTagEditResult.Rejected(reason), LocalUserTagEdits.apply(before, retained, e))
    }
}
