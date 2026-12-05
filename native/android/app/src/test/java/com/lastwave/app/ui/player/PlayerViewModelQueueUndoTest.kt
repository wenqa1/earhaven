package com.lastwave.app.ui.player

import androidx.lifecycle.viewModelScope
import com.lastwave.app.data.local.MiscSettings
import com.lastwave.app.data.ytmusic.YtConnection
import com.lastwave.app.playback.MusicPlayer
import com.lastwave.app.playback.MusicPlayerState
import com.lastwave.app.playback.PlayableTrack
import com.lastwave.app.playback.PlaybackChromeState
import com.lastwave.app.playback.PlaybackProgressState
import com.lastwave.app.playback.QueueRemovalUndo
import com.lastwave.app.playback.ZeroVolumePlaybackObserver
import com.lastwave.app.playback.queueRemovalUndo
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PlayerViewModelQueueUndoTest {
    @Test
    fun acceptedUndoOutlivesQueueScreenAndRestoresOriginalPosition() = runTest {
        val selected = PlayableTrack("Selected", "Artist")
        val removed = PlayableTrack("Removed", "Artist")
        val playing = PlayableTrack("Playing", "Artist")
        val original = MusicPlayerState(
            current = playing,
            queue = listOf(playing, removed, selected),
            currentIndex = 0,
            queueEntryIds = listOf(10L, 20L, 30L),
        )
        val undo = requireNotNull(original.queueRemovalUndo(1))
        val state = MutableStateFlow(original.copy(
            current = selected,
            queue = listOf(playing, selected),
            currentIndex = 1,
            queueEntryIds = undo.remainingEntryIds,
        ))
        val releaseResolution = CompletableDeferred<Unit>()
        val player = mockk<MusicPlayer>()
        every { player.state } returns state
        coEvery { player.restoreQueueItem(undo) } coAnswers {
            if (!firstArg<QueueRemovalUndo>().awaitQueue(state) { releaseResolution }) {
                false
            } else {
                val current = state.value
                state.value = current.copy(
                    queue = current.queue.toMutableList().apply { add(undo.index, undo.track) },
                    queueEntryIds = current.queueEntryIds.toMutableList().apply { add(undo.index, undo.entryId) },
                    currentIndex = current.currentIndex + 1,
                )
                true
            }
        }

        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val viewModel = createViewModel(player)
        try {
            val result = async { viewModel.queueUndoResult.first() }
            val queueScreen = launch {
                viewModel.undoQueueRemoval(undo)
                viewModel.restoringQueueRemoval.collect { }
            }
            runCurrent()
            assertEquals(undo, viewModel.restoringQueueRemoval.value)
            assertFalse(result.isCompleted)
            queueScreen.cancel()

            releaseResolution.complete(Unit)
            assertTrue(result.await())
            assertEquals(original.queue, state.value.queue)
            assertEquals(original.queueEntryIds, state.value.queueEntryIds)
            assertEquals(selected, state.value.current)
            assertEquals(2, state.value.currentIndex)
            assertNull(viewModel.restoringQueueRemoval.value)
            coVerify(exactly = 1) { player.restoreQueueItem(undo) }
        } finally {
            viewModel.viewModelScope.cancel()
            Dispatchers.resetMain()
        }
    }

    @Test
    fun rejectedUndoReportsFailureAfterPlaybackChanges() = runTest {
        val selected = PlayableTrack("Selected", "Artist")
        val removed = PlayableTrack("Removed", "Artist")
        val original = MusicPlayerState(
            queue = listOf(removed, selected),
            queueEntryIds = listOf(10L, 20L),
        )
        val undo = requireNotNull(original.queueRemovalUndo(0))
        val state = MutableStateFlow(original.copy(queue = listOf(selected), queueEntryIds = undo.remainingEntryIds))
        val releaseResolution = CompletableDeferred<Unit>()
        val player = mockk<MusicPlayer>()
        every { player.state } returns state
        coEvery { player.restoreQueueItem(undo) } coAnswers { undo.awaitQueue(state) { releaseResolution } }

        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val viewModel = createViewModel(player)
        try {
            viewModel.undoQueueRemoval(undo)
            runCurrent()
            val replaced = state.value.copy(queueGeneration = state.value.queueGeneration + 1)
            state.value = replaced
            releaseResolution.complete(Unit)
            runCurrent()
            assertFalse(viewModel.queueUndoResult.first())
            assertEquals(replaced, state.value)
            assertNull(viewModel.restoringQueueRemoval.value)
        } finally {
            viewModel.viewModelScope.cancel()
            Dispatchers.resetMain()
        }
    }

    private fun createViewModel(player: MusicPlayer): PlayerViewModel {
        every { player.chromeState } returns MutableStateFlow(PlaybackChromeState())
        every { player.progressState } returns MutableStateFlow(PlaybackProgressState())
        every { player.restoreSessionIfNeeded() } returns false
        val volumeObserver = mockk<ZeroVolumePlaybackObserver>()
        every { volumeObserver.snackbarEvent } returns MutableSharedFlow()
        every { player.zeroVolumePlaybackObserver } returns volumeObserver
        return PlayerViewModel(
            context = mockk(),
            player = player,
            playlistRepository = mockk { every { changes } returns MutableSharedFlow() },
            lyricsRepository = mockk(),
            canvasRepository = mockk(),
            settingsPreferences = mockk { every { settings } returns MutableStateFlow(MiscSettings()) },
            navigator = mockk { every { events } returns MutableSharedFlow() },
            genreExplorer = mockk(),
            mixLauncher = mockk(),
            ytMusicLibraryManager = mockk { every { playlists } returns MutableStateFlow(emptyList()) },
            trackLikeController = mockk {
                every { likedTrackKeys } returns MutableStateFlow(emptySet())
                every { youTubeConnection } returns MutableStateFlow(YtConnection.DISCONNECTED)
            },
            downloadManager = mockk { every { downloads } returns MutableStateFlow(emptyMap()) },
            routeNavigator = mockk(),
            localMusicLibrary = mockk(),
            localOfflineRepository = mockk { every { playlists } returns MutableStateFlow(emptyList()) },
        )
    }
}
