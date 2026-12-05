package com.lastwave.app.playback

import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
@androidx.annotation.OptIn(UnstableApi::class)
@OptIn(ExperimentalCoroutinesApi::class)
class QueueRemovalUndoTest {
    private val playing = PlayableTrack("Playing", "Artist", videoId = "playing")
    private val removed = PlayableTrack("Removed", "Artist", videoId = "removed")
    private val unresolved = PlayableTrack("Up next", "Artist")

    @Test
    fun resolutionPreservesEntryWhenMimeDurationArtworkAndMediaIdChange() = runTest {
        val currentItem = playing.toMediaItem()
        val removedItem = removed.toMediaItem()
        val unresolvedItem = unresolved.toMediaItem()
        val initial = MusicPlayerState(
            current = playing,
            queue = listOf(playing, removed, unresolved),
            queueEntryIds = listOfNotNull(currentItem.queueEntryId, removedItem.queueEntryId, unresolvedItem.queueEntryId),
            currentIndex = 0,
        )
        val undo = requireNotNull(initial.queueRemovalUndo(1))
        val state = MutableStateFlow(initial.copy(
            queue = listOf(playing, unresolved),
            queueEntryIds = undo.remainingEntryIds,
        ))
        val releaseResolution = CompletableDeferred<Unit>()
        val resolution = launch {
            releaseResolution.await()
            val resolvedItem = unresolved.copy(
                videoId = "learned",
                artworkUrl = "https://example.test/artwork.jpg",
                playbackMimeType = "audio/webm",
                durationMs = 120_000,
            ).toMediaItem().withQueueEntryIdFrom(unresolvedItem)
            val resolvedTrack = resolvedItem.toPlayableTrack()
            state.value = state.value.copy(
                current = resolvedTrack,
                queue = listOf(playing, resolvedTrack),
                queueEntryIds = listOfNotNull(currentItem.queueEntryId, resolvedItem.queueEntryId),
                currentIndex = 1,
            )
        }
        val waiting = async { undo.awaitQueue(state) { resolution } }
        runCurrent()
        assertFalse(waiting.isCompleted)

        releaseResolution.complete(Unit)
        assertTrue(waiting.await())
        assertEquals(removed, undo.track)
        assertEquals(1, undo.index)
        assertEquals("learned", state.value.current?.videoId)
        assertEquals("audio/webm", state.value.current?.playbackMimeType)
        assertEquals(120_000L, state.value.current?.durationMs)
        assertEquals("https://example.test/artwork.jpg", state.value.current?.artworkUrl)
        val reinserted = undo.track.toMediaItem(queueEntryId = undo.entryId)
        assertEquals(removedItem.queueEntryId, reinserted.queueEntryId)
    }

    @Test
    fun identicalTracksHaveDistinctEntriesAndSwappingThemInvalidatesUndo() {
        val first = playing.toMediaItem()
        val second = playing.toMediaItem()
        val deleted = removed.toMediaItem()
        assertEquals(first.mediaId, second.mediaId)
        assertNotEquals(first.queueEntryId, second.queueEntryId)

        val initial = MusicPlayerState(
            queue = listOf(playing, removed, playing),
            queueEntryIds = listOfNotNull(first.queueEntryId, deleted.queueEntryId, second.queueEntryId),
            queueGeneration = 8L,
        )
        val undo = requireNotNull(initial.queueRemovalUndo(1))
        val remaining = initial.copy(queue = listOf(playing, playing), queueEntryIds = undo.remainingEntryIds)
        assertTrue(undo.canRestore(remaining))
        assertFalse(undo.canRestore(remaining.copy(queueEntryIds = remaining.queueEntryIds.reversed())))
        assertFalse(undo.canRestore(remaining.copy(queueGeneration = 9L)))
        assertFalse(undo.canRestore(remaining.copy(isCasting = true)))
    }

    @Test
    fun clearingQueueWhileResolutionWaitsPreventsUndo() = runTest {
        val undo = requireNotNull(MusicPlayerState(
            queue = listOf(playing, removed, unresolved),
            queueEntryIds = listOf(10L, 20L, 30L),
        ).queueRemovalUndo(1))
        val state = MutableStateFlow(MusicPlayerState(
            queue = listOf(playing, unresolved),
            queueEntryIds = undo.remainingEntryIds,
        ))
        val selection = CompletableDeferred<Unit>()
        val waiting = async { undo.awaitQueue(state) { selection } }
        runCurrent()
        assertFalse(waiting.isCompleted)

        state.value = state.value.copy(queue = listOf(playing), queueEntryIds = listOf(10L))
        runCurrent()
        assertTrue(waiting.isCompleted)
        assertFalse(waiting.await())
        assertFalse(selection.isCompleted)
        selection.complete(Unit)
    }

    @Test
    fun standbyQueueRejectsAReorderBeyondTheNextTrack() {
        val first = playing.toMediaItem()
        val next = unresolved.toMediaItem()
        val firstDuplicate = removed.toMediaItem()
        val secondDuplicate = removed.toMediaItem()
        val standbyItems = listOf(first, next, firstDuplicate, secondDuplicate)
        val standby = mockk<Player>()
        every { standby.mediaItemCount } returns standbyItems.size
        every { standby.getMediaItemAt(any()) } answers { standbyItems[firstArg<Int>()] }

        val live = mockk<Player>()
        var liveItems = standbyItems
        every { live.mediaItemCount } returns liveItems.size
        every { live.getMediaItemAt(any()) } answers { liveItems[firstArg<Int>()] }

        assertTrue(standby.matchesQueueEntries(live))
        liveItems = listOf(first, next, secondDuplicate, firstDuplicate)
        assertFalse(standby.matchesQueueEntries(live))
    }

    @Test
    fun streamSwapRejectsAnOldIndexAndAnIdenticalReplacement() {
        val initial = playing.toMediaItem()
        val duplicate = playing.toMediaItem()
        val player = mockk<Player>()
        var currentIndex = 0
        var item = initial
        every { player.currentMediaItemIndex } answers { currentIndex }
        every { player.currentMediaItem } answers { item }
        val entryId = requireNotNull(initial.queueEntryId)

        assertTrue(player.isCurrentQueueEntry(0, entryId))
        currentIndex = 1
        assertFalse(player.isCurrentQueueEntry(0, entryId))
        currentIndex = 0
        item = duplicate
        assertEquals(initial.mediaId, item.mediaId)
        assertFalse(player.isCurrentQueueEntry(0, entryId))
    }

    @Test
    fun unresolvedSelectionTimesOutWithoutCancellingPlayback() = runTest {
        val initial = MusicPlayerState(queue = listOf(playing, removed), queueEntryIds = listOf(10L, 20L))
        val undo = requireNotNull(initial.queueRemovalUndo(1))
        val state = MutableStateFlow(MusicPlayerState(queue = listOf(playing), queueEntryIds = listOf(10L)))
        val selection = CompletableDeferred<Unit>()
        val waiting = async { undo.awaitQueue(state) { selection } }
        advanceTimeBy(46_000)
        assertFalse(waiting.await())
        assertFalse(selection.isCancelled)
        selection.complete(Unit)
    }
}
