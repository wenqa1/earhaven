package com.lastwave.app.ui.videoimport

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lastwave.app.R
import com.lastwave.app.data.download.DirectDownloadRepository
import com.lastwave.app.data.download.mediaFilename
import com.lastwave.app.data.generate.GeneratedTrack
import com.lastwave.app.data.videoimport.VideoAudioImporter
import com.lastwave.app.data.videoimport.VideoAudioSnapshot
import com.lastwave.app.data.videoimport.VideoAudioSource
import com.lastwave.app.data.videoimport.VideoCoverFrame
import com.lastwave.app.data.videoimport.videoAudioMessage
import com.lastwave.app.data.webdav.WebDavException
import com.lastwave.app.data.webdav.WebDavRepository
import com.lastwave.app.playback.MusicPlayer
import com.lastwave.app.playback.hasLocalVideoUrl
import com.lastwave.app.playback.mediaIdKey
import com.lastwave.app.playback.toPlayableTrack
import com.lastwave.app.ui.webdav.messageRes
import com.lastwave.app.util.AppLocaleManager
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal data class LocalVideoImportState(
    val coverEditUrl: String? = null,
    val video: VideoAudioSource? = null,
    val cover: CoverSelection? = null,
    val result: GeneratedTrack? = null,
    val progressMessage: Int? = null,
    val downloadPercent: Int? = null,
    val error: Int? = null,
) {
    val editing: Boolean get() = coverEditUrl != null
    val busy: Boolean get() = progressMessage != null
    val saving: Boolean get() = progressMessage == R.string.local_video_saving
}

@HiltViewModel
internal class LocalVideoImportViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val importer: VideoAudioImporter,
    private val webDav: WebDavRepository,
    private val downloads: DirectDownloadRepository,
    private val player: MusicPlayer,
    savedState: SavedStateHandle,
) : ViewModel() {
    private val editUrl = savedState.get<String>("edit")
    private val remoteUri = savedState.get<String>("remote")?.let(Uri::parse)
    private val downloadId = savedState.get<String>("download")
    val canSelectFile = editUrl == null && remoteUri == null && downloadId == null

    private val _state = MutableStateFlow(LocalVideoImportState(coverEditUrl = editUrl))
    val state = _state.asStateFlow()
    private var preview: VideoAudioSnapshot? = null
    private var downloadAttempt: String? = null

    init {
        if (!canSelectFile) load()
    }

    fun load(localUri: Uri? = null) {
        if (_state.value.busy || (canSelectFile && localUri == null)) return
        _state.value = LocalVideoImportState(
            coverEditUrl = editUrl,
            progressMessage = if (remoteUri != null) R.string.webdav_video_downloading else R.string.video_audio_reading,
        )
        viewModelScope.launch {
            releasePreview()
            downloadAttempt = null
            try {
                val video = when {
                    editUrl != null -> importer.inspectSavedVideo(editUrl)
                    remoteUri != null -> {
                        val snapshot = webDav.downloadVideo(remoteUri) { percent ->
                            _state.update { it.copy(downloadPercent = percent) }
                        }
                        preview = snapshot
                        _state.value = LocalVideoImportState(progressMessage = R.string.video_audio_reading)
                        importer.inspectForImport(remoteUri, snapshot)
                    }
                    downloadId != null -> {
                        val (task, uri) = downloads.completed(downloadId)
                        if (task.media?.canImportVideo != true) throw IOException("Downloaded video is unavailable")
                        downloadAttempt = task.importKey
                        val inspected = importer.inspectForImport(uri)
                        if (inspected.savedTrack == null) {
                            inspected.copy(title = task.mediaFilename().substringBeforeLast('.'))
                        } else {
                            inspected
                        }
                    }
                    else -> importer.inspectForImport(checkNotNull(localUri))
                }
                preview = video.snapshot
                val coverEditUrl = editUrl ?: video.savedTrack?.url?.takeIf { downloadId != null }
                _state.value = LocalVideoImportState(
                    coverEditUrl = coverEditUrl,
                    video = video,
                    cover = video.suggestedFrame
                        ?.takeIf { coverEditUrl == null && video.currentArtwork == null }
                        ?.asSelection(automatic = true),
                )
            } catch (cancelled: CancellationException) {
                releasePreview()
                throw cancelled
            } catch (error: Exception) {
                releasePreview()
                val fallback = if (remoteUri != null) R.string.webdav_video_read_failed else R.string.video_audio_read_failed
                _state.value = LocalVideoImportState(
                    coverEditUrl = editUrl,
                    error = (error as? WebDavException)?.problem?.messageRes() ?: error.videoAudioMessage(fallback),
                )
            }
        }
    }

    fun selectFrame(frame: VideoCoverFrame) = selectCover(frame.asSelection())

    fun selectSuggestedCover() {
        val frame = _state.value.video?.suggestedFrame ?: return
        selectCover(frame.asSelection(automatic = true))
    }

    fun selectTime(timeMs: Long) {
        val video = _state.value.video ?: return
        readCover { importer.frameAt(video, timeMs)?.asSelection() }
    }

    fun selectImage(uri: Uri) = readCover { CoverSelection(importer.readPhoto(uri)) }

    private fun selectCover(cover: CoverSelection) {
        if (!_state.value.busy) _state.update { it.copy(cover = cover, error = null) }
    }

    private fun readCover(read: suspend () -> CoverSelection?) {
        if (_state.value.busy || _state.value.video == null) return
        _state.update { it.copy(progressMessage = R.string.video_audio_reading_cover, error = null) }
        viewModelScope.launch {
            val cover = try {
                read()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            _state.update {
                it.copy(
                    cover = cover ?: it.cover,
                    progressMessage = null,
                    error = R.string.video_audio_cover_failed.takeIf { cover == null },
                )
            }
        }
    }

    fun save() {
        val before = _state.value
        val video = before.video ?: return
        if (before.busy || (before.editing && before.cover == null)) return
        _state.value = before.copy(progressMessage = R.string.local_video_saving, error = null)
        viewModelScope.launch {
            try {
                val track = if (before.coverEditUrl == null) importer.importVideo(video, before.cover?.bitmap)
                else importer.saveVideoCover(before.coverEditUrl, checkNotNull(before.cover).bitmap)
                if (before.cover != null) player.updateLocalVideoArtwork(track.url, track.artworkUrl)
                if (downloadId != null) {
                    try {
                        downloads.markImported(downloadId, expectedImportKey = downloadAttempt)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        Log.w("LocalVideoImport", "Could not update the download card after import")
                    }
                }
                releasePreview()
                _state.value = LocalVideoImportState(coverEditUrl = before.coverEditUrl, result = track)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                _state.value = before.copy(error = error.videoAudioMessage(R.string.local_video_save_failed))
            }
        }
    }

    fun play(): Boolean {
        val track = _state.value.result ?: return false
        if (player.isCasting) {
            _state.update { it.copy(error = R.string.local_video_cast_unavailable) }
            return false
        }
        val playable = track.toPlayableTrack()
        player.playQueue(
            listOf(playable),
            sourceLabel = AppLocaleManager.wrap(context).getString(R.string.earhaven_local_songs),
            enableRadioContinuation = false,
        )
        return player.state.value.current?.mediaIdKey() == playable.mediaIdKey()
    }

    fun shouldReopenPlayerAfterEdit(): Boolean =
        editUrl != null && player.state.value.current?.hasLocalVideoUrl(editUrl) == true

    private fun releasePreview() {
        preview?.file?.delete()
        preview = null
    }

    override fun onCleared() {
        releasePreview()
        super.onCleared()
    }
}

private fun VideoCoverFrame.asSelection(automatic: Boolean = false) = CoverSelection(bitmap, timeMs, automatic)
