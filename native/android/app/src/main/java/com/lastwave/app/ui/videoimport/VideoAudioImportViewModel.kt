package com.lastwave.app.ui.videoimport

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lastwave.app.R
import com.lastwave.app.data.generate.GeneratedTrack
import com.lastwave.app.data.videoimport.VideoAudioConversion
import com.lastwave.app.data.videoimport.VideoAudioImporter
import com.lastwave.app.data.videoimport.VideoAudioPhase
import com.lastwave.app.data.videoimport.VideoAudioSource
import com.lastwave.app.data.videoimport.VideoAudioTask
import com.lastwave.app.data.videoimport.VideoCoverFrame
import com.lastwave.app.data.videoimport.videoAudioMessage
import com.lastwave.app.playback.MusicPlayer
import com.lastwave.app.playback.toPlayableTrack
import com.lastwave.app.util.AppLocaleManager
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal enum class ImportStep {
    EMPTY, READING, READY, LOADING_COVER, PREPARING, CONVERTING, CANCELLING, SAVING, INTERRUPTED, CLEANUP_FAILED, COMPLETE, EXPORTING;

    val busy: Boolean get() = this != EMPTY && this != READY && this != COMPLETE
}

internal data class CoverSelection(val bitmap: Bitmap, val timeMs: Long? = null, val automatic: Boolean = false)

internal data class VideoAudioImportState(
    val step: ImportStep = ImportStep.EMPTY,
    val video: VideoAudioSource? = null,
    val cover: CoverSelection? = null,
    val progress: Int = 0,
    val result: GeneratedTrack? = null,
    val message: Int? = null,
    val error: Int? = null,
    val taskTitle: String? = null,
    val taskDurationMs: Long = 0L,
)

@HiltViewModel
internal class VideoAudioImportViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val importer: VideoAudioImporter,
    private val player: MusicPlayer,
    private val conversion: VideoAudioConversion,
) : ViewModel() {
    private val draft = MutableStateFlow(VideoAudioImportState(step = ImportStep.READING))
    private val ignoredTaskId = MutableStateFlow<String?>(null)
    val state = combine(draft, conversion.task, ignoredTaskId, ::present)
        .stateIn(viewModelScope, SharingStarted.Eagerly, draft.value)
    private var initialVideoConsumed = false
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
        loadVideo(uri)
    }

    fun showBackgroundTask() {
        if (draft.value.step == ImportStep.EXPORTING) return
        ignoredTaskId.value = null
    }

    fun loadVideo(uri: Uri) {
        viewModelScope.launch {
            ready.join()
            if (currentState().step.busy) return@launch
            ignoredTaskId.value = conversion.task.value?.id
            draft.value = VideoAudioImportState(step = ImportStep.READING)
            try {
                val existing = importer.savedConversion(uri)
                if (existing != null) {
                    draft.value = VideoAudioImportState(
                        step = ImportStep.COMPLETE, result = existing, message = R.string.video_audio_already_converted,
                    )
                } else {
                    val video = importer.inspect(uri)
                    draft.value = VideoAudioImportState(
                        step = ImportStep.READY,
                        video = video,
                        cover = video.suggestedFrame?.asSelection(automatic = true),
                    )
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                draft.value = VideoAudioImportState(error = error.videoAudioMessage(R.string.video_audio_read_failed))
            }
        }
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
        conversion.start(source, before.cover?.bitmap)
    }

    fun cancel() {
        conversion.task.value?.let { conversion.cancel(it.id) }
    }

    fun resumeConversion() {
        conversion.task.value?.let { conversion.resume(it.id) }
    }

    fun play() {
        val track = currentState().result ?: return
        player.playQueue(listOf(track.toPlayableTrack()), 0, AppLocaleManager.wrap(context).getString(R.string.earhaven_local_songs),
            enableRadioContinuation = false)
    }

    fun export(uri: Uri) {
        val current = currentState()
        val track = current.result ?: return
        if (current.step != ImportStep.COMPLETE) return
        ignoredTaskId.value = conversion.task.value?.id
        draft.value = current.copy(step = ImportStep.EXPORTING, message = null, error = null)
        viewModelScope.launch {
            try {
                importer.export(track, uri)
                draft.update { it.copy(step = ImportStep.COMPLETE, message = R.string.video_audio_exported) }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                draft.update { it.copy(step = ImportStep.COMPLETE, error = R.string.video_audio_export_failed) }
            }
        }
    }

    private fun currentState(): VideoAudioImportState = present(draft.value, conversion.task.value, ignoredTaskId.value)

    private fun present(base: VideoAudioImportState, task: VideoAudioTask?, ignored: String?): VideoAudioImportState {
        if (task == null || (task.id == ignored && !task.phase.unfinished)) return base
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
            taskTitle = task.title,
            taskDurationMs = task.durationMs,
            progress = task.progress,
            result = task.result,
            message = R.string.video_audio_cancelled.takeIf { task.phase == VideoAudioPhase.CANCELLED },
            error = task.error,
        )
    }
}

private fun VideoCoverFrame.asSelection(automatic: Boolean = false) = CoverSelection(bitmap, timeMs, automatic)
