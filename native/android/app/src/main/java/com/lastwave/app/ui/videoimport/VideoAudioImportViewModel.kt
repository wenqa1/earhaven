package com.lastwave.app.ui.videoimport

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lastwave.app.R
import com.lastwave.app.data.generate.GeneratedTrack
import com.lastwave.app.data.videoimport.VideoAudioException
import com.lastwave.app.data.videoimport.VideoAudioImporter
import com.lastwave.app.data.videoimport.VideoAudioProblem
import com.lastwave.app.data.videoimport.VideoAudioSource
import com.lastwave.app.data.videoimport.VideoCoverFrame
import com.lastwave.app.playback.MusicPlayer
import com.lastwave.app.playback.toPlayableTrack
import com.lastwave.app.util.AppLocaleManager
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal enum class ImportStep {
    EMPTY, READING, READY, LOADING_COVER, CONVERTING, CANCELLING, SAVING, COMPLETE, EXPORTING;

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
)

@HiltViewModel
internal class VideoAudioImportViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val importer: VideoAudioImporter,
    private val player: MusicPlayer,
) : ViewModel() {
    private val _state = MutableStateFlow(VideoAudioImportState())
    val state = _state.asStateFlow()
    private var conversion: Job? = null
    private var initialVideoConsumed = false

    fun loadInitialVideoOnce(uri: Uri) {
        if (initialVideoConsumed || _state.value.step != ImportStep.EMPTY) return
        initialVideoConsumed = true
        loadVideo(uri)
    }

    fun loadVideo(uri: Uri) {
        if (_state.value.step.busy) return
        _state.value = VideoAudioImportState(step = ImportStep.READING)
        viewModelScope.launch {
            try {
                val existing = importer.savedConversion(uri)
                if (existing != null) {
                    _state.value = VideoAudioImportState(
                        step = ImportStep.COMPLETE, result = existing, message = R.string.video_audio_already_converted,
                    )
                } else {
                    val video = importer.inspect(uri)
                    _state.value = VideoAudioImportState(
                        step = ImportStep.READY,
                        video = video,
                        cover = video.suggestedFrame?.asSelection(automatic = true),
                    )
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                _state.value = VideoAudioImportState(error = error.messageRes(R.string.video_audio_read_failed))
            }
        }
    }

    fun selectSuggestedCover() {
        val frame = _state.value.video?.suggestedFrame ?: return
        updateCover(frame.asSelection(automatic = true))
    }

    fun selectFrame(frame: VideoCoverFrame) = updateCover(frame.asSelection())

    fun loadFrame(timeMs: Long) {
        val video = _state.value.video ?: return
        loadCover { importer.frameAt(video, timeMs)?.asSelection() }
    }

    fun loadPhoto(uri: Uri) = loadCover { CoverSelection(importer.readPhoto(uri)) }

    private fun updateCover(cover: CoverSelection) {
        _state.update { if (it.step == ImportStep.READY) it.copy(cover = cover, error = null) else it }
    }

    private fun loadCover(load: suspend () -> CoverSelection?) {
        if (_state.value.step != ImportStep.READY) return
        _state.update { it.copy(step = ImportStep.LOADING_COVER, error = null) }
        viewModelScope.launch {
            val cover = try {
                load()
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                null
            }
            _state.update {
                it.copy(step = ImportStep.READY, cover = cover ?: it.cover,
                    error = if (cover == null) R.string.video_audio_cover_failed else null)
            }
        }
    }

    fun convert() {
        val before = _state.value
        val source = before.video ?: return
        if (before.step != ImportStep.READY) return
        _state.value = before.copy(step = ImportStep.CONVERTING, progress = 0, error = null, message = null)
        conversion = viewModelScope.launch {
            try {
                val result = importer.convert(
                    source = source,
                    cover = before.cover?.bitmap,
                    onProgress = { percent -> _state.update { it.copy(progress = percent) } },
                    onSaving = { withContext(Dispatchers.Main.immediate) { _state.update { it.copy(step = ImportStep.SAVING) } } },
                )
                _state.update { it.copy(step = ImportStep.COMPLETE, result = result) }
            } catch (error: CancellationException) {
                _state.update { it.copy(step = ImportStep.READY, message = R.string.video_audio_cancelled) }
                throw error
            } catch (error: Exception) {
                _state.update { it.copy(step = ImportStep.READY, error = error.messageRes(R.string.video_audio_convert_failed)) }
            }
        }
    }

    fun cancel() {
        if (_state.value.step != ImportStep.CONVERTING) return
        _state.update { it.copy(step = ImportStep.CANCELLING) }
        conversion?.cancel()
    }

    fun play() {
        val track = _state.value.result ?: return
        player.playQueue(listOf(track.toPlayableTrack()), 0, AppLocaleManager.wrap(context).getString(R.string.earhaven_local_songs),
            enableRadioContinuation = false)
    }

    fun export(uri: Uri) {
        val track = _state.value.result ?: return
        if (_state.value.step != ImportStep.COMPLETE) return
        _state.update { it.copy(step = ImportStep.EXPORTING, message = null, error = null) }
        viewModelScope.launch {
            try {
                importer.export(track, uri)
                _state.update { it.copy(step = ImportStep.COMPLETE, message = R.string.video_audio_exported) }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                _state.update { it.copy(step = ImportStep.COMPLETE, error = R.string.video_audio_export_failed) }
            }
        }
    }
}

private fun VideoCoverFrame.asSelection(automatic: Boolean = false) = CoverSelection(bitmap, timeMs, automatic)

private fun Exception.messageRes(fallback: Int): Int = when ((this as? VideoAudioException)?.problem) {
    VideoAudioProblem.NOT_VIDEO -> R.string.video_audio_no_video
    VideoAudioProblem.NO_AUDIO -> R.string.video_audio_no_audio
    VideoAudioProblem.UNSUPPORTED_AUDIO -> R.string.video_audio_unsupported
    null -> fallback
}
