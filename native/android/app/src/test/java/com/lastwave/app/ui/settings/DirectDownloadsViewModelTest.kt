package com.lastwave.app.ui.settings

import android.app.Application
import android.net.Uri
import com.google.common.truth.Truth.assertThat
import com.lastwave.app.R
import com.lastwave.app.data.download.DirectDownloadMedia
import com.lastwave.app.data.download.DirectDownloadRepository
import com.lastwave.app.data.download.DirectDownloadStatus
import com.lastwave.app.data.download.DirectDownloadTask
import com.lastwave.app.data.download.DirectMediaKind
import com.lastwave.app.data.generate.GeneratedTrack
import com.lastwave.app.data.localmusic.LocalMusicLibrary
import com.lastwave.app.data.videoimport.VideoAudioConversion
import com.lastwave.app.playback.MusicPlayer
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeoutOrNull
import androidx.lifecycle.viewModelScope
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
class DirectDownloadsViewModelTest {
    private val dispatcher = UnconfinedTestDispatcher()
    private val repository = mockk<DirectDownloadRepository>()
    private val library = mockk<LocalMusicLibrary>()
    private val player = mockk<MusicPlayer>(relaxed = true)
    private val conversion = mockk<VideoAudioConversion>(relaxed = true)
    private val source = Uri.parse("content://downloads/11")
    private val task = DirectDownloadTask("task", "Song", "example.test", DirectDownloadStatus.COMPLETE,
        media = DirectDownloadMedia(DirectMediaKind.AUDIO, "audio/mpeg", "mp3"), importKey = "task-attempt-11")
    private val tasks = MutableStateFlow(listOf(task))
    private lateinit var viewModel: DirectDownloadsViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        every { repository.observeTasks() } returns tasks
        coEvery { repository.tasks() } answers { tasks.value }
        coEvery { repository.completed(task.id) } returns (task to source)
        coEvery { repository.markImported(task.id, task.importKey) } returns Unit
        viewModel = DirectDownloadsViewModel(RuntimeEnvironment.getApplication(), repository, library, player, conversion)
        viewModel.observe()
    }

    @After
    fun tearDown() {
        viewModel.viewModelScope.cancel()
        Dispatchers.resetMain()
    }

    @Test
    fun blockedRetryShowsFeedbackOnTheOriginalCardAndClearsItOnRetry() = runTest(dispatcher) {
        val failed = task.copy(status = DirectDownloadStatus.FAILED, media = null)
        val active = failed.copy(id = "replacement", status = DirectDownloadStatus.RUNNING)
        tasks.value = listOf(active, failed)
        coEvery { repository.retry(failed.id) } returns active.id

        viewModel.retry(failed.id)

        assertThat(viewModel.state.value.retryBlockedId).isEqualTo(failed.id)
        assertThat(viewModel.state.value.error).isNull()
        assertThat(viewModel.state.value.busyId).isNull()

        tasks.value = listOf(failed)
        coEvery { repository.retry(failed.id) } returns failed.id
        viewModel.retry(failed.id)
        assertThat(viewModel.state.value.retryBlockedId).isNull()
    }

    @Test
    fun savePickerIsPreparedWithoutHoldingAnActionLockOrWaitingForRefresh() = runTest(dispatcher) {
        val blockedRefresh = CompletableDeferred<List<DirectDownloadTask>>()
        coEvery { repository.tasks() } coAnswers { blockedRefresh.await() }
        val event = async { viewModel.events.first() }

        viewModel.prepareSave(task.id)

        assertThat(event.await()).isEqualTo(DirectDownloadEvent.Save(task.id, "Song.mp3"))
        assertThat(viewModel.state.value.busyId).isNull()
        coVerify(exactly = 0) { repository.tasks() }
    }

    @Test
    fun stoppingThePageStopsPollingAndReturningRefreshesTheTasks() = runTest(dispatcher) {
        assertThat(tasks.subscriptionCount.value).isEqualTo(1)
        viewModel.stopObserving()
        assertThat(tasks.subscriptionCount.value).isEqualTo(0)
        tasks.value = emptyList()
        assertThat(viewModel.state.value.tasks).hasSize(1)
        viewModel.observe()
        assertThat(viewModel.state.value.tasks).isEmpty()
        assertThat(tasks.subscriptionCount.value).isEqualTo(1)
    }

    @Test
    fun importsUsingAttemptIdentityAndMarksOnlyCommittedAudioAsImported() = runTest(dispatcher) {
        coEvery { library.storeDownloadedAudio(source, task.importKey, "Song.mp3") } returns
            GeneratedTrack("Song", "Artist", url = "/data/local/song.mp3")

        viewModel.importAudio(task.id)

        coVerify(exactly = 1) { library.storeDownloadedAudio(source, "task-attempt-11", "Song.mp3") }
        coVerify(exactly = 1) { repository.markImported(task.id, task.importKey) }
        assertThat(viewModel.state.value.message).isEqualTo(R.string.direct_download_imported)
        assertThat(viewModel.state.value.busyId).isNull()
    }

    @Test
    fun failedImportKeepsTheTaskAvailableForRetryAndDoesNotClaimSuccess() = runTest(dispatcher) {
        coEvery { library.storeDownloadedAudio(any(), any(), any()) } throws IOException("Disk full")

        viewModel.importAudio(task.id)

        coVerify(exactly = 0) { repository.markImported(any(), any()) }
        assertThat(viewModel.state.value.message).isNull()
        assertThat(viewModel.state.value.error).isEqualTo(R.string.direct_download_action_failed)
        assertThat(viewModel.state.value.busyId).isNull()
    }

    @Test
    fun videoConversionOpensTheConversionEntryWithoutImporting() = runTest(dispatcher) {
        val video = task.copy(media = DirectDownloadMedia(
            DirectMediaKind.VIDEO, "video/mp4", "mp4", canImportVideo = true, canConvertToMp3 = true,
        ))
        coEvery { repository.completed(task.id) } returns (video to source)
        coEvery { conversion.hasUnfinishedTask() } returns false
        val event = async { viewModel.events.first() }

        viewModel.convert(task.id)

        assertThat(event.await()).isEqualTo(DirectDownloadEvent.Convert(source))
        coVerify(exactly = 0) { repository.markImported(any(), any()) }
        assertThat(viewModel.state.value.busyId).isNull()
        assertThat(viewModel.state.value.error).isNull()
    }

    @Test
    fun videoConversionIsBlockedWhileAnotherConversionIsUnfinished() = runTest(dispatcher) {
        val video = task.copy(media = DirectDownloadMedia(
            DirectMediaKind.VIDEO, "video/mp4", "mp4", canImportVideo = true, canConvertToMp3 = true,
        ))
        coEvery { repository.completed(task.id) } returns (video to source)
        coEvery { conversion.hasUnfinishedTask() } returns true

        viewModel.convert(task.id)

        assertThat(viewModel.state.value.error).isEqualTo(R.string.video_audio_finish_current)
        assertThat(withTimeoutOrNull(1) { viewModel.events.first() }).isNull()
    }

    @Test
    fun videoWithoutAConvertibleAudioTrackCannotOpenTheConversionEntry() = runTest(dispatcher) {
        val unsupported = task.copy(media = DirectDownloadMedia(
            DirectMediaKind.VIDEO, "video/mp4", "mp4", canImportVideo = true,
        ))
        tasks.value = listOf(unsupported)
        coEvery { repository.completed(task.id) } returns (unsupported to source)

        viewModel.convert(task.id)

        assertThat(viewModel.state.value.error).isEqualTo(R.string.video_audio_unsupported)
        coVerify(exactly = 0) { conversion.hasUnfinishedTask() }
    }

    @Test
    fun videoImportOpensTheCompletedTaskWithoutMarkingItImportedYet() = runTest(dispatcher) {
        val video = task.copy(media = DirectDownloadMedia(DirectMediaKind.VIDEO, "video/mp4", "mp4", canImportVideo = true))
        coEvery { repository.completed(task.id) } returns (video to source)
        val event = async { viewModel.events.first() }

        viewModel.openVideoImport(task.id)

        assertThat(event.await()).isEqualTo(DirectDownloadEvent.ImportVideo(task.id))
        coVerify(exactly = 0) { repository.markImported(any(), any()) }
    }

    @Test
    fun silentVideoCanOpenAndSaveButCannotBeImported() = runTest(dispatcher) {
        val silentVideo = task.copy(media = DirectDownloadMedia(DirectMediaKind.VIDEO, "video/mp4", "mp4"))
        tasks.value = listOf(silentVideo)
        coEvery { repository.completed(task.id) } returns (silentVideo to source)

        viewModel.openVideoImport(task.id)
        assertThat(viewModel.state.value.error).isEqualTo(R.string.video_audio_no_audio)
        val firstEvent = async { viewModel.events.first() }
        viewModel.open(task.id)
        assertThat(firstEvent.await()).isEqualTo(DirectDownloadEvent.Open(source, "video/mp4"))
        val saveEvent = async { viewModel.events.first() }
        viewModel.prepareSave(task.id)
        assertThat(saveEvent.await()).isEqualTo(DirectDownloadEvent.Save(task.id, "Song.mp4"))
    }

}
