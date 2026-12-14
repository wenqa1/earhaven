package com.earhaven.rebuild

import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class LocalUserTagStoreTest {
    private val tag = LocalUserTagId(UUID(0, 3))
    private val song = checkNotNull(LocalTrackId.parse(UUID(0, 4).toString()))
    private val creator = LocalCreatorId(tag.value)
    private val known = setOf(song)
    private val tagged = LocalTagSnapshot(
        tags = listOf(LocalUserTag(tag, "雨声")),
        tracks = mapOf(song to LocalTrackOrganization(creator, setOf(tag))),
    )

    @Test fun privateRoundTripKeepsIdsAndCreator() {
        val encoded = LocalUserTagCodec.encode(tagged)
        assertEquals(tagged, LocalUserTagCodec.parse(encoded))
        assertFalse(encoded.contains("path"))
        assertFalse(encoded.contains("uri"))
    }

    @Test fun cleanCreatePersistThenReloadAndReplayWithoutAnotherWrite() {
        var disk: String? = null
        var writes = 0
        fun open() = LocalUserTagStore({ disk }, { writes++; disk = it; true })
        val change = LocalTagEdit.Create(tag, "雨声")
        val first = open()
        assertEquals(UserTagStoreResult.Accepted(LocalTagSnapshot(tags = tagged.tags), true), first.edit(known, change))
        val second = open()
        assertEquals(UserTagStoreResult.Accepted(LocalTagSnapshot(tags = tagged.tags), false), second.edit(known, change))
        assertEquals(1, writes)
    }

    @Test fun malformedOrFuturePrivateStateCannotBeOverwritten() {
        val good = LocalUserTagCodec.encode(tagged)
        listOf(good + "!", good.replace("\"version\":1", "\"version\":2"), good.replace("\"tags\"", "\"paths\""), good.replace("\"雨声\"", "123")).forEach { bad ->
            val store = LocalUserTagStore({ bad }, { error("Must not write") })
            assertNull(store.load())
            assertEquals(UserTagStoreResult.Unavailable, store.edit(known, LocalTagEdit.Rename(tag, "海")))
        }
    }

    @Test fun failedCommitNeverPublishesNewSnapshotOrRetriesImplicitly() {
        val disk = LocalUserTagCodec.encode(tagged)
        var writes = 0
        val store = LocalUserTagStore({ disk }, { writes++; false })
        assertEquals(tagged, store.load())
        val request = LocalTagEdit.Rename(tag, "Quiet")
        assertEquals(UserTagStoreResult.Unavailable, store.edit(known, request))
        assertEquals(UserTagStoreResult.Unavailable, store.edit(known, request))
        assertEquals(1, writes)
        assertEquals(tagged, LocalUserTagCodec.parse(disk))
    }

    @Test fun staleRetainedSelectionNeverCallsTheAtomicWriter() {
        val store = LocalUserTagStore({ LocalUserTagCodec.encode(tagged) }, { error("Must not write") })
        assertEquals(UserTagStoreResult.Rejected(LocalTagIssue.TrackNotRetained),
            store.edit(emptySet(), LocalTagEdit.SetMembership(tag, listOf(song), false)))
        assertEquals(tagged, store.load())
    }
}
