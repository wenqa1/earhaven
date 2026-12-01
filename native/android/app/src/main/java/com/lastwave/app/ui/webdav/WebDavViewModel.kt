package com.lastwave.app.ui.webdav

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lastwave.app.data.generate.LocalAudioFormats
import com.lastwave.app.data.webdav.WEBDAV_SCHEME
import com.lastwave.app.data.webdav.WebDavEntry
import com.lastwave.app.data.webdav.WebDavException
import com.lastwave.app.data.webdav.WebDavFolder
import com.lastwave.app.data.webdav.WebDavProblem
import com.lastwave.app.data.webdav.WebDavRepository
import com.lastwave.app.playback.MusicPlayer
import com.lastwave.app.playback.PlayableTrack
import com.lastwave.app.playback.isWebDavTrack
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import okhttp3.HttpUrl
import javax.inject.Inject

internal data class WebDavUiState(
    val address: String = "",
    val username: String = "",
    val editing: Boolean = false,
    val busy: Boolean = false,
    val folder: WebDavFolder? = null,
    val breadcrumbs: List<WebDavEntry> = emptyList(),
    val problem: WebDavProblem? = null,
)

@HiltViewModel
internal class WebDavViewModel @Inject constructor(
    private val repository: WebDavRepository,
    private val player: MusicPlayer,
) : ViewModel() {
    private val _state = MutableStateFlow(WebDavUiState())
    val state = _state.asStateFlow()

    init {
        refresh()
    }

    fun edit() = _state.update { it.copy(editing = true, problem = null) }

    fun cancelEdit() = _state.update { it.copy(editing = false, problem = null) }

    fun connect(address: String, username: String, password: String) = perform {
        val folder = repository.connect(address, username, password)
        val prefix = "$WEBDAV_SCHEME://${folder.connectionId}/"
        if (player.state.value.queue.any { it.isWebDavTrack() && !it.playbackUrl.orEmpty().startsWith(prefix) }) {
            stopRemotePlayback()
        }
        _state.update { it.copy(
            address = folder.url.toString(),
            username = username.trim(),
            folder = folder,
            breadcrumbs = emptyList(),
            editing = false,
        ) }
    }

    fun refresh() = perform {
        val saved = repository.savedAddress()
        _state.update { it.copy(address = saved?.first.orEmpty(), username = saved?.second.orEmpty()) }
        val path = _state.value.breadcrumbs
        browse(path.lastOrNull()?.url, path)
    }

    fun open(entry: WebDavEntry) {
        if (!entry.isFolder) {
            play(entry)
            return
        }
        val path = _state.value.breadcrumbs + entry
        perform { browse(entry.url, path) }
    }

    fun goUp() = perform {
        val path = _state.value.breadcrumbs.dropLast(1)
        _state.update { it.copy(folder = null, breadcrumbs = path) }
        browse(path.lastOrNull()?.url, path)
    }

    fun removeConnection() = perform {
        stopRemotePlayback()
        repository.clear()
        _state.value = WebDavUiState(busy = false)
    }

    private suspend fun browse(url: HttpUrl?, path: List<WebDavEntry>) {
        val result = repository.browse(url)
        _state.update { it.copy(folder = result, breadcrumbs = if (result == null) emptyList() else path) }
    }

    private fun play(entry: WebDavEntry) {
        val folder = _state.value.folder ?: return
        if (player.isCasting) {
            _state.update { it.copy(problem = WebDavProblem.CAST) }
            return
        }
        val audio = folder.entries.filterNot(WebDavEntry::isFolder)
        val startIndex = audio.indexOf(entry)
        if (startIndex < 0) return
        val tracks = audio.map {
            PlayableTrack(
                title = it.name,
                artist = "WebDAV",
                playbackUrl = folder.playbackUrl(it),
                playbackMimeType = LocalAudioFormats.mimeFor(it.url.pathSegments.last()),
            )
        }
        player.playQueue(tracks, startIndex = startIndex, sourceLabel = "WebDAV")
    }

    private fun stopRemotePlayback() {
        if (player.state.value.queue.any(PlayableTrack::isWebDavTrack)) player.stopAndClear(clearSession = true)
    }

    private fun perform(action: suspend () -> Unit) {
        if (_state.value.busy) return
        _state.update { it.copy(busy = true, problem = null) }
        viewModelScope.launch {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: WebDavException) {
                _state.update { it.copy(problem = e.problem) }
            } finally {
                _state.update { it.copy(busy = false) }
            }
        }
    }
}
