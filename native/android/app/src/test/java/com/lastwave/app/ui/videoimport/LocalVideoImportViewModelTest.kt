package com.lastwave.app.ui.videoimport

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.google.common.truth.Truth.assertThat
import com.lastwave.app.R
import com.lastwave.app.data.download.DirectDownloadMedia
import com.lastwave.app.data.download.DirectDownloadRepository
import com.lastwave.app.data.download.DirectDownloadStatus
import com.lastwave.app.data.download.DirectDownloadTask
import com.lastwave.app.data.download.DirectMediaKind
import com.lastwave.app.data.generate.GeneratedTrack
import com.lastwave.app.data.videoimport.VideoAudioImporter
import com.lastwave.app.data.videoimport.VideoAudioSource
import com.lastwave.app.data.videoimport.VideoCoverFrame
import com.lastwave.app.playback.MusicPlayer
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE, application = Application::class)
class LocalVideoImportViewModelTest {
    private val dispatcher = UnconfinedTestDispatcher()
    private val importer = mockk<VideoAudioImporter>()
    private val downloads = mockk<DirectDownloadRepository>()
    private val player = mockk<MusicPlayer>()
    private val source = Uri.parse("content://downloads/11")
    private val task = DirectDownloadTask(
        "task", "Video", "example.test", DirectDownloadStatus.COMPLETE,
        media = DirectDownloadMedia(DirectMediaKind.VIDEO, "video/mp4", "mp4", canImportVideo = true),
        imported = true,
        importKey = "task-attempt-11",
    )
    private val frame = VideoCoverFrame(500L, mockk<Bitmap>())
    private val video = VideoAudioSource(source, "Video", 1_000L, listOf(frame), frame)
    private lateinit var viewModel: LocalVideoImportViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        coEvery { downloads.completed(task.id) } returns (task to source)
        coEvery { downloads.markImported(task.id, task.importKey) } returns Unit
    }

    @After
    fun tearDown() {
        viewModel.viewModelScope.cancel()
        Dispatchers.resetMain()
    }

    @Test
    fun existingDownloadEditsTheCurrentCoverWithoutReimportingOrOpeningThePlayer() = runTest(dispatcher) {
        val saved = GeneratedTrack("Renamed", "", artworkUrl = "file:///old.jpg", url = "/local/video.mp4", isVideo = true)
        val updated = saved.copy(artworkUrl = "file:///new.jpg")
        coEvery { importer.inspectForImport(source) } returns video.copy(title = saved.name, savedTrack = saved)
        coEvery { importer.saveVideoCover(saved.url, frame.bitmap) } returns updated
        every { player.updateLocalVideoArtwork(updated.url, updated.artworkUrl) } returns Unit
        openDownload()

        assertThat(viewModel.state.value.editing).isTrue()
        assertThat(viewModel.state.value.video?.title).isEqualTo(saved.name)
        assertThat(viewModel.state.value.cover).isNull()
        viewModel.save()
        coVerify(exactly = 0) { importer.saveVideoCover(any(), any()) }

        viewModel.selectFrame(frame)
        viewModel.save()

        assertThat(viewModel.state.value.result).isEqualTo(updated)
        assertThat(viewModel.state.value.editing).isTrue()
        assertThat(viewModel.shouldReopenPlayerAfterEdit()).isFalse()
        coVerify(exactly = 1) { importer.saveVideoCover(saved.url, frame.bitmap) }
        coVerify(exactly = 0) { importer.importVideo(any(), any()) }
        verify(exactly = 1) { player.updateLocalVideoArtwork(updated.url, updated.artworkUrl) }
    }

    @Test
    fun aDownloadedVideoWhoseLibraryEntryWasRemovedCanBeImportedAgain() = runTest(dispatcher) {
        val imported = GeneratedTrack("Video", "", artworkUrl = "file:///new.jpg", url = "/local/video.mp4", isVideo = true)
        coEvery { importer.inspectForImport(source) } returns video
        coEvery { importer.importVideo(any(), frame.bitmap) } returns imported
        every { player.updateLocalVideoArtwork(imported.url, imported.artworkUrl) } returns Unit
        openDownload()

        assertThat(viewModel.state.value.editing).isFalse()
        assertThat(viewModel.state.value.cover?.automatic).isTrue()
        viewModel.save()

        assertThat(viewModel.state.value.result).isEqualTo(imported)
        assertThat(viewModel.state.value.editing).isFalse()
        coVerify(exactly = 1) { importer.importVideo(any(), frame.bitmap) }
        coVerify(exactly = 1) { downloads.markImported(task.id, task.importKey) }
        coVerify(exactly = 0) { importer.saveVideoCover(any(), any()) }
    }

    @Test
    fun failedCoverSaveKeepsTheSelectionAndCanRetryForTheSameDownloadAttempt() = runTest(dispatcher) {
        val saved = GeneratedTrack("Video", "", artworkUrl = "file:///old.jpg", url = "/local/video.mp4", isVideo = true)
        val updated = saved.copy(artworkUrl = "file:///new.jpg")
        coEvery { importer.inspectForImport(source) } returns video.copy(savedTrack = saved)
        coEvery { importer.saveVideoCover(saved.url, frame.bitmap) } throws IOException("Disk write failed") andThen updated
        every { player.updateLocalVideoArtwork(updated.url, updated.artworkUrl) } returns Unit
        openDownload()
        viewModel.selectFrame(frame)

        viewModel.save()

        assertThat(viewModel.state.value.error).isEqualTo(R.string.local_video_save_failed)
        assertThat(viewModel.state.value.cover?.bitmap).isSameInstanceAs(frame.bitmap)
        assertThat(viewModel.state.value.busy).isFalse()
        coVerify(exactly = 0) { downloads.markImported(any(), any()) }

        viewModel.save()

        assertThat(viewModel.state.value.result).isEqualTo(updated)
        coVerify(exactly = 1) { downloads.markImported(task.id, task.importKey) }
    }

    private fun openDownload() {
        viewModel = LocalVideoImportViewModel(
            RuntimeEnvironment.getApplication(), importer, mockk(), downloads, player,
            SavedStateHandle(mapOf("download" to task.id)),
        )
    }
}
