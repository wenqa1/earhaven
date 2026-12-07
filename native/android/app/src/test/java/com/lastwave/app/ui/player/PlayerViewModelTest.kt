package com.lastwave.app.ui.player

import android.content.Context
import androidx.lifecycle.viewModelScope
import com.lastwave.app.R
import com.lastwave.app.data.local.MiscSettings
import com.lastwave.app.data.localmusic.LocalOfflineRepository
import com.lastwave.app.data.playlist.PlaylistRepository
import com.lastwave.app.data.playlist.PlaylistTrackWrite
import com.lastwave.app.data.playlist.SavedPlaylist
import com.lastwave.app.data.ytmusic.YtConnection
import com.lastwave.app.playback.MusicPlayer
import com.lastwave.app.playback.MusicPlayerState
import com.lastwave.app.playback.PlayableTrack
import com.lastwave.app.playback.PlaybackChromeState
import com.lastwave.app.playback.PlaybackProgressState
import com.lastwave.app.playback.QueueRemovalUndo
import com.lastwave.app.playback.ZeroVolumePlaybackObserver
import com.lastwave.app.playback.queueRemovalUndo
import com.lastwave.app.playback.toGeneratedTrack
import com.lastwave.app.util.AppLocaleManager
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import java.io.FileNotFoundException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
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
class PlayerViewModelTest {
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

    @Test
    fun submittedPlaylistStillSavesAfterItsFormCloses() = runTest {
        val player = mockk<MusicPlayer> {
            every { state } returns MutableStateFlow(MusicPlayerState())
        }
        val playlists = mockk<PlaylistRepository> {
            every { changes } returns MutableSharedFlow()
        }
        val finishWrite = CompletableDeferred<Unit>()
        coEvery { playlists.createCustomWithTrack("Road Trip", any()) } coAnswers {
            finishWrite.await()
            PlaylistTrackWrite(mockk(), added = true)
        }
        val context = mockk<Context> {
            every { getString(R.string.earhaven_playlist_track_added) } returns "Added"
        }
        mockkObject(AppLocaleManager.Companion)
        every { AppLocaleManager.wrap(context) } returns context
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val viewModel = createViewModel(player, context, playlists)
        try {
            val form = launch { viewModel.createPlaylistAndAdd("Road Trip", PlayableTrack("Tone", "Test")) }
            runCurrent()
            coVerify(exactly = 1) { playlists.createCustomWithTrack("Road Trip", any()) }
            form.cancelAndJoin()
            finishWrite.complete(Unit)
            runCurrent()

            assertEquals("Added", viewModel.toastMessage.first())
        } finally {
            viewModel.viewModelScope.cancel()
            Dispatchers.resetMain()
            unmockkObject(AppLocaleManager.Companion)
        }
    }

    @Test
    fun failedOfflinePlaylistSaveReportsTheMissingTrackAfterItsFormCloses() = runTest {
        val track = PlayableTrack("Tone", "Test", playbackUrl = "content://test/tone")
        val player = mockk<MusicPlayer> {
            every { state } returns MutableStateFlow(MusicPlayerState())
        }
        val offline = mockk<LocalOfflineRepository> {
            every { playlists } returns MutableStateFlow(emptyList())
        }
        val finishWrite = CompletableDeferred<Unit>()
        coEvery { offline.createPlaylist("Road Trip", listOf("content://test/tone")) } coAnswers {
            finishWrite.await()
            throw FileNotFoundException()
        }
        val context = mockk<Context> {
            every { getString(R.string.local_unavailable_track) } returns "Track unavailable"
        }
        mockkObject(AppLocaleManager.Companion)
        every { AppLocaleManager.wrap(context) } returns context
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val viewModel = createViewModel(player, context, offline = offline)
        try {
            val form = launch { viewModel.createOfflinePlaylistAndAdd("Road Trip", track) }
            runCurrent()
            coVerify(exactly = 1) { offline.createPlaylist("Road Trip", listOf("content://test/tone")) }
            form.cancelAndJoin()
            finishWrite.complete(Unit)
            runCurrent()

            assertEquals("Track unavailable", viewModel.toastMessage.first())
        } finally {
            viewModel.viewModelScope.cancel()
            Dispatchers.resetMain()
            unmockkObject(AppLocaleManager.Companion)
        }
    }

    @Test
    fun confirmedDuplicateWritesToTheSelectedPlaylistAndSurfacesFailureForRetry() = runTest {
        val player = mockk<MusicPlayer> {
            every { state } returns MutableStateFlow(MusicPlayerState())
        }
        val playlists = mockk<PlaylistRepository> {
            every { changes } returns MutableSharedFlow()
        }
        val failure = IllegalStateException("database is read-only")
        coEvery { playlists.addTrackWithResult(42L, any(), allowDuplicate = true) } throws failure andThen
            PlaylistTrackWrite(mockk(), added = true)
        val context = mockk<Context> {
            every { getString(R.string.earhaven_playlist_track_added) } returns "Added"
        }
        mockkObject(AppLocaleManager.Companion)
        every { AppLocaleManager.wrap(context) } returns context
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val viewModel = createViewModel(player, context, playlists)
        try {
            val track = PlayableTrack("Tone", "Test")
            val failedWrite = runCatching {
                viewModel.createPlaylistAndAdd("Road Trip", track, 42L, allowDuplicate = true)
            }
            assertEquals(failure, failedWrite.exceptionOrNull())

            viewModel.createPlaylistAndAdd("Road Trip", track, 42L, allowDuplicate = true)

            assertEquals("Added", viewModel.toastMessage.first())
            coVerify(exactly = 2) { playlists.addTrackWithResult(42L, any(), allowDuplicate = true) }
            coVerify(exactly = 0) { playlists.createCustomWithTrack(any(), any()) }
        } finally {
            viewModel.viewModelScope.cancel()
            Dispatchers.resetMain()
            unmockkObject(AppLocaleManager.Companion)
        }
    }

    @Test
    fun alreadyPresentTrackIsNotReportedAsAdded() = runTest {
        val track = PlayableTrack("Tone", "Test")
        val player = mockk<MusicPlayer> {
            every { state } returns MutableStateFlow(MusicPlayerState())
        }
        val existingPlaylist = mockk<SavedPlaylist> {
            every { tracks } returns listOf(track.toGeneratedTrack())
        }
        val playlists = mockk<PlaylistRepository> {
            every { changes } returns MutableSharedFlow()
        }
        coEvery { playlists.addTrackWithResult(42L, any(), allowDuplicate = false) } returns
            PlaylistTrackWrite(existingPlaylist, added = false)
        val context = mockk<Context> {
            every { getString(R.string.earhaven_playlist_already_added) } returns "Already added"
        }
        mockkObject(AppLocaleManager.Companion)
        every { AppLocaleManager.wrap(context) } returns context
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val viewModel = createViewModel(player, context, playlists)
        try {
            viewModel.createPlaylistAndAdd("Road Trip", track, 42L)
            assertEquals("Already added", viewModel.toastMessage.first())
        } finally {
            viewModel.viewModelScope.cancel()
            runCurrent()
            Dispatchers.resetMain()
            unmockkObject(AppLocaleManager.Companion)
        }
    }

    private fun createViewModel(
        player: MusicPlayer,
        context: Context = mockk(),
        repository: PlaylistRepository = mockk { every { changes } returns MutableSharedFlow() },
        offline: LocalOfflineRepository = mockk { every { playlists } returns MutableStateFlow(emptyList()) },
    ): PlayerViewModel {
        every { player.chromeState } returns MutableStateFlow(PlaybackChromeState())
        every { player.progressState } returns MutableStateFlow(PlaybackProgressState())
        every { player.restoreSessionIfNeeded() } returns false
        val volumeObserver = mockk<ZeroVolumePlaybackObserver>()
        every { volumeObserver.playBlockedAtZeroVolume } returns MutableSharedFlow()
        every { player.zeroVolumePlaybackObserver } returns volumeObserver
        return PlayerViewModel(
            context = context,
            player = player,
            playlistRepository = repository,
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
            localOfflineRepository = offline,
        )
    }
}
