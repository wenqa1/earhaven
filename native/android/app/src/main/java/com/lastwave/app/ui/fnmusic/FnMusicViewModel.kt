package com.lastwave.app.ui.fnmusic

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lastwave.app.data.fnmusic.FN_MUSIC_PAGE_SIZE
import com.lastwave.app.data.fnmusic.FnMusicConnection
import com.lastwave.app.data.fnmusic.FnMusicException
import com.lastwave.app.data.fnmusic.FnMusicPlaylist
import com.lastwave.app.data.fnmusic.FnMusicProblem
import com.lastwave.app.data.fnmusic.FnMusicRepository
import com.lastwave.app.data.fnmusic.FnMusicTrack
import com.lastwave.app.playback.MusicPlayer
import com.lastwave.app.playback.PlayableTrack
import com.lastwave.app.playback.isFnMusicTrack
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

internal sealed interface FnMusicLibraryView {
    data object AllTracks : FnMusicLibraryView
    data object Playlists : FnMusicLibraryView
    data class PlaylistTracks(val playlist: FnMusicPlaylist) : FnMusicLibraryView
}

internal enum class FnMusicOperation { RESTORE, SIGN_IN, BROWSE, NEXT_PAGE, SIGN_OUT }

internal data class FnMusicFailure(val operation: FnMusicOperation, val problem: FnMusicProblem)

internal enum class FnMusicQueueAction { PLAY_NEXT, ADD_TO_QUEUE }

internal data class FnMusicQueueFailure(val problem: FnMusicProblem)

private data class FnMusicQueueRequest(
    val track: FnMusicTrack,
    val action: FnMusicQueueAction,
    val unknownArtist: String,
)

internal data class FnMusicUiState(
    val connection: FnMusicConnection? = null,
    val authExpired: Boolean = false,
    val libraryView: FnMusicLibraryView = FnMusicLibraryView.AllTracks,
    val playlists: List<FnMusicPlaylist>? = null,
    val tracks: List<FnMusicTrack> = emptyList(),
    val nextPage: Int? = null,
    val operation: FnMusicOperation? = null,
    val failure: FnMusicFailure? = null,
) {
    val busy: Boolean get() = operation != null
    val signedIn: Boolean get() = connection != null && !authExpired
}

@HiltViewModel
internal class FnMusicViewModel @Inject constructor(
    private val repository: FnMusicRepository,
    private val player: MusicPlayer,
) : ViewModel() {
    private val _state = MutableStateFlow(FnMusicUiState())
    val state = _state.asStateFlow()
    private val _castUnsupported = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val castUnsupported = _castUnsupported.asSharedFlow()
    private val _queueFailure = MutableSharedFlow<FnMusicQueueFailure>(extraBufferCapacity = 1)
    val queueFailure = _queueFailure.asSharedFlow()
    private var pendingQueueRequest: FnMusicQueueRequest? = null
    private var operationJob: Job? = null

    init {
        restore()
        viewModelScope.launch {
            player.queueOperationFailures.collect { track ->
                if (track.isFnMusicTrack()) {
                    _queueFailure.tryEmit(FnMusicQueueFailure(FnMusicProblem.SERVER))
                }
            }
        }
    }

    private fun restore() = perform(FnMusicOperation.RESTORE) {
        val connection = repository.connection() ?: return@perform
        _state.update { it.copy(connection = connection) }
        loadContent()
    }

    fun signIn(address: String, username: String, password: String) {
        if (_state.value.signedIn || address.isBlank() || username.isBlank() || password.isEmpty()) return
        perform(FnMusicOperation.SIGN_IN) {
            val connection = repository.connect(address, username, password)
            stopFnMusicPlayback()
            _state.value = FnMusicUiState(connection = connection, operation = FnMusicOperation.BROWSE)
            loadContent()
        }
    }

    fun showAllTracks() = browse(FnMusicLibraryView.AllTracks)

    fun showPlaylists() = browse(FnMusicLibraryView.Playlists)

    fun backToPlaylists(): Boolean {
        val current = _state.value
        if (current.libraryView !is FnMusicLibraryView.PlaylistTracks ||
            current.operation == FnMusicOperation.SIGN_OUT
        ) return false
        operationJob?.cancel()
        _state.update { it.copy(operation = null) }
        showPlaylists()
        return true
    }

    fun openPlaylist(playlist: FnMusicPlaylist) {
        if (_state.value.playlists?.contains(playlist) == true) {
            browse(FnMusicLibraryView.PlaylistTracks(playlist))
        }
    }

    private fun browse(libraryView: FnMusicLibraryView) {
        val current = _state.value
        if (!current.signedIn || current.libraryView == libraryView) return
        perform(FnMusicOperation.BROWSE) {
            _state.update { it.copy(libraryView = libraryView, tracks = emptyList(), nextPage = null) }
            if (libraryView != FnMusicLibraryView.Playlists || _state.value.playlists == null) loadContent()
        }
    }

    fun refresh() {
        if (!_state.value.signedIn) return
        perform(FnMusicOperation.BROWSE) { loadContent() }
    }

    fun loadMore() {
        val current = _state.value
        val page = current.nextPage ?: return
        if (!current.signedIn || current.libraryView == FnMusicLibraryView.Playlists) return
        perform(FnMusicOperation.NEXT_PAGE) { loadTracks(page) }
    }

    fun retry() {
        when (_state.value.failure?.operation) {
            FnMusicOperation.RESTORE -> restore()
            FnMusicOperation.BROWSE -> refresh()
            FnMusicOperation.NEXT_PAGE -> loadMore()
            FnMusicOperation.SIGN_OUT -> signOut()
            FnMusicOperation.SIGN_IN, null -> Unit
        }
    }

    fun signOut() = perform(FnMusicOperation.SIGN_OUT) {
        stopFnMusicPlayback()
        repository.disconnect()
        stopFnMusicPlayback()
        _state.value = FnMusicUiState()
    }

    fun play(index: Int, track: FnMusicTrack, sourceLabel: String, unknownArtist: String) {
        val current = _state.value
        val connection = current.connection ?: return
        if (!current.signedIn || current.busy || current.tracks.getOrNull(index) != track) return
        if (player.isCasting) {
            _castUnsupported.tryEmit(Unit)
            return
        }
        val queue = current.tracks.map {
            PlayableTrack(
                title = it.title,
                artist = it.artist.ifBlank { unknownArtist },
                album = it.album,
                playbackUrl = connection.reference(it.id),
                durationMs = it.durationMs,
            )
        }
        player.playQueue(queue, startIndex = index, sourceLabel = sourceLabel, enableRadioContinuation = false)
    }

    fun playNext(track: FnMusicTrack, unknownArtist: String) =
        queueTrack(FnMusicQueueRequest(track, FnMusicQueueAction.PLAY_NEXT, unknownArtist))

    fun addToQueue(track: FnMusicTrack, unknownArtist: String) =
        queueTrack(FnMusicQueueRequest(track, FnMusicQueueAction.ADD_TO_QUEUE, unknownArtist))

    /** Retries the last append that could not be queued. */
    fun retryQueue() {
        pendingQueueRequest?.let(::queueTrack)
    }

    private fun queueTrack(request: FnMusicQueueRequest) {
        val current = _state.value
        val connection = current.connection
        if (current.busy) return
        if (!current.signedIn || connection == null) {
            _queueFailure.tryEmit(FnMusicQueueFailure(FnMusicProblem.AUTH))
            return
        }
        if (current.tracks.none { it.id == request.track.id }) return
        if (player.isCasting) {
            _castUnsupported.tryEmit(Unit)
            return
        }
        pendingQueueRequest = request
        val playable = try {
            PlayableTrack(
                title = request.track.title,
                artist = request.track.artist.ifBlank { request.unknownArtist },
                album = request.track.album,
                playbackUrl = connection.reference(request.track.id),
                durationMs = request.track.durationMs,
            )
        } catch (error: FnMusicException) {
            _queueFailure.tryEmit(FnMusicQueueFailure(error.problem))
            return
        }
        try {
            when (request.action) {
                FnMusicQueueAction.PLAY_NEXT -> player.playNext(playable)
                FnMusicQueueAction.ADD_TO_QUEUE -> player.addToQueue(playable)
            }
        } catch (_: Exception) {
            _queueFailure.tryEmit(FnMusicQueueFailure(FnMusicProblem.SERVER))
        }
    }

    private suspend fun loadContent() {
        if (_state.value.libraryView == FnMusicLibraryView.Playlists) {
            val playlists = repository.playlists().distinctBy(FnMusicPlaylist::id)
            _state.update { it.copy(playlists = playlists) }
        } else {
            loadTracks(page = 1)
        }
    }

    private suspend fun loadTracks(page: Int) {
        val playlistId = (_state.value.libraryView as? FnMusicLibraryView.PlaylistTracks)?.playlist?.id
        val result = repository.tracks(playlistId, page)
        val nextPage = (page + 1).takeIf {
            result.tracks.isNotEmpty() && page.toLong() * FN_MUSIC_PAGE_SIZE < result.total
        }
        _state.update {
            it.copy(tracks = if (page == 1) result.tracks else it.tracks + result.tracks, nextPage = nextPage)
        }
    }

    private fun stopFnMusicPlayback() {
        val playback = player.state.value
        if (playback.queue.any(PlayableTrack::isFnMusicTrack) || playback.current?.isFnMusicTrack() == true) {
            player.stopAndClear(clearSession = true)
        }
    }

    private fun perform(operation: FnMusicOperation, action: suspend () -> Unit) {
        if (_state.value.busy) return
        _state.update { it.copy(operation = operation, failure = null) }
        operationJob = viewModelScope.launch {
            try {
                action()
            } catch (error: FnMusicException) {
                if (!isActive) return@launch
                val current = _state.value
                if (error.problem == FnMusicProblem.AUTH && current.signedIn &&
                    current.operation != FnMusicOperation.SIGN_OUT
                ) {
                    _state.value = FnMusicUiState(connection = current.connection, authExpired = true)
                } else {
                    val failedOperation = current.operation ?: operation
                    _state.update { it.copy(failure = FnMusicFailure(failedOperation, error.problem)) }
                }
            } finally {
                if (isActive) _state.update { it.copy(operation = null) }
            }
        }
    }
}
