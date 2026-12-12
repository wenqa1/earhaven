package com.lastwave.app.ui.settings

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lastwave.app.R
import com.lastwave.app.data.download.DirectDownloadInput
import com.lastwave.app.data.download.DirectDownloadRepository
import com.lastwave.app.data.download.DirectDownloadTask
import com.lastwave.app.data.download.DirectMediaKind
import com.lastwave.app.data.download.mediaFilename
import com.lastwave.app.data.localmusic.LocalMusicLibrary
import com.lastwave.app.data.videoimport.VideoAudioConversion
import com.lastwave.app.playback.MusicPlayer
import com.lastwave.app.playback.toPlayableTrack
import com.lastwave.app.util.AppLocaleManager
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class DirectDownloadsState(
    val tasks: List<DirectDownloadTask> = emptyList(),
    val busyId: String? = null,
    val retryBlockedId: String? = null,
    val submitting: Boolean = false,
    val error: Int? = null,
    val message: Int? = null,
    val loadFailed: Boolean = false,
)

internal sealed interface DirectDownloadEvent {
    data object Enqueued : DirectDownloadEvent
    data class Convert(val uri: Uri) : DirectDownloadEvent
    data class ImportVideo(val id: String) : DirectDownloadEvent
    data class Open(val uri: Uri, val mime: String) : DirectDownloadEvent
    data class Save(val id: String, val filename: String) : DirectDownloadEvent
}

@HiltViewModel
internal class DirectDownloadsViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val repository: DirectDownloadRepository,
    private val library: LocalMusicLibrary,
    private val player: MusicPlayer,
    private val conversion: VideoAudioConversion,
) : ViewModel() {
    private val _state = MutableStateFlow(DirectDownloadsState())
    val state = _state.asStateFlow()
    private val eventChannel = Channel<DirectDownloadEvent>(Channel.BUFFERED)
    val events = eventChannel.receiveAsFlow()
    private var observer: Job? = null

    fun observe() {
        observer?.cancel()
        _state.update { it.copy(loadFailed = false) }
        observer = viewModelScope.launch {
            try {
                repository.observeTasks().collect { tasks -> _state.update { it.copy(tasks = tasks) } }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _state.update { it.copy(loadFailed = true) }
            }
        }
    }

    fun stopObserving() {
        observer?.cancel()
        observer = null
    }

    fun enqueue(url: String, name: String) {
        if (_state.value.submitting) return
        try {
            DirectDownloadInput.parse(url, name)
        } catch (_: IllegalArgumentException) {
            feedback(R.string.direct_download_invalid_url)
            return
        }
        _state.update { it.copy(submitting = true, retryBlockedId = null, error = null, message = null) }
        viewModelScope.launch {
            try {
                repository.enqueue(url, name)
                refresh()
                eventChannel.send(DirectDownloadEvent.Enqueued)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                feedback(R.string.direct_download_action_failed)
            } finally {
                _state.update { it.copy(submitting = false) }
            }
        }
    }

    fun cancel(id: String) = action(id) { repository.cancel(id) }
    fun retry(id: String) = action(id) {
        val taskId = repository.retry(id)
        if (taskId != null && taskId != id) {
            _state.update { it.copy(retryBlockedId = id) }
        }
    }
    fun remove(id: String) = action(id) { repository.remove(id) }

    fun importAudio(id: String, play: Boolean = false) = action(id) {
        val (task, uri) = repository.completed(id)
        if (task.media?.kind != DirectMediaKind.AUDIO) throw IOException("Not audio")
        val track = library.storeDownloadedAudio(uri, task.importKey, task.mediaFilename())
        repository.markImported(id, expectedImportKey = task.importKey)
        if (play) player.playQueue(listOf(track.toPlayableTrack()), 0,
            AppLocaleManager.wrap(context).getString(R.string.earhaven_local_songs), enableRadioContinuation = false)
        _state.update { it.copy(message = R.string.direct_download_imported) }
    }

    fun convert(id: String) = action(id) {
        val (task, uri) = repository.completed(id)
        if (task.media?.canConvertToMp3 != true) {
            feedback(R.string.video_audio_unsupported)
            return@action
        }
        if (conversion.hasUnfinishedTask()) {
            feedback(R.string.video_audio_finish_current)
            return@action
        }
        eventChannel.send(DirectDownloadEvent.Convert(uri))
    }

    fun openVideoImport(id: String) = action(id) {
        val (task, _) = repository.completed(id)
        if (task.media?.canImportVideo != true) {
            feedback(R.string.video_audio_no_audio)
            return@action
        }
        eventChannel.send(DirectDownloadEvent.ImportVideo(id))
    }

    fun open(id: String) = action(id) {
        val (task, uri) = repository.completed(id)
        eventChannel.send(DirectDownloadEvent.Open(uri, task.media?.mime ?: "video/*"))
    }

    fun prepareSave(id: String) {
        if (_state.value.busyId != null) return
        val task = _state.value.tasks.firstOrNull { it.id == id && it.media != null } ?: return
        // No pending refresh/lock may swallow the document-picker result. save() revalidates the file.
        eventChannel.trySend(DirectDownloadEvent.Save(id, task.mediaFilename()))
    }

    fun save(id: String, destination: Uri) = action(id) {
        withContext(Dispatchers.IO) {
            try {
                val (_, source) = repository.completed(id)
                val input = context.contentResolver.openInputStream(source) ?: throw IOException("Source unavailable")
                input.use {
                    val output = context.contentResolver.openOutputStream(destination, "wt") ?: throw IOException("Destination unavailable")
                    output.use {
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val size = input.read(buffer)
                            if (size < 0) break
                            output.write(buffer, 0, size)
                        }
                    }
                }
            } catch (error: Exception) {
                // Never leave a partial file looking like a successful download.
                runCatching { DocumentsContract.deleteDocument(context.contentResolver, destination) }
                throw error
            }
        }
        _state.update { it.copy(message = R.string.direct_download_saved) }
    }

    fun feedback(error: Int) = _state.update { it.copy(error = error, message = null) }

    private fun action(id: String, block: suspend () -> Unit) {
        if (_state.value.busyId != null) return
        _state.update { it.copy(busyId = id, retryBlockedId = null, error = null, message = null) }
        viewModelScope.launch {
            try {
                block()
                refresh()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                feedback(R.string.direct_download_action_failed)
            } finally {
                _state.update { it.copy(busyId = null) }
            }
        }
    }

    private suspend fun refresh() {
        val tasks = repository.tasks()
        _state.update { it.copy(tasks = tasks) }
    }
}
