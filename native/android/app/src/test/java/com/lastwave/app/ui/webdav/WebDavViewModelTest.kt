package com.lastwave.app.ui.webdav

import androidx.lifecycle.viewModelScope
import com.google.common.truth.Truth.assertThat
import com.lastwave.app.data.webdav.WebDavConnectionInfo
import com.lastwave.app.data.webdav.WebDavEntry
import com.lastwave.app.data.webdav.WebDavEntryKind
import com.lastwave.app.data.webdav.WebDavFolder
import com.lastwave.app.data.webdav.WebDavPlaylist
import com.lastwave.app.data.webdav.WebDavRepository
import com.lastwave.app.playback.MusicPlayer
import com.lastwave.app.playback.PlayableTrack
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WebDavViewModelTest {
    @Test
    fun playAllUsesOnlyAudioAndTheVideoOpensItsOwnReference() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val repository = mockk<WebDavRepository>()
        val root = "https://example.test/dav/".toHttpUrl()
        val child = WebDavEntry(checkNotNull(root.resolve("live/")), "Live", WebDavEntryKind.FOLDER)
        val song = WebDavEntry(checkNotNull(root.resolve("song.mp3")), "Song", WebDavEntryKind.AUDIO)
        val video = WebDavEntry(checkNotNull(root.resolve("video%20%23.mp4")), "Video", WebDavEntryKind.VIDEO)
        val unknown = WebDavEntry(checkNotNull(root.resolve("other.webm")), "Unknown", WebDavEntryKind.VIDEO_WITH_AUDIO_PLAYBACK)
        val playlist = WebDavPlaylist("test-connection", "My media")
        val folder = WebDavFolder(playlist, root, listOf(child, video, song, unknown))
        coEvery { repository.savedConnection() } returns WebDavConnectionInfo(root.toString(), "", playlist)
        coEvery { repository.browse(null) } returns folder
        val player = mockk<MusicPlayer>(relaxed = true)
        every { player.isCasting } returns false
        val viewModel = WebDavViewModel(repository, player)
        try {
            runCurrent()
            viewModel.open(video)
            verify(exactly = 0) { player.playQueue(any(), any(), any(), any(), any()) }
            assertThat(viewModel.videoReference(video)).isEqualTo("earhaven-webdav://test-connection/dav/video%20%23.mp4")
            assertThat(viewModel.videoReference(song)).isNull()
            viewModel.playAll()
            val queue = mutableListOf<List<PlayableTrack>>()
            verify(exactly = 1) { player.playQueue(capture(queue), 0, "WebDAV", false, false) }
            assertThat(queue.single().map(PlayableTrack::title)).containsExactly("Song")
            viewModel.open(unknown)
            verify(exactly = 1) { player.playQueue(capture(queue), 1, "WebDAV", false, false) }
            assertThat(queue.last().map(PlayableTrack::title)).containsExactly("Song", "Unknown").inOrder()
        } finally {
            viewModel.viewModelScope.cancel()
            Dispatchers.resetMain()
        }
    }

    @Test
    fun videoEntriesExposeTheReferenceUsedByTheConversionEntry() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val repository = mockk<WebDavRepository>()
        val root = "https://example.test/dav/".toHttpUrl()
        val video = WebDavEntry(checkNotNull(root.resolve("video.mp4")), "Video", WebDavEntryKind.VIDEO)
        val playableVideo = WebDavEntry(
            checkNotNull(root.resolve("live.webm")), "Live", WebDavEntryKind.VIDEO_WITH_AUDIO_PLAYBACK,
        )
        val song = WebDavEntry(checkNotNull(root.resolve("song.mp3")), "Song", WebDavEntryKind.AUDIO)
        val folderEntry = WebDavEntry(checkNotNull(root.resolve("sub/")), "Sub", WebDavEntryKind.FOLDER)
        val playlist = WebDavPlaylist("test-connection", "My media")
        val folder = WebDavFolder(playlist, root, listOf(video, playableVideo, song, folderEntry))
        coEvery { repository.savedConnection() } returns WebDavConnectionInfo(root.toString(), "", playlist)
        coEvery { repository.browse(null) } returns folder
        val viewModel = WebDavViewModel(repository, mockk<MusicPlayer>())
        try {
            runCurrent()

            assertThat(viewModel.videoReference(video)).isEqualTo("earhaven-webdav://test-connection/dav/video.mp4")
            assertThat(viewModel.videoReference(playableVideo)).isEqualTo("earhaven-webdav://test-connection/dav/live.webm")
            assertThat(viewModel.videoReference(song)).isNull()
            assertThat(viewModel.videoReference(folderEntry)).isNull()
        } finally {
            viewModel.viewModelScope.cancel()
            Dispatchers.resetMain()
        }
    }

    @Test
    fun returningFromARefreshingFolderCancelsTheRequestAndShowsItsParent() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val repository = mockk<WebDavRepository>()
        val root = "https://example.test/audio/".toHttpUrl()
        val child = WebDavEntry(requireNotNull(root.resolve("live/")), "Live", WebDavEntryKind.FOLDER)
        val playlist = WebDavPlaylist("test-connection", "My audio")
        val rootFolder = WebDavFolder(playlist, root, listOf(child))
        val childFolder = WebDavFolder(playlist, child.url, emptyList())
        val cancelled = CompletableDeferred<Unit>()
        var stallChildRefresh = false
        coEvery { repository.savedConnection() } returns WebDavConnectionInfo(root.toString(), "", playlist)
        coEvery { repository.browse(null) } returns rootFolder
        coEvery { repository.browse(child.url) } coAnswers {
            if (stallChildRefresh) {
                try {
                    awaitCancellation()
                } finally {
                    cancelled.complete(Unit)
                }
            }
            childFolder
        }
        val viewModel = WebDavViewModel(repository, mockk<MusicPlayer>())
        try {
            runCurrent()
            viewModel.open(child)
            runCurrent()
            assertThat(viewModel.state.value.breadcrumbs).containsExactly(child)

            stallChildRefresh = true
            viewModel.refresh()
            runCurrent()
            assertThat(viewModel.state.value.busy).isTrue()
            viewModel.goUp()
            runCurrent()

            assertThat(cancelled.isCompleted).isTrue()
            assertThat(viewModel.state.value.folder).isEqualTo(rootFolder)
            assertThat(viewModel.state.value.breadcrumbs).isEmpty()
            assertThat(viewModel.state.value.busy).isFalse()
        } finally {
            viewModel.viewModelScope.cancel()
            Dispatchers.resetMain()
        }
    }
}
