package com.earhaven.rebuild

import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class SourcesStateTest {
    private fun key(value: String) = checkNotNull(SourceKey.parse(value))
    private val endpoint = key("sourceA")
    private val root = SourceNode(endpoint, key("root"))
    private val child = SourceNode(endpoint, key("child"))
    private val file = SourceNode(endpoint, key("file"))
    private val group = SourceEntry(child, "Album", SourceEntryKind.Folder)
    private val audio = SourceEntry(file, "Demo", SourceEntryKind.File)
    private val source = SourceEndpoint(root, "Library")

    private fun open(session: UUID = UUID(0, 1)): SourcesState = reduceSources(
        reduceSources(SourcesState(session), SourcesAction.Open), SourcesAction.SelectEndpoint(source))
    private fun loaded(state: SourcesState, listing: SourceListing): SourcesState = reduceSources(state,
        SourcesAction.Receive(checkNotNull(state.pending), SourceResponse.Listed(listing)))
    private fun current(state: SourcesState) = (state.route as SourceRoute.Directory).current.status

    @Test fun emptyRequiresConfirmation() {
        val complete = current(loaded(open(), SourceListing(root, emptyList(), true))) as SourceDirectoryStatus.Ready
        val missing = current(loaded(open(), SourceListing(root, emptyList(), false))) as SourceDirectoryStatus.Ready
        val skipped = current(loaded(open(), SourceListing(root, emptyList(), true, 1))) as SourceDirectoryStatus.Ready
        assertTrue(complete.listing.confirmedEmpty)
        assertFalse(missing.listing.confirmedEmpty)
        assertFalse(skipped.listing.confirmedEmpty)
    }

    @Test fun retryKeepsOnlyLastSameDirectoryPage() {
        val listing = SourceListing(root, listOf(group), true)
        val loaded = loaded(open(), listing)
        val first = reduceSources(loaded, SourcesAction.Retry)
        val failed = reduceSources(first, SourcesAction.Receive(checkNotNull(first.pending), SourceResponse.Failed(SourceFailure.Offline)))
        assertEquals(SourceDirectoryStatus.Failed(SourceFailure.Offline, listing), current(failed))
        assertEquals(failed, reduceSources(failed, SourcesAction.EnterFolder(child.id)))
        val second = reduceSources(failed, SourcesAction.Retry)
        assertTrue(checkNotNull(second.pending).generation > checkNotNull(first.pending).generation)
        assertEquals(second, reduceSources(second, SourcesAction.Receive(checkNotNull(first.pending), SourceResponse.Listed(listing))))
        val replacement = SourceEndpoint(SourceNode(key("newSource"), key("root")), "New source")
        val switched = reduceSources(second, SourcesAction.SelectEndpoint(replacement))
        assertEquals(replacement.root, switched.pending?.node)
        assertNull((current(switched) as SourceDirectoryStatus.Loading).previous)
        assertEquals(switched, reduceSources(switched, SourcesAction.Receive(checkNotNull(second.pending), SourceResponse.Listed(listing))))
    }

    @Test fun hostIdentityAndParsedScopeMustBothMatch() {
        val first = open(UUID(0, 1))
        val second = open(UUID(0, 2))
        assertEquals(first.pending?.generation, second.pending?.generation)
        val payload = SourceResponse.Listed(SourceListing(root, listOf(group), true))
        assertEquals(second, reduceSources(second, SourcesAction.Receive(checkNotNull(first.pending), payload)))
        assertEquals(second, reduceSources(second, SourcesAction.Receive(checkNotNull(second.pending).copy(node = child), payload)))
        assertEquals(SourceDirectoryStatus.Failed(SourceFailure.InvalidListing, null),
            current(loaded(second, SourceListing(child, emptyList(), true))))
    }

    @Test fun backAndCloseAreLocalAndIgnoreLateResults() {
        val parent = loaded(open(), SourceListing(root, listOf(group, audio), true))
        assertEquals(parent, reduceSources(parent, SourcesAction.EnterFolder(file.id)))
        val pendingChild = reduceSources(parent, SourcesAction.EnterFolder(child.id))
        val old = checkNotNull(pendingChild.pending)
        assertEquals(child, old.node)
        val back = reduceSources(pendingChild, SourcesAction.Back)
        assertEquals(parent.route, back.route)
        assertNull(back.pending)
        val closed = reduceSources(back, SourcesAction.Close)
        assertEquals(SourceRoute.Closed, closed.route)
        val reopened = reduceSources(reduceSources(closed, SourcesAction.Open), SourcesAction.SelectEndpoint(source))
        assertTrue(checkNotNull(reopened.pending).generation > old.generation)
        assertEquals(reopened, reduceSources(reopened, SourcesAction.Receive(old, SourceResponse.Failed(SourceFailure.Offline))))
        val index = reduceSources(reopened, SourcesAction.Back)
        assertEquals(SourceRoute.Index, index.route)
        assertEquals(SourceRoute.Closed, reduceSources(index, SourcesAction.Back).route)
    }

    @Test fun validatesAdapterRowsAndCopiesIntoState() {
        val bad = group.copy(node = SourceNode(key("otherSource"), group.node.id))
        listOf(listOf(bad), listOf(group, group), List(MAX_SOURCE_ROWS + 1) { group }).forEach { rows ->
            val failed = loaded(open(), SourceListing(root, rows, true))
            assertEquals(SourceDirectoryStatus.Failed(SourceFailure.InvalidListing, null), current(failed))
        }
        val external = mutableListOf(group)
        val verified = loaded(open(), SourceListing(root, external, true))
        external.clear()
        assertEquals(listOf(group), (current(verified) as SourceDirectoryStatus.Ready).listing.entries)
    }

    @Test fun generationNeverWraps() {
        val index = SourcesState(UUID(0, 1), SourceRoute.Index, Long.MAX_VALUE)
        val capped = reduceSources(index, SourcesAction.SelectEndpoint(source))
        assertNull(capped.pending)
        assertEquals(SourceDirectoryStatus.Failed(SourceFailure.Limit, null), current(capped))
    }
}
