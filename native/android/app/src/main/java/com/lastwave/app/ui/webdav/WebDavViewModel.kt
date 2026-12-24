package com.lastwave.app.ui.webdav

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lastwave.app.BuildConfig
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
import kotlinx.coroutines.launch
import okhttp3.HttpUrl
import javax.inject.Inject

private const val TAG = "WebDavViewModel"

internal data class WebDavUiState(
    val address: String = "",
    val username: String = "",
    val editing: Boolean = false,
    val renaming: Boolean = false,
    val busy: Boolean = false,
    /**
     * True while the running operation must take precedence over row taps (folder loads,
     * connecting, renaming, removing). A plain refresh leaves rows tappable: a tap cancels
     * the refresh and wins, so the first tap after entering a folder is never swallowed.
     */
    val interactionLocked: Boolean = false,
    val playlist: WebDavPlaylist? = null,
    val folder: WebDavFolder? = null,
    val breadcrumbs: List<WebDavEntry> = emptyList(),
    val problem: WebDavProblem? = null,
)

private enum class WebDavOperation { REFRESH, NAVIGATE, CONNECT, OTHER }

@HiltViewModel
internal class WebDavViewModel @Inject constructor(
    private val repository: WebDavRepository,
    private val player: MusicPlayer,
) : ViewModel() {
    private val _state = MutableStateFlow(WebDavUiState())
    val state = _state.asStateFlow()
    private var operation: Job? = null
    private var operationKind: WebDavOperation? = null
    private var operationSequence = 0L

    init {
        refresh()
    }

    fun edit() = _state.update { it.copy(editing = true, problem = null) }

    fun cancelEdit() = _state.update { it.copy(editing = false, problem = null) }

    fun editPlaylistName() = _state.update { it.copy(renaming = true, problem = null) }

    fun cancelPlaylistRename() = _state.update { it.copy(renaming = false, problem = null) }

    fun renamePlaylist(name: String) = perform(WebDavOperation.OTHER) {
        val playlist = _state.value.playlist ?: return@perform
        if (name.isBlank()) return@perform
        val renamed = repository.renamePlaylist(playlist.connectionId, name)
        _state.update { it.copy(playlist = renamed, renaming = false) }
    }

    fun connect(address: String, username: String, password: String) = perform(WebDavOperation.CONNECT) {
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

    fun refresh() = perform(WebDavOperation.REFRESH) {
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
        val current = _state.value
        log("open kind=${entry.kind} busy=${current.busy} locked=${current.interactionLocked} depth=${current.breadcrumbs.size}")
        when (entry.kind) {
            WebDavEntryKind.FOLDER -> {
                val path = current.breadcrumbs + entry
                // A tap is an explicit user intent: let it supersede a running refresh
                // instead of being dropped by perform's busy guard.
                perform(WebDavOperation.NAVIGATE, replaceRunning = true) { browse(entry.url, path) }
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

    fun goUp() = perform(WebDavOperation.NAVIGATE, replaceRunning = true) {
        val path = _state.value.breadcrumbs.dropLast(1)
        _state.update { it.copy(folder = null, breadcrumbs = path) }
        browse(path.lastOrNull()?.url, path)
    }

    fun removeConnection() = perform(WebDavOperation.OTHER) {
        stopRemotePlayback()
        repository.clear()
        _state.value = WebDavUiState()
    }

    private suspend fun browse(url: HttpUrl?, path: List<WebDavEntry>) {
        log("browse.start depth=${path.size}")
        val result = repository.browse(url)
        log("browse.result depth=${path.size} entries=${result?.entries?.size ?: -1}")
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

    private fun perform(
        kind: WebDavOperation = WebDavOperation.OTHER,
        replaceRunning: Boolean = false,
        action: suspend () -> Unit,
    ) {
        if (_state.value.busy && !replaceRunning) {
            log("perform.skip kind=$kind busy=true")
            return
        }
        val sequence = ++operationSequence
        log("perform.start kind=$kind replace=$replaceRunning previous=${operationKind?.name}")
        operation?.cancel()
        operationKind = kind
        _state.update {
            it.copy(busy = true, interactionLocked = kind != WebDavOperation.REFRESH, problem = null)
        }
        operation = viewModelScope.launch {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: WebDavException) {
                if (sequence == operationSequence) {
                    log("perform.problem kind=$kind problem=${e.problem}")
                    _state.update { it.copy(problem = e.problem) }
                } else {
                    log("perform.problem.stale kind=$kind problem=${e.problem}")
                }
            } finally {
                if (sequence == operationSequence) {
                    log("perform.done kind=$kind")
                    _state.update { it.copy(busy = false, interactionLocked = false) }
                } else {
                    log("perform.done.stale kind=$kind")
                }
            }
        }
    }

    private fun log(event: String) {
        if (BuildConfig.DEBUG) Log.d(TAG, event)
    }
}
