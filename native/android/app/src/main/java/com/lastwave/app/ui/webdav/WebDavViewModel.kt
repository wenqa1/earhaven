package com.lastwave.app.ui.webdav

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lastwave.app.data.generate.LocalAudioFormats
import com.lastwave.app.data.webdav.WEBDAV_SCHEME
import com.lastwave.app.data.webdav.WebDavEntry
import com.lastwave.app.data.webdav.WebDavEntryKind
import com.lastwave.app.data.webdav.WebDavException
import com.lastwave.app.data.webdav.WebDavFolder
import com.lastwave.app.data.webdav.WebDavPlaylist
import com.lastwave.app.data.webdav.WebDavProblem
import com.lastwave.app.data.webdav.WebDavRepository
import com.lastwave.app.playback.MusicPlayer
import com.lastwave.app.playback.PlayableTrack
import com.lastwave.app.playback.isWebDavTrack
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.HttpUrl
import javax.inject.Inject

internal data class WebDavUiState(
    val address: String = "",
    val username: String = "",
    val editing: Boolean = false,
    val renaming: Boolean = false,
    val busy: Boolean = false,
    val playlist: WebDavPlaylist? = null,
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
    private var operation: Job? = null

    init {
        refresh()
    }

    fun edit() = _state.update { it.copy(editing = true, problem = null) }

    fun cancelEdit() = _state.update { it.copy(editing = false, problem = null) }

    fun editPlaylistName() = _state.update { it.copy(renaming = true, problem = null) }

    fun cancelPlaylistRename() = _state.update { it.copy(renaming = false, problem = null) }

    fun renamePlaylist(name: String) = perform {
        val playlist = _state.value.playlist ?: return@perform
        if (name.isBlank()) return@perform
        val renamed = repository.renamePlaylist(playlist.connectionId, name)
        _state.update { it.copy(playlist = renamed, renaming = false) }
    }

    fun connect(address: String, username: String, password: String) = perform {
        val folder = repository.connect(address, username, password)
        val prefix = "$WEBDAV_SCHEME://${folder.playlist.connectionId}/"
        if (player.state.value.queue.any { it.isWebDavTrack() && !it.playbackUrl.orEmpty().startsWith(prefix) }) {
            stopRemotePlayback()
        }
        _state.update { it.copy(
            address = folder.url.toString(),
            username = username.trim(),
            playlist = folder.playlist,
            folder = folder,
            breadcrumbs = emptyList(),
            editing = false,
        ) }
    }

    fun refresh() = perform {
        val saved = repository.savedConnection()
        _state.update { current ->
            val sameConnection = saved?.playlist?.connectionId == current.playlist?.connectionId
            current.copy(
                address = saved?.address.orEmpty(),
                username = saved?.username.orEmpty(),
                playlist = saved?.playlist,
                folder = current.folder.takeIf { sameConnection },
                breadcrumbs = current.breadcrumbs.takeIf { sameConnection }.orEmpty(),
            )
        }
        val path = _state.value.breadcrumbs
        browse(path.lastOrNull()?.url, path)
    }

    fun open(entry: WebDavEntry) {
        when (entry.kind) {
            WebDavEntryKind.FOLDER -> {
                val path = _state.value.breadcrumbs + entry
                perform { browse(entry.url, path) }
            }
            WebDavEntryKind.AUDIO, WebDavEntryKind.VIDEO_WITH_AUDIO_PLAYBACK -> play(entry)
            WebDavEntryKind.VIDEO -> Unit
        }
    }

    fun videoReference(entry: WebDavEntry): String? {
        val current = _state.value
        val folder = current.folder ?: return null
        if (current.busy || !entry.canConvertVideo || entry !in folder.entries) return null
        return folder.reference(entry)
    }

    fun goUp() = perform(replaceRunning = true) {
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

    fun playAll() = play()

    private fun play(entry: WebDavEntry? = null) {
        val folder = _state.value.folder ?: return
        val audio = folder.entries.filter {
            it.kind == WebDavEntryKind.AUDIO || (it == entry && it.kind == WebDavEntryKind.VIDEO_WITH_AUDIO_PLAYBACK)
        }
        val startIndex = if (entry == null) 0 else audio.indexOf(entry)
        if (_state.value.busy || audio.isEmpty() || startIndex < 0) return
        if (player.isCasting) {
            _state.update { it.copy(problem = WebDavProblem.CAST) }
            return
        }
        val tracks = audio.map {
            PlayableTrack(
                title = it.name,
                artist = "WebDAV",
                playbackUrl = folder.reference(it),
                playbackMimeType = LocalAudioFormats.mimeFor(it.url.pathSegments.last()),
            )
        }
        player.playQueue(tracks, startIndex = startIndex, sourceLabel = "WebDAV", enableRadioContinuation = false)
    }

    private fun stopRemotePlayback() {
        if (player.state.value.queue.any(PlayableTrack::isWebDavTrack)) player.stopAndClear(clearSession = true)
    }

    private fun perform(replaceRunning: Boolean = false, action: suspend () -> Unit) {
        if (_state.value.busy && !replaceRunning) return
        operation?.cancel()
        _state.update { it.copy(busy = true, problem = null) }
        operation = viewModelScope.launch {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: WebDavException) {
                if (isActive) _state.update { it.copy(problem = e.problem) }
            } finally {
                if (isActive) _state.update { it.copy(busy = false) }
            }
        }
    }
}
