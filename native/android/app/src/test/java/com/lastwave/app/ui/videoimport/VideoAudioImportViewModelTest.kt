package com.lastwave.app.ui.videoimport

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.google.common.truth.Truth.assertThat
import com.lastwave.app.R
import com.lastwave.app.data.generate.GeneratedTrack
import com.lastwave.app.data.videoimport.VideoAudioConversion
import com.lastwave.app.data.videoimport.VideoAudioImporter
import com.lastwave.app.data.videoimport.VideoAudioPhase
import com.lastwave.app.data.videoimport.VideoAudioSnapshot
import com.lastwave.app.data.videoimport.VideoAudioSource
import com.lastwave.app.data.videoimport.VideoAudioTask
import com.lastwave.app.data.videoimport.VideoCoverFrame
import com.lastwave.app.data.webdav.WebDavException
import com.lastwave.app.data.webdav.WebDavProblem
import com.lastwave.app.data.webdav.WebDavRepository
import com.lastwave.app.playback.MediaType
import com.lastwave.app.playback.MusicPlayer
import com.lastwave.app.playback.MusicPlayerState
import com.lastwave.app.playback.PlayableTrack
import com.lastwave.app.util.AppLocaleManager
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import java.io.IOException
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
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
class VideoAudioImportViewModelTest {
    private val dispatcher = UnconfinedTestDispatcher()
    private val importer = mockk<VideoAudioImporter>()
    private val conversion = mockk<VideoAudioConversion>()
    private val player = mockk<MusicPlayer>()
    private val webDav = mockk<WebDavRepository>()
    private val source = Uri.parse("content://example.test/video/draft")
    private val destination = Uri.parse("content://example.test/destination/draft-mp3")
    private val backgroundTrack = GeneratedTrack("Background", "", url = "/test/background.mp3")
    private val draftTrack = GeneratedTrack("Draft", "", url = "/test/draft.mp3")
    private val completed = VideoAudioTask("background", "Background", 120L, VideoAudioPhase.COMPLETE,
        result = backgroundTrack)
    private val tasks = MutableStateFlow<VideoAudioTask?>(completed)
    private lateinit var savedState: SavedStateHandle
    private lateinit var viewModel: VideoAudioImportViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        every { conversion.task } returns tasks
        coEvery { conversion.refreshCompletedTask() } returns Unit
        savedState = SavedStateHandle()
        viewModel = createViewModel(savedState)
    }

    @After
    fun tearDown() {
        viewModel.viewModelScope.cancel()
        Dispatchers.resetMain()
    }

    @Test
    fun originalVideoEnqueuesTheDocumentWithoutInspectingOrConvertingIt() = runTest(dispatcher) {
        val track = PlayableTrack("Document", "Local video", playbackUrl = source.toString(), mediaType = MediaType.LOCAL_VIDEO)
        val playback = MutableStateFlow(MusicPlayerState())
        val localized = mockk<Context>()
        every { localized.getString(R.string.local_video_title) } returns "Local video"
        mockkObject(AppLocaleManager.Companion)
        try {
            every { AppLocaleManager.wrap(any()) } returns localized
            every { player.isCasting } returns false
            every { player.state } returns playback
            every { player.playQueue(listOf(track), 0, "Local video", false, false) } answers {
                playback.value = MusicPlayerState(current = track, queue = listOf(track), currentIndex = 0)
            }
            coEvery { importer.originalVideoTrack(source, null) } returns track

            assertThat(viewModel.playOriginal(source)).isEqualTo(OriginalVideoPlayback.STARTED)

            assertThat(playback.value.queue).containsExactly(track)
            coVerify(exactly = 1) { importer.originalVideoTrack(source, null) }
            coVerify(exactly = 0) { importer.savedConversion(any()) }
            coVerify(exactly = 0) { importer.inspect(any(), any()) }
            verify(exactly = 0) { conversion.start(any(), any()) }
            assertThat(viewModel.state.value.result).isEqualTo(backgroundTrack)
        } finally {
            unmockkObject(AppLocaleManager.Companion)
        }
    }

    @Test
    fun originalFileIsNeverOpenedWhileCasting() = runTest(dispatcher) {
        every { player.isCasting } returns true

        assertThat(viewModel.playOriginal(source)).isEqualTo(OriginalVideoPlayback.CASTING)
        coVerify(exactly = 0) { importer.originalVideoTrack(any(), any()) }
        verify(exactly = 0) { player.playQueue(any(), any(), any(), any(), any()) }
    }

    @Test
    fun completedAndFailedNotificationsKeepChosenDraftCover() = runTest(dispatcher) {
        val frame = VideoCoverFrame(30L, mockk<Bitmap>())
        val video = VideoAudioSource(source, "Draft", 900L, listOf(frame), null)
        coEvery { importer.savedConversion(source) } returns null
        coEvery { importer.inspect(source) } returns video
        viewModel.loadInitialVideoOnce(source)
        viewModel.selectFrame(frame)

        viewModel.showBackgroundTask()
        assertThat(viewModel.state.value.result).isEqualTo(backgroundTrack)
        assertThat(viewModel.state.value.video).isNull()
        assertThat(viewModel.returnToDraft()).isTrue()
        assertThat(viewModel.state.value.cover?.bitmap).isSameInstanceAs(frame.bitmap)

        tasks.value = completed.copy(id = "failed", phase = VideoAudioPhase.FAILED, result = null,
            error = R.string.video_audio_convert_failed)
        viewModel.showBackgroundTask()
        assertThat(viewModel.state.value.taskTitle).isEqualTo("Background")
        assertThat(viewModel.state.value.error).isEqualTo(R.string.video_audio_convert_failed)
        assertThat(viewModel.state.value.video).isNull()

        assertThat(viewModel.returnToDraft()).isTrue()
        assertThat(viewModel.state.value.video).isEqualTo(video)
        assertThat(viewModel.state.value.cover?.bitmap).isSameInstanceAs(frame.bitmap)
        assertThat(viewModel.state.value.error).isNull()
        coVerify(exactly = 1) { importer.inspect(source) }
    }

    @Test
    fun failedNotificationDefersWhileSelectedVideoIsBeingRead() = runTest(dispatcher) {
        val firstVideo = VideoAudioSource(source, "First", 900L, emptyList(), null)
        val secondSource = Uri.parse("content://example.test/video/second")
        val secondVideo = VideoAudioSource(secondSource, "Second", 900L, emptyList(), null)
        val finishFirstRead = CompletableDeferred<VideoAudioSource>()
        tasks.value = completed.copy(phase = VideoAudioPhase.FAILED, result = null,
            error = R.string.video_audio_convert_failed)
        coEvery { importer.savedConversion(source) } returns null
        coEvery { importer.inspect(source) } coAnswers { finishFirstRead.await() }
        coEvery { importer.savedConversion(secondSource) } returns null
        coEvery { importer.inspect(secondSource) } returns secondVideo

        viewModel.loadVideo(source)
        viewModel.showBackgroundTask()
        assertThat(viewModel.state.value.step).isEqualTo(ImportStep.READING)
        assertThat(viewModel.returnToDraft()).isFalse()
        viewModel.loadVideo(secondSource)
        coVerify(exactly = 0) { importer.savedConversion(secondSource) }

        finishFirstRead.complete(firstVideo)
        assertThat(viewModel.state.value.error).isEqualTo(R.string.video_audio_convert_failed)
        assertThat(viewModel.returnToDraft()).isTrue()
        assertThat(viewModel.state.value.video).isEqualTo(firstVideo)

        viewModel.loadVideo(secondSource)
        assertThat(viewModel.state.value.video).isEqualTo(secondVideo)
    }

    @Test
    fun backFromDeferredNotificationRestoresVideoReadError() = runTest(dispatcher) {
        val finishRead = CompletableDeferred<VideoAudioSource>()
        tasks.value = completed.copy(phase = VideoAudioPhase.FAILED, result = null,
            error = R.string.video_audio_convert_failed)
        coEvery { importer.savedConversion(source) } returns null
        coEvery { importer.inspect(source) } coAnswers { finishRead.await() }

        viewModel.showBackgroundTask()
        assertThat(viewModel.returnToDraft()).isFalse()
        viewModel.loadVideo(source)
        viewModel.showBackgroundTask()
        assertThat(viewModel.state.value.step).isEqualTo(ImportStep.READING)
        finishRead.completeExceptionally(IOException())
        assertThat(viewModel.state.value.error).isEqualTo(R.string.video_audio_convert_failed)

        assertThat(viewModel.returnToDraft()).isTrue()
        assertThat(viewModel.state.value.step).isEqualTo(ImportStep.EMPTY)
        assertThat(viewModel.state.value.error).isEqualTo(R.string.video_audio_read_failed)
    }

    @Test
    fun notificationDuringPickerAndWriteDefersUntilOriginalExportFinishes() = runTest(dispatcher) {
        coEvery { importer.savedConversion(source) } returns draftTrack
        val allowWriteToFinish = CompletableDeferred<Long>()
        coEvery { importer.export(draftTrack, destination) } coAnswers { allowWriteToFinish.await() }
        viewModel.loadVideo(source)

        assertThat(viewModel.prepareExport(draftTrack)).isTrue()
        viewModel.showBackgroundTask()
        assertThat(viewModel.state.value.step).isEqualTo(ImportStep.CHOOSING_EXPORT_DESTINATION)
        assertThat(viewModel.state.value.result).isEqualTo(draftTrack)

        viewModel.export(destination)
        viewModel.showBackgroundTask()
        assertThat(viewModel.state.value.step).isEqualTo(ImportStep.EXPORTING)
        assertThat(viewModel.state.value.result).isEqualTo(draftTrack)
        assertThat(viewModel.state.value.exportFeedback).isNull()
        assertThat(viewModel.returnToDraft()).isFalse()
        allowWriteToFinish.complete(1L)

        assertThat(viewModel.state.value.result).isEqualTo(backgroundTrack)
        assertThat(viewModel.state.value.exportFeedback?.trackName).isEqualTo(draftTrack.name)
        assertThat(viewModel.state.value.exportFeedback?.message).isEqualTo(R.string.video_audio_exported)
        coVerify(exactly = 1) { importer.export(draftTrack, destination) }
        coVerify(exactly = 0) { importer.export(backgroundTrack, destination) }
    }

    @Test
    fun restoredPickerReturnsToInitialVideoWhenExportFinishes() = runTest(dispatcher) {
        coEvery { importer.savedConversion(source) } returns draftTrack
        coEvery { importer.savedResult(draftTrack.url) } returns draftTrack
        val allowWriteToFinish = CompletableDeferred<Long>()
        coEvery { importer.export(draftTrack, destination) } coAnswers { allowWriteToFinish.await() }
        viewModel.loadInitialVideoOnce(source)
        assertThat(viewModel.prepareExport(draftTrack)).isTrue()

        recreateViewModel()
        viewModel.loadInitialVideoOnce(source)
        assertThat(viewModel.state.value.step).isEqualTo(ImportStep.CHOOSING_EXPORT_DESTINATION)
        viewModel.export(destination)
        assertThat(viewModel.state.value.step).isEqualTo(ImportStep.EXPORTING)
        coVerify(exactly = 1) { importer.savedConversion(source) }
        allowWriteToFinish.complete(1L)

        assertThat(viewModel.state.value.result).isEqualTo(draftTrack)
        assertThat(viewModel.state.value.exportFeedback?.message).isEqualTo(R.string.video_audio_exported)
        coVerify(exactly = 1) { importer.savedConversion(source) }
    }

    @Test
    fun pickerCancellationBeforeInitialVideoReplayKeepsNewNotificationVisible() = runTest(dispatcher) {
        coEvery { importer.savedConversion(source) } returns draftTrack
        coEvery { importer.savedResult(draftTrack.url) } returns draftTrack
        viewModel.loadInitialVideoOnce(source)
        assertThat(viewModel.prepareExport(draftTrack)).isTrue()

        recreateViewModel()
        tasks.value = completed.copy(id = "newer-complete")
        viewModel.showBackgroundTask()
        viewModel.export(null)
        viewModel.loadInitialVideoOnce(source)

        assertThat(viewModel.state.value.result).isEqualTo(backgroundTrack)
        assertThat(viewModel.state.value.exportFeedback).isNull()
        assertThat(viewModel.returnToDraft()).isTrue()
        assertThat(viewModel.state.value.result).isEqualTo(draftTrack)
        coVerify(exactly = 0) { importer.export(any(), any()) }
    }

    @Test
    fun restoredPickerReportsOriginalTrackExportFailureAlongsideConversionFailure() = runTest(dispatcher) {
        coEvery { importer.savedConversion(source) } returns draftTrack
        coEvery { importer.savedResult(draftTrack.url) } returns draftTrack
        coEvery { importer.export(draftTrack, destination) } throws IOException()
        viewModel.loadInitialVideoOnce(source)
        assertThat(viewModel.prepareExport(draftTrack)).isTrue()

        recreateViewModel()
        viewModel.loadInitialVideoOnce(source)
        tasks.value = completed.copy(id = "newer-failed", phase = VideoAudioPhase.FAILED, result = null,
            error = R.string.video_audio_convert_failed)
        viewModel.showBackgroundTask()
        assertThat(viewModel.state.value.step).isEqualTo(ImportStep.CHOOSING_EXPORT_DESTINATION)
        viewModel.export(destination)

        assertThat(viewModel.state.value.taskTitle).isEqualTo(completed.title)
        assertThat(viewModel.state.value.error).isEqualTo(R.string.video_audio_convert_failed)
        assertThat(viewModel.state.value.exportFeedback?.trackName).isEqualTo(draftTrack.name)
        assertThat(viewModel.state.value.exportFeedback?.message).isEqualTo(R.string.video_audio_export_failed)
        assertThat(savedState.keys()).isEmpty()
        coVerify(exactly = 1) { importer.export(draftTrack, destination) }
        coVerify(exactly = 0) { importer.export(backgroundTrack, destination) }

        viewModel.dismissExportFeedback(requireNotNull(viewModel.state.value.exportFeedback))
        assertThat(viewModel.state.value.exportFeedback).isNull()
        assertThat(viewModel.state.value.error).isEqualTo(R.string.video_audio_convert_failed)
        assertThat(viewModel.returnToDraft()).isTrue()
        assertThat(viewModel.state.value.result).isEqualTo(draftTrack)
    }

    @Test
    fun restoredPickerFromToolsExportsAndShowsTheManuallySelectedResult() = runTest(dispatcher) {
        coEvery { importer.savedConversion(source) } returns draftTrack
        coEvery { importer.savedResult(draftTrack.url) } returns draftTrack
        coEvery { importer.export(draftTrack, destination) } returns 1L
        viewModel.loadVideo(source)
        assertThat(viewModel.prepareExport(draftTrack)).isTrue()

        recreateViewModel()
        viewModel.export(destination)

        assertThat(viewModel.state.value.step).isEqualTo(ImportStep.COMPLETE)
        assertThat(viewModel.state.value.result).isEqualTo(draftTrack)
        assertThat(viewModel.state.value.exportFeedback?.message).isEqualTo(R.string.video_audio_exported)
        coVerify(exactly = 1) { importer.export(draftTrack, destination) }
    }

    @Test
    fun restoredPickerFromToolsKeepsTheManuallySelectedResultWhenCancelled() = runTest(dispatcher) {
        coEvery { importer.savedConversion(source) } returns draftTrack
        coEvery { importer.savedResult(draftTrack.url) } returns draftTrack
        viewModel.loadVideo(source)
        assertThat(viewModel.prepareExport(draftTrack)).isTrue()

        recreateViewModel()
        viewModel.export(null)

        assertThat(viewModel.state.value.step).isEqualTo(ImportStep.COMPLETE)
        assertThat(viewModel.state.value.result).isEqualTo(draftTrack)
        assertThat(viewModel.state.value.exportFeedback).isNull()
        coVerify(exactly = 0) { importer.export(any(), any()) }
    }

    @Test
    fun remoteVideoCanRetryDownloadAndDoesNotDownloadAgainAfterSubmittingItsSnapshot() = runTest(dispatcher) {
        val remote = Uri.parse("earhaven-webdav://connection/dav/test.mp4")
        val file = File.createTempFile("remote-video", ".part")
        try {
            val snapshot = VideoAudioSnapshot(file, ByteArray(32))
            val finishDownload = CompletableDeferred<VideoAudioSnapshot>()
            coEvery { webDav.downloadVideo(remote, any()) } throws WebDavException(WebDavProblem.VIDEO_DOWNLOAD)
            coEvery { importer.savedConversion(remote, snapshot.digest) } returns null
            val video = VideoAudioSource(remote, "Test", 600L, emptyList(), null, snapshot)
            coEvery { importer.inspect(remote, snapshot) } returns video
            every { conversion.start(video, null) } answers {
                tasks.value = VideoAudioTask("remote-task", "Test", 600L, VideoAudioPhase.PREPARING)
                "remote-task"
            }

            viewModel.loadInitialVideoOnce(remote)
            assertThat(viewModel.state.value.error).isEqualTo(R.string.webdav_video_download_failed)
            coEvery { webDav.downloadVideo(remote, any()) } coAnswers {
                arg<(Int) -> Unit>(1).invoke(32)
                finishDownload.await()
            }
            viewModel.loadVideo(remote)
            assertThat(viewModel.state.value.step).isEqualTo(ImportStep.DOWNLOADING)
            assertThat(viewModel.state.value.downloadProgress).isEqualTo(32)
            finishDownload.complete(snapshot)
            assertThat(viewModel.state.value.video).isEqualTo(video)
            viewModel.convert()
            assertThat(file.exists()).isTrue()

            tasks.value = completed.copy(id = "remote-task", result = draftTrack)
            recreateViewModel()
            viewModel.loadInitialVideoOnce(remote)
            assertThat(viewModel.state.value.result).isEqualTo(draftTrack)
            coVerify(exactly = 2) { webDav.downloadVideo(remote, any()) }
        } finally {
            file.delete()
        }
    }

    @Test
    fun newWebDavSelectionStaysAvailableAfterAnEarlierConversionCompletes() = runTest(dispatcher) {
        val remote = Uri.parse("earhaven-webdav://connection/dav/next.mp4")
        val previous = VideoAudioTask("previous", "Previous", 600L, VideoAudioPhase.CONVERTING)
        tasks.value = previous
        viewModel.loadInitialVideoOnce(remote)
        assertThat(viewModel.state.value.taskTitle).isEqualTo("Previous")
        coVerify(exactly = 0) { webDav.downloadVideo(any(), any()) }

        tasks.value = previous.copy(phase = VideoAudioPhase.COMPLETE, result = backgroundTrack)
        assertThat(viewModel.state.value.step).isEqualTo(ImportStep.EMPTY)
        assertThat(viewModel.state.value.result).isNull()

        coEvery { webDav.downloadVideo(remote, any()) } throws WebDavException(WebDavProblem.AUTH)
        viewModel.loadVideo(remote)
        assertThat(viewModel.state.value.error).isEqualTo(R.string.webdav_auth_error)
        coVerify(exactly = 1) { webDav.downloadVideo(remote, any()) }
    }

    private fun recreateViewModel() {
        viewModel.viewModelScope.cancel()
        savedState = SavedStateHandle(savedState.keys().associateWith { savedState.get<Any?>(it) })
        viewModel = createViewModel(savedState)
    }

    private fun createViewModel(state: SavedStateHandle) =
        VideoAudioImportViewModel(RuntimeEnvironment.getApplication(), importer, player, conversion, state, webDav)
}
