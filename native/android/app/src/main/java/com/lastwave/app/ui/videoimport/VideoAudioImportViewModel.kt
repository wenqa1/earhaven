package com.lastwave.app.ui.videoimport

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.annotation.StringRes
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lastwave.app.R
import com.lastwave.app.data.generate.GeneratedTrack
import com.lastwave.app.data.videoimport.VideoAudioConversion
import com.lastwave.app.data.videoimport.VideoAudioImporter
import com.lastwave.app.data.videoimport.VideoAudioPhase
import com.lastwave.app.data.videoimport.VideoAudioSnapshot
import com.lastwave.app.data.videoimport.VideoAudioSource
import com.lastwave.app.data.videoimport.VideoAudioTask
import com.lastwave.app.data.videoimport.VideoCoverFrame
import com.lastwave.app.data.videoimport.videoAudioMessage
import com.lastwave.app.data.webdav.WEBDAV_SCHEME
import com.lastwave.app.data.webdav.WebDavException
import com.lastwave.app.data.webdav.WebDavRepository
import com.lastwave.app.playback.MusicPlayer
import com.lastwave.app.playback.isLocalVideo
import com.lastwave.app.playback.toPlayableTrack
import com.lastwave.app.util.AppLocaleManager
import com.lastwave.app.ui.webdav.messageRes
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.FileNotFoundException
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

internal enum class ImportStep {
    EMPTY, DOWNLOADING, READING, READY, LOADING_COVER, PREPARING, CONVERTING, CANCELLING, SAVING, INTERRUPTED, CLEANUP_FAILED,
    COMPLETE, CHOOSING_EXPORT_DESTINATION, EXPORTING;

    val busy: Boolean get() = this != EMPTY && this != READY && this != COMPLETE
    val exporting: Boolean get() = this == CHOOSING_EXPORT_DESTINATION || this == EXPORTING
}

internal data class CoverSelection(val bitmap: Bitmap, val timeMs: Long? = null, val automatic: Boolean = false)

internal class VideoAudioExportFeedback(val trackName: String?, val message: Int)

internal enum class OriginalVideoPlayback(@StringRes val error: Int? = null) {
    STARTED,
    IGNORED,
    CASTING(R.string.local_video_cast_unavailable),
    UNAVAILABLE(R.string.local_video_open_failed),
}

internal data class VideoAudioImportState(
    val step: ImportStep = ImportStep.EMPTY,
    val video: VideoAudioSource? = null,
    val cover: CoverSelection? = null,
    val progress: Int = 0,
    val downloadProgress: Int? = null,
    val result: GeneratedTrack? = null,
    val message: Int? = null,
    val error: Int? = null,
    val taskTitle: String? = null,
    val taskDurationMs: Long = 0L,
    val exportFeedback: VideoAudioExportFeedback? = null,
    val originalVideoUri: Uri? = null,
)

@HiltViewModel
internal class VideoAudioImportViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val importer: VideoAudioImporter,
    private val player: MusicPlayer,
    private val conversion: VideoAudioConversion,
    private val savedState: SavedStateHandle,
    private val webDav: WebDavRepository,
) : ViewModel() {
    private val draft = MutableStateFlow(VideoAudioImportState(step = ImportStep.READING))
    private val ignoredTaskId = MutableStateFlow<String?>(null)
    private val openedTask = MutableStateFlow<VideoAudioTask?>(null)
    private val exportState = MutableStateFlow(
        savedState.get<String>(EXPORT_PATH)?.let { VideoAudioImportState(step = ImportStep.CHOOSING_EXPORT_DESTINATION) },
    )
    private val restoredExport = exportState.value != null
    val state = combine(draft, conversion.task, ignoredTaskId, openedTask, exportState, ::present)
        .stateIn(viewModelScope, SharingStarted.Eagerly, exportState.value ?: draft.value)
    private var initialVideoConsumed = false
    private var preview: VideoAudioSnapshot? = null
    private val ready = viewModelScope.launch {
        try {
            conversion.refreshCompletedTask()
        } finally {
            draft.value = VideoAudioImportState()
        }
    }

    fun loadInitialVideoOnce(uri: Uri) {
        if (initialVideoConsumed) return
        initialVideoConsumed = true
        loadVideo(uri, restoreAfterExport = restoredExport, initial = true)
    }

    fun showBackgroundTask() {
        val current = conversion.task.value
        if (current != null) {
            openedTask.value = current
        } else {
            viewModelScope.launch {
                ready.join()
                openedTask.value = conversion.task.value
            }
        }
    }

    fun returnToDraft(): Boolean {
        val opened = openedTask.value ?: return false
        val current = conversion.task.value
        val task = current?.takeIf { it.id == opened.id } ?: opened
        val currentDraft = draft.value
        if (task.phase.unfinished || currentState().step.busy ||
            (currentDraft.step == ImportStep.EMPTY && currentDraft.error == null)
        ) {
            return false
        }
        ignoredTaskId.value = current?.id
        openedTask.value = null
        return true
    }

    fun loadVideo(uri: Uri) = loadVideo(uri, restoreAfterExport = false)

    private fun loadVideo(uri: Uri, restoreAfterExport: Boolean, initial: Boolean = false) {
        viewModelScope.launch {
            ready.join()
            if (restoreAfterExport) {
                exportState.first { it?.step?.exporting != true }
                if (draft.value.result != null) return@launch
            }
            val remote = uri.scheme == WEBDAV_SCHEME
            val currentTask = conversion.task.value
            val currentTaskId = currentTask?.id
            if (initial && remote && currentTaskId != null && savedState.get<String>(REMOTE_TASK_ID) == currentTaskId) {
                return@launch
            }
            if (initial && remote && currentTask?.phase?.unfinished == true) {
                ignoredTaskId.value = currentTask.id
                return@launch
            }
            if (currentState().step.busy) return@launch
            ignoredTaskId.value = currentTaskId
            // A fresh notification may arrive while the restored navigation argument is waiting.
            if (!restoreAfterExport) openedTask.value = null
            releasePreview()
            draft.value = VideoAudioImportState(step = if (remote) ImportStep.DOWNLOADING else ImportStep.READING)
            try {
                val snapshot = if (remote) {
                    webDav.downloadVideo(uri) { percent ->
                        draft.update { it.copy(downloadProgress = percent) }
                    }.also {
                        preview = it
                        draft.value = VideoAudioImportState(step = ImportStep.READING)
                    }
                } else null
                val existing = if (snapshot == null) importer.savedConversion(uri)
                    else importer.savedConversion(uri, snapshot.digest)
                if (existing != null) {
                    releasePreview()
                    draft.value = VideoAudioImportState(
                        step = ImportStep.COMPLETE, result = existing, message = R.string.video_audio_already_converted,
                        originalVideoUri = uri.takeUnless { remote },
                    )
                } else {
                    val video = importer.inspect(uri, snapshot)
                    draft.value = VideoAudioImportState(
                        step = ImportStep.READY,
                        video = video,
                        cover = video.suggestedFrame?.asSelection(automatic = true),
                    )
                }
            } catch (error: CancellationException) {
                releasePreview()
                if (!currentCoroutineContext().isActive) throw error
                draft.value = VideoAudioImportState()
            } catch (error: Exception) {
                releasePreview()
                draft.value = VideoAudioImportState(
                    error = (error as? WebDavException)?.problem?.messageRes()
                        ?: error.videoAudioMessage(if (remote) R.string.webdav_video_read_failed else R.string.video_audio_read_failed),
                )
            }
        }
    }

    private fun releasePreview() {
        preview?.file?.delete()
        preview = null
    }

    override fun onCleared() {
        releasePreview()
        super.onCleared()
    }

    fun selectSuggestedCover() {
        val frame = draft.value.video?.suggestedFrame ?: return
        updateCover(frame.asSelection(automatic = true))
    }

    fun selectFrame(frame: VideoCoverFrame) = updateCover(frame.asSelection())

    fun loadFrame(timeMs: Long) {
        val video = draft.value.video ?: return
        loadCover { importer.frameAt(video, timeMs)?.asSelection() }
    }

    fun loadPhoto(uri: Uri) = loadCover { CoverSelection(importer.readPhoto(uri)) }

    private fun updateCover(cover: CoverSelection) {
        if (currentState().step != ImportStep.READY) return
        ignoredTaskId.value = conversion.task.value?.id
        draft.update { it.copy(cover = cover, error = null, message = null) }
    }

    private fun loadCover(load: suspend () -> CoverSelection?) {
        if (currentState().step != ImportStep.READY) return
        ignoredTaskId.value = conversion.task.value?.id
        draft.update { it.copy(step = ImportStep.LOADING_COVER, error = null, message = null) }
        viewModelScope.launch {
            val cover = try {
                load()
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                null
            }
            draft.update {
                it.copy(step = ImportStep.READY, cover = cover ?: it.cover,
                    error = if (cover == null) R.string.video_audio_cover_failed else null)
            }
        }
    }

    fun convert() {
        val before = currentState()
        val source = before.video ?: return
        if (before.step != ImportStep.READY) return
        val taskId = conversion.start(source, before.cover?.bitmap) ?: return
        if (source.snapshot != null) {
            // The conversion owns the file now, including while its service starts.
            preview = null
            savedState[REMOTE_TASK_ID] = taskId
            draft.value = VideoAudioImportState()
        }
    }

    fun cancel() {
        conversion.task.value?.let { conversion.cancel(it.id) }
    }

    fun retryCleanup() {
        conversion.task.value?.let { conversion.retryCleanup(it.id) }
    }

    fun resumeConversion() {
        conversion.task.value?.let { conversion.resume(it.id) }
    }

    fun play() {
        val track = currentState().result ?: return
        player.playQueue(listOf(track.toPlayableTrack()), 0, AppLocaleManager.wrap(context).getString(R.string.earhaven_local_songs),
            enableRadioContinuation = false)
    }

    suspend fun playOriginal(uri: Uri): OriginalVideoPlayback {
        ready.join()
        val current = currentState()
        if (current.step.busy) return OriginalVideoPlayback.IGNORED
        if (player.isCasting) return OriginalVideoPlayback.CASTING
        val before = draft.value
        draft.value = before.copy(step = ImportStep.READING)
        try {
            val track = importer.originalVideoTrack(uri, current.video)
            if (player.isCasting) return OriginalVideoPlayback.CASTING
            player.playQueue(listOf(track), sourceLabel = AppLocaleManager.wrap(context).getString(R.string.local_video_title))
            val selected = player.state.value.current
            return if (selected?.isLocalVideo() == true && selected.playbackUrl == track.playbackUrl) {
                OriginalVideoPlayback.STARTED
            } else OriginalVideoPlayback.IGNORED
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            return OriginalVideoPlayback.UNAVAILABLE
        } finally {
            draft.value = before
        }
    }

    fun prepareExport(track: GeneratedTrack): Boolean {
        val current = currentState()
        if (current.step != ImportStep.COMPLETE || current.result?.url != track.url) return false
        savedState[EXPORT_PATH] = track.url
        savedState[EXPORT_NAME] = track.name
        exportState.value = current.copy(
            step = ImportStep.CHOOSING_EXPORT_DESTINATION, message = null, error = null, exportFeedback = null,
        )
        return true
    }

    fun export(uri: Uri?, pickerFailed: Boolean = false) {
        val selection = exportState.value?.takeIf { it.step == ImportStep.CHOOSING_EXPORT_DESTINATION } ?: return
        val path = savedState.remove<String>(EXPORT_PATH) ?: return
        val name = savedState.remove<String>(EXPORT_NAME)
        if (uri != null) exportState.value = selection.copy(step = ImportStep.EXPORTING)
        viewModelScope.launch {
            val feedback = try {
                val track = selection.result ?: restoreExportResult(path)
                when {
                    uri != null -> {
                        importer.export(track ?: throw FileNotFoundException(), uri)
                        VideoAudioExportFeedback(name ?: track.name, R.string.video_audio_exported)
                    }
                    pickerFailed -> VideoAudioExportFeedback(name, R.string.video_audio_export_failed)
                    else -> null
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                if (uri != null || pickerFailed) VideoAudioExportFeedback(name, R.string.video_audio_export_failed) else null
            }
            exportState.value = feedback?.let { VideoAudioImportState(exportFeedback = it) }
        }
    }

    private suspend fun restoreExportResult(path: String): GeneratedTrack? {
        ready.join()
        val track = importer.savedResult(path) ?: return null
        ignoredTaskId.value = conversion.task.value?.takeUnless { it.phase.unfinished }?.id
        draft.value = VideoAudioImportState(step = ImportStep.COMPLETE, result = track)
        return track
    }

    fun dismissExportFeedback(feedback: VideoAudioExportFeedback) {
        exportState.update { if (it?.exportFeedback === feedback) null else it }
    }

    private fun currentState(): VideoAudioImportState =
        present(draft.value, conversion.task.value, ignoredTaskId.value, openedTask.value, exportState.value)

    private fun present(
        base: VideoAudioImportState,
        current: VideoAudioTask?,
        ignored: String?,
        opened: VideoAudioTask?,
        export: VideoAudioImportState?,
    ): VideoAudioImportState {
        if (export?.step?.exporting == true) return export
        val shown = when {
            base.step.busy && current?.phase?.unfinished != true -> base
            opened != null && current != null && current.id == opened.id -> presentTask(VideoAudioImportState(), current)
            opened != null && current != null && !opened.phase.unfinished && !current.phase.unfinished ->
                presentTask(VideoAudioImportState(), opened)
            current == null || (current.id == ignored && !current.phase.unfinished) -> base
            else -> presentTask(base, current)
        }
        return shown.copy(exportFeedback = export?.exportFeedback)
    }

    private fun presentTask(base: VideoAudioImportState, task: VideoAudioTask): VideoAudioImportState {
        val step = when (task.phase) {
            VideoAudioPhase.PREPARING -> ImportStep.PREPARING
            VideoAudioPhase.CONVERTING -> ImportStep.CONVERTING
            VideoAudioPhase.CANCELLING -> ImportStep.CANCELLING
            VideoAudioPhase.SAVING -> ImportStep.SAVING
            VideoAudioPhase.INTERRUPTED -> ImportStep.INTERRUPTED
            VideoAudioPhase.CLEANUP_FAILED -> ImportStep.CLEANUP_FAILED
            VideoAudioPhase.COMPLETE -> ImportStep.COMPLETE
            VideoAudioPhase.CANCELLED, VideoAudioPhase.FAILED -> base.step
        }
        return base.copy(
            step = step,
            taskTitle = task.title.ifEmpty { null },
            taskDurationMs = task.durationMs,
            progress = task.progress,
            result = task.result,
            message = R.string.video_audio_cancelled.takeIf { task.phase == VideoAudioPhase.CANCELLED },
            error = task.error,
            originalVideoUri = null,
        )
    }
}

private const val EXPORT_PATH = "pendingVideoAudioExportPath"
private const val EXPORT_NAME = "pendingVideoAudioExportName"
private const val REMOTE_TASK_ID = "submittedWebDavVideoTaskId"

private fun VideoCoverFrame.asSelection(automatic: Boolean = false) = CoverSelection(bitmap, timeMs, automatic)
