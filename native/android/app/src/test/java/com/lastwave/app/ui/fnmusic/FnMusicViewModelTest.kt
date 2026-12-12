package com.lastwave.app.ui.fnmusic

import androidx.lifecycle.viewModelScope
import com.google.common.truth.Truth.assertThat
import com.lastwave.app.data.fnmusic.FnMusicConnection
import com.lastwave.app.data.fnmusic.FnMusicPage
import com.lastwave.app.data.fnmusic.FnMusicProblem
import com.lastwave.app.data.fnmusic.FnMusicRepository
import com.lastwave.app.data.fnmusic.FnMusicTrack
import com.lastwave.app.playback.MusicPlayer
import com.lastwave.app.playback.MusicPlayerState
import com.lastwave.app.playback.PlayableTrack
import com.lastwave.app.playback.isFnMusicTrack
import com.lastwave.app.playback.isPrivateRemoteTrack
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class FnMusicViewModelTest {
    private val connection = FnMusicConnection(
        id = "connection-one",
        address = "https://nas.example.test:5667",
        displayName = "Listener",
    )
    private val first = FnMusicTrack("track-one", "Rain", "Listener", "Evening", 74_000)
    private val second = FnMusicTrack("track-two", "Snow", "", null, null)

    @Test
    fun `adding a track appends without replacing the playing queue`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val repository = repository()
        val player = player()
        val viewModel = FnMusicViewModel(repository, player)
        try {
            runCurrent()
            viewModel.addToQueue(first, "Unknown artist")

            val added = mutableListOf<PlayableTrack>()
            verify(exactly = 1) { player.addToQueue(capture(added)) }
            verify(exactly = 0) { player.playNext(any()) }
            verify(exactly = 0) { player.playQueue(any(), any(), any(), any(), any()) }
            assertThat(added.single().playbackUrl).isEqualTo(connection.reference(first.id))
            assertThat(added.single().isFnMusicTrack()).isTrue()
            assertThat(added.single().isPrivateRemoteTrack()).isTrue()
            assertThat(added.single().artist).isEqualTo("Listener")
        } finally {
            viewModel.viewModelScope.cancel()
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `play next queues the track directly after the current one`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val repository = repository()
        val player = player()
        val viewModel = FnMusicViewModel(repository, player)
        try {
            runCurrent()
            viewModel.playNext(second, "Unknown artist")

            val queued = mutableListOf<PlayableTrack>()
            verify(exactly = 1) { player.playNext(capture(queued)) }
            verify(exactly = 0) { player.addToQueue(any()) }
            verify(exactly = 0) { player.playQueue(any(), any(), any(), any(), any()) }
            assertThat(queued.single().playbackUrl).isEqualTo(connection.reference(second.id))
            assertThat(queued.single().artist).isEqualTo("Unknown artist")
        } finally {
            viewModel.viewModelScope.cancel()
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `a failed append can be retried without exposing the server address`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val repository = repository()
        val player = player()
        val queueFailures = MutableSharedFlow<PlayableTrack>(extraBufferCapacity = 1)
        every { player.queueOperationFailures } returns queueFailures
        val viewModel = FnMusicViewModel(repository, player)
        val failures = mutableListOf<FnMusicQueueFailure>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.queueFailure.collect { failures += it }
        }
        try {
            runCurrent()
            viewModel.addToQueue(first, "Unknown artist")
            verify(exactly = 1) { player.addToQueue(any()) }

            // The player reports insertion failures from its own main-thread scope.
            queueFailures.tryEmit(
                PlayableTrack(
                    title = first.title,
                    artist = first.artist,
                    playbackUrl = connection.reference(first.id),
                ),
            )
            runCurrent()
            assertThat(failures.single().problem).isEqualTo(FnMusicProblem.SERVER)

            viewModel.retryQueue()
            verify(exactly = 2) { player.addToQueue(any()) }
        } finally {
            viewModel.viewModelScope.cancel()
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `signing out clears the session and a queue that contains fn music tracks`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val repository = repository()
        val player = player(
            MusicPlayerState(
                queue = listOf(
                    PlayableTrack(title = "Local", artist = "Artist", playbackUrl = "/local/track.flac"),
                    PlayableTrack(
                        title = first.title,
                        artist = first.artist,
                        playbackUrl = connection.reference(first.id),
                    ),
                ),
                currentIndex = 1,
            ),
        )
        val viewModel = FnMusicViewModel(repository, player)
        try {
            runCurrent()
            viewModel.signOut()
            runCurrent()

            verify(atLeast = 1) { player.stopAndClear(clearSession = true) }
            coVerify(exactly = 1) { repository.disconnect() }
            assertThat(viewModel.state.value.connection).isNull()
            assertThat(viewModel.state.value.signedIn).isFalse()
        } finally {
            viewModel.viewModelScope.cancel()
            Dispatchers.resetMain()
        }
    }

    private fun repository(): FnMusicRepository {
        val repository = mockk<FnMusicRepository>(relaxed = true)
        coEvery { repository.connection() } returns connection
        coEvery { repository.tracks(null, 1) } returns FnMusicPage(listOf(first, second), total = 2)
        return repository
    }

    private fun player(state: MusicPlayerState = MusicPlayerState()): MusicPlayer {
        val player = mockk<MusicPlayer>(relaxed = true)
        every { player.isCasting } returns false
        every { player.state } returns MutableStateFlow(state)
        every { player.queueOperationFailures } returns MutableSharedFlow()
        return player
    }
}
