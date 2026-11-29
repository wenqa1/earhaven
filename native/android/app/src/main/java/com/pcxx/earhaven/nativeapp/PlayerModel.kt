package com.pcxx.earhaven.nativeapp

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import com.pcxx.earhaven.nativeapp.domain.AudioItem
import com.pcxx.earhaven.nativeapp.domain.ImportItem
import com.pcxx.earhaven.nativeapp.domain.ImportOutcome
import com.pcxx.earhaven.nativeapp.domain.ImportReport
import com.pcxx.earhaven.nativeapp.domain.playNextDestination
import com.pcxx.earhaven.nativeapp.features.PlayerPresentation
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.File
import java.io.InterruptedIOException
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import javax.inject.Inject
import kotlinx.coroutines.launch

@androidx.annotation.OptIn(UnstableApi::class)
@HiltViewModel
internal class PlayerModel @Inject constructor(
    application: Application,
    private val store: LibraryStore,
) : AndroidViewModel(application), PlayerPresentation {
    override var tracks: List<AudioItem> by mutableStateOf(emptyList())
        private set
    override var current: AudioItem? by mutableStateOf(null)
        private set
    override var playing: Boolean by mutableStateOf(false)
        private set
    override var positionMs: Long by mutableLongStateOf(0L)
        private set
    override var durationMs: Long by mutableLongStateOf(0L)
        private set
    override var notice: String? by mutableStateOf(null)
        private set
    override var sleepTimerRemainingMs: Long by mutableLongStateOf(0L)
        private set
    override var importReport: ImportReport? by mutableStateOf(null)
        private set

    private var loadingLibrary by mutableStateOf(true)
    private var importing by mutableStateOf(false)
    private var importBatchId = 0L
    private var preparing by mutableStateOf(false)
    override val busy: Boolean get() = loadingLibrary || importing || preparing
    override val isPreparing: Boolean get() = preparing
    override val isImporting: Boolean get() = importing
    override val playbackQueue: List<AudioItem> by derivedStateOf {
        val tracksById = tracks.associateBy(AudioItem::id)
        queueIds.mapNotNull(tracksById::get)
    }
    override var queueCurrentId: String? by mutableStateOf(null)
        private set
    override var canEditQueue: Boolean by mutableStateOf(false)
        private set

    private val app = application.applicationContext
    private val storage = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val mainExecutor = Executor { command -> main.post(command) }
    private val sleepTimer = SleepTimer(
        preferences = app.getSharedPreferences(SleepTimer.PREFERENCES_NAME, Context.MODE_PRIVATE),
        handler = main,
        onTick = { remaining -> sleepTimerRemainingMs = remaining },
        onFinished = ::finishSleepTimer,
    )
    private var mediaController: MediaController? = null
    private var controllerFuture: ListenableFuture<MediaController>? = null
    @Volatile
    private var cleared = false
    private var desiredPlaying = false
    private var completed = false
    private var validPosition = false
    private var seekInFlight = false
    private var requestedSeek: Long? = null
    private var queueIds: List<String> by mutableStateOf(emptyList())
    private var selectionQueue: List<String>? = null
    private var generation = 0L
    private var transportRevision = 0L
    private var pendingSleepTimerRequest: SleepTimerRequest? = null
    private var sleepTimerRequestRevision = 0L

    private sealed interface SleepTimerRequest {
        data class Start(val minutes: Int) : SleepTimerRequest
        data object Cancel : SleepTimerRequest
    }

    private data class QueuedPlayback(
        val request: Long,
        val mediaItems: List<MediaItem>,
        val selectedIndex: Int,
        val positionMs: Long,
    )

    private var pendingPlayback: QueuedPlayback? = null

    private val sessionListener = object : MediaController.Listener {
        override fun onDisconnected(controller: MediaController) {
            if (mediaController !== controller) return
            mediaController = null
            connectionFailed()
        }
    }

    private val controllerListener = object : Player.Listener {
        override fun onTimelineChanged(timeline: Timeline, reason: Int) {
            syncQueueFromController()
        }

        override fun onAvailableCommandsChanged(availableCommands: Player.Commands) {
            if ((mediaController?.mediaItemCount ?: 0) > 0) syncQueueFromController()
            else canEditQueue = false
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            val remote = controllerForCurrentItem() ?: return
            preparing = playbackState == Player.STATE_BUFFERING
            durationMs = remote.duration.takeUnless { it == C.TIME_UNSET || it < 0L }
                ?: current?.durationMs?.coerceAtLeast(0L)
                ?: 0L
            when (playbackState) {
                Player.STATE_READY -> {
                    positionMs = remote.currentPosition.coerceIn(0L, durationMs)
                    validPosition = true
                    requestedSeek?.let { sendSeek(it) }
                    if (desiredPlaying) remote.play()
                }
                Player.STATE_ENDED -> {
                    desiredPlaying = false
                    playing = false
                    completed = isVerifiedPlaybackEnd(remote.currentPosition, remote.duration)
                    validPosition = completed
                    seekInFlight = false
                    requestedSeek = null
                    positionMs = remote.currentPosition.coerceAtLeast(0L)
                    main.removeCallbacks(positionTicker)
                }
            }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            playing = isPlaying
            val remote = controllerForCurrentItem() ?: return
            if (isPlaying) {
                desiredPlaying = true
                main.removeCallbacks(positionTicker)
                main.post(positionTicker)
            } else {
                main.removeCallbacks(positionTicker)
                if (!seekInFlight) positionMs = remote.currentPosition.coerceAtLeast(0L)
            }
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (controllerForCurrentItem() == null) return
            if (!playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST) transportRevision++
            if (reason != Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS) {
                desiredPlaying = playWhenReady
            }
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            val remote = mediaController ?: return
            val selected = tracks.firstOrNull { it.id == mediaItem?.mediaId } ?: return
            if (current?.id == selected.id) {
                syncQueueFromController()
                return
            }
            generation++
            readControllerItem(remote, selected)
            syncQueueFromController()
        }

        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int,
        ) {
            if (reason == Player.DISCONTINUITY_REASON_SEEK) {
                positionMs = readNativePosition() ?: return
                if (positionMs == 0L || positionMs < durationMs) completed = false
                validPosition = true
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            if (controllerForCurrentItem() != null) playbackFailed()
        }
    }

    private val positionTicker = object : Runnable {
        override fun run() {
            val remote = controllerForCurrentItem() ?: return
            if (cleared || !remote.isPlaying) return
            if (!seekInFlight) positionMs = remote.currentPosition.coerceAtLeast(0L)
            main.postDelayed(this, 250)
        }
    }

    init {
        sleepTimer.restore()
        connectToSession()
        viewModelScope.launch {
            playbackCheckpointSaveFailed.collect { failed ->
                if (failed) notice = "播放进度暂未保存，继续播放或再次暂停时会重试。"
            }
        }
        storage.execute {
            try {
                awaitPlaybackCheckpointWrites()
                val saved = store.load()
                publish {
                    tracks = saved.items
                    if (generation == 0L) {
                        val playback = saved.playback
                        current = saved.items.firstOrNull { it.id == playback.currentId }
                        queueIds = restoredQueue(playback, saved.items)
                        queueCurrentId = current?.id
                        durationMs = current?.durationMs ?: 0L
                        positionMs = playback.positionMs
                        validPosition = current != null
                    }
                    loadingLibrary = false
                    restoreQueueWhenConnected()
                }
            } catch (_: Exception) {
                publish {
                    loadingLibrary = false
                    notice = "资料库暂时无法读取，请重新打开应用后重试。"
                }
            }
        }
    }

    private fun connectToSession() {
        if (cleared || controllerFuture != null || mediaController != null) return
        val future = try {
            val token = SessionToken(app, ComponentName(app, PlaybackService::class.java))
            MediaController.Builder(app, token).setListener(sessionListener).buildAsync()
        } catch (_: Exception) {
            connectionFailed()
            return
        }
        controllerFuture = future
        future.addListener({
            if (controllerFuture !== future || cleared) return@addListener
            controllerFuture = null
            val connected = try {
                future.get()
            } catch (_: Exception) {
                connectionFailed()
                return@addListener
            }
            if (!connected.isConnected) {
                connected.release()
                connectionFailed()
                return@addListener
            }
            mediaController = connected
            connected.addListener(controllerListener)
            dispatchPendingSleepTimerRequest()
            val pending = pendingPlayback
            pendingPlayback = null
            if (pending != null && pending.request == generation) {
                installPlayback(pending)
            } else if (!preparing) {
                restoreQueueWhenConnected()
            }
        }, mainExecutor)
    }

    private fun connectionFailed() {
        if (pendingPlayback?.request == generation) validPosition = true
        if (preparing || pendingPlayback != null) generation++
        pendingPlayback = null
        preparing = false
        desiredPlaying = false
        playing = false
        seekInFlight = false
        canEditQueue = false
        main.removeCallbacks(positionTicker)
        notice = "播放控制服务暂时不可用，请重试。"
    }

    private fun restoreQueueWhenConnected() {
        val remote = mediaController ?: return
        if (loadingLibrary) return
        if (remote.mediaItemCount > 0) {
            val selected = tracks.firstOrNull { it.id == remote.currentMediaItem?.mediaId }
            if (selected != null) {
                selectionQueue = null
                readControllerItem(remote, selected)
            }
            syncQueueFromController()
            return
        }
        if (selectionQueue != null || tracks.isEmpty()) return
        val request = generation
        val library = tracks
        storage.execute {
            val result = runCatching {
                awaitPlaybackCheckpointWrites()
                val playback = store.readPlayback()
                val selected = library.firstOrNull { it.id == playback.currentId } ?: return@runCatching null
                loadMediaItems(restoredQueue(playback, library), selected.id, playback.positionMs, library, request) to selected
            }
            publish {
                if (request != generation || mediaController !== remote || remote.mediaItemCount != 0) return@publish
                result.onSuccess { restored ->
                    if (restored == null) return@onSuccess
                    val (playback, selected) = restored
                    val startPosition = requestedSeek?.takeIf { current?.id == selected.id } ?: playback.positionMs
                    remote.setMediaItems(playback.mediaItems, playback.selectedIndex, startPosition)
                    readControllerItem(remote, selected)
                    syncQueueFromController()
                    remote.prepare()
                }.onFailure {
                    notice = "最近播放的音频暂时不可用，请重新导入。"
                }
            }
        }
    }

    private fun restoredQueue(playback: SavedPlayback, library: List<AudioItem>): List<String> {
        val registered = library.mapTo(HashSet(), AudioItem::id)
        val queue = playback.queueIds.filter { it in registered }
        val currentId = playback.currentId ?: return queue
        return if (currentId in registered && currentId !in queue) library.map(AudioItem::id) else queue
    }

    private fun readSavedPosition(id: String): Long {
        awaitPlaybackCheckpointWrites()
        return store.readPosition(id)
    }

    override fun importFiles(uris: List<Uri>) {
        if (cleared || importing || uris.isEmpty()) return
        importing = true
        val batchId = ++importBatchId
        val selected = uris.toList()
        storage.execute {
            val results = mutableListOf<ImportItem>()
            for ((index, uri) in selected.withIndex()) {
                if (cleared) return@execute
                val name = store.displayName(uri, index + 1)
                val outcome = try {
                    store.importFile(uri, name) { cleared }
                } catch (_: InterruptedIOException) {
                    if (cleared) return@execute
                    ImportOutcome.ReadFailed
                } catch (error: ImportFileException) {
                    error.outcome
                } catch (_: Exception) {
                    ImportOutcome.SaveFailed
                }
                results += ImportItem(name, outcome)
            }
            if (cleared) return@execute
            val refreshed = runCatching { store.load().items }
            val report = ImportReport(results.toList(), libraryRefreshFailed = refreshed.isFailure, batchId = batchId)
            publish {
                refreshed.getOrNull()?.let { tracks = it }
                importReport = report
                importing = false
            }
        }
    }

    override fun clearImportReport() {
        importReport = null
    }

    override fun retryLibraryRefresh() {
        val report = importReport ?: return
        if (cleared || importing || !report.libraryRefreshFailed) return
        importing = true
        storage.execute {
            val refreshed = runCatching { store.load().items }
            publish {
                refreshed.getOrNull()?.let { tracks = it }
                importReport = report.copy(libraryRefreshFailed = refreshed.isFailure)
                importing = false
            }
        }
    }

    override fun play(id: String) {
        select(id, tracks.map { it.id })
    }

    private fun select(id: String, queue: List<String>) {
        if (cleared) return
        val item = tracks.firstOrNull { it.id == id }
        if (item == null) {
            notice = "这条音频已不可用，请重新导入。"
            return
        }
        val sameItem = current?.id == id
        val requestedStart = if (sameItem) {
            requestedSeek ?: when {
                validPosition && completed -> 0L
                validPosition && controllerForCurrentItem()?.playbackState == Player.STATE_READY -> readNativePosition()
                else -> null
            }
        } else null
        val displayedPosition = if (sameItem) positionMs else 0L
        generation++
        val request = generation
        current = item
        canEditQueue = false
        positionMs = requestedStart ?: displayedPosition
        durationMs = item.durationMs.coerceAtLeast(0L)
        validPosition = false
        completed = false
        desiredPlaying = true
        preparing = true
        notice = null
        seekInFlight = false
        requestedSeek = null
        val selectedQueue = if (id in queue) queue.distinct() else queue.distinct() + id
        selectionQueue = selectedQueue
        pendingPlayback = null
        val selectedLibrary = tracks
        storage.execute {
            val result = runCatching {
                val resumePosition = requestedStart ?: readSavedPosition(id)
                loadMediaItems(selectedQueue, id, resumePosition, selectedLibrary, request)
            }
            publish {
                if (request != generation) return@publish
                result.onSuccess { playback ->
                    positionMs = playback.positionMs
                    installPlayback(playback)
                }.onFailure {
                    pendingPlayback = null
                    playbackFailed()
                }
            }
        }
    }

    private fun loadMediaItems(
        ids: List<String>,
        selectedId: String,
        positionMs: Long,
        library: List<AudioItem>,
        request: Long,
    ): QueuedPlayback {
        val tracksById = library.associateBy(AudioItem::id)
        val items = ids.mapNotNull { id ->
            val track = tracksById[id] ?: return@mapNotNull null
            val file = store.audioFile(id)
            if (!file.isFile) return@mapNotNull null
            val metadata = MediaMetadata.Builder()
                .setTitle(track.title)
                .setArtist(track.artist.takeIf(String::isNotBlank))
                .setArtworkUri(track.artworkPath?.let { Uri.fromFile(File(it)) })
                .build()
            MediaItem.Builder()
                .setMediaId(track.id)
                .setUri(Uri.fromFile(file))
                .setMediaMetadata(metadata)
                .build()
        }
        val selectedIndex = items.indexOfFirst { it.mediaId == selectedId }
        check(selectedIndex >= 0) { "Selected audio was not found in the playback queue" }
        val boundedPosition = boundedPosition(positionMs, tracksById.getValue(selectedId).durationMs)
        return QueuedPlayback(request, items, selectedIndex, boundedPosition)
    }

    private fun installPlayback(playback: QueuedPlayback) {
        val remote = mediaController ?: run {
            pendingPlayback = playback
            connectToSession()
            return
        }
        if (playback.request != generation) return
        selectionQueue = null
        remote.setMediaItems(playback.mediaItems, playback.selectedIndex, playback.positionMs)
        syncQueueFromController()
        remote.prepare()
        if (desiredPlaying) remote.play() else remote.pause()
    }

    private fun readControllerItem(remote: MediaController, track: AudioItem) {
        current = track
        durationMs = remote.duration.takeUnless { it == C.TIME_UNSET || it < 0L } ?: track.durationMs.coerceAtLeast(0L)
        positionMs = remote.currentPosition.coerceAtLeast(0L)
        val state = remote.playbackState
        preparing = state == Player.STATE_BUFFERING
        completed = state == Player.STATE_ENDED && isVerifiedPlaybackEnd(positionMs, remote.duration)
        validPosition = state == Player.STATE_READY || completed || (state == Player.STATE_IDLE && remote.playerError == null)
        desiredPlaying = !completed && remote.playWhenReady
        playing = remote.isPlaying
        requestedSeek = null
        seekInFlight = false
        main.removeCallbacks(positionTicker)
        if (playing) main.post(positionTicker)
    }

    private fun syncQueueFromController() {
        val remote = mediaController ?: return
        if (loadingLibrary || !remote.isCommandAvailable(Player.COMMAND_GET_TIMELINE)) {
            canEditQueue = false
            return
        }
        val updatedIds = (0 until remote.mediaItemCount).map { remote.getMediaItemAt(it).mediaId }
        queueCurrentId = remote.currentMediaItem?.mediaId?.takeIf { it in updatedIds }
        canEditQueue = queueCurrentId != null && queueCurrentId == current?.id &&
            remote.isCommandAvailable(Player.COMMAND_CHANGE_MEDIA_ITEMS)
        if (updatedIds != queueIds) queueIds = updatedIds
    }

    override fun playFromQueue(id: String) {
        if (cleared || id !in queueIds) return
        val remote = mediaController
        if (remote == null || remote.mediaItemCount == 0) {
            select(id, queueIds)
            return
        }
        if (!remote.isCommandAvailable(Player.COMMAND_SEEK_TO_MEDIA_ITEM)) return
        if (remote.currentMediaItem?.mediaId == id) {
            generation++
            if (current?.id != id) {
                val selected = tracks.firstOrNull { it.id == id } ?: return
                readControllerItem(remote, selected)
                syncQueueFromController()
            }
            playQueuePosition(remote, remote.currentMediaItemIndex, if (completed) 0L else null)
            return
        }
        val request = ++generation
        val transport = transportRevision
        storage.execute {
            val result = runCatching { readSavedPosition(id) }
            publish {
                if (request != generation || transport != transportRevision || mediaController !== remote) return@publish
                val index = remote.queueIndexOf(id)
                if (index == null) {
                    notice = "这条音频已离开播放队列。"
                    return@publish
                }
                result.onSuccess { playQueuePosition(remote, index, it) }
                    .onFailure { notice = "暂时无法读取这条音频的收听进度。" }
            }
        }
    }

    override fun moveQueueItemNext(id: String) {
        val remote = controllerForCurrentItem() ?: return
        if (cleared || !canEditQueue || !remote.isCommandAvailable(Player.COMMAND_CHANGE_MEDIA_ITEMS)) return
        val itemIndex = remote.queueIndexOf(id) ?: return
        val destination = playNextDestination(remote.currentMediaItemIndex, itemIndex, remote.mediaItemCount) ?: return
        remote.moveMediaItem(itemIndex, destination)
        syncQueueFromController()
    }

    private fun MediaController.queueIndexOf(id: String): Int? =
        (0 until mediaItemCount).firstOrNull { getMediaItemAt(it).mediaId == id }

    private fun playQueuePosition(remote: MediaController, index: Int, startPosition: Long?) {
        if (startPosition != null) {
            readNativePosition()?.let { positionMs = it }
            if (index == remote.currentMediaItemIndex) completed = false
            remote.seekTo(index, startPosition)
        }
        desiredPlaying = true
        if (remote.playbackState == Player.STATE_IDLE) remote.prepare()
        remote.play()
    }

    override fun toggle() {
        if (cleared) return
        transportRevision++
        val remote = mediaController
        if (preparing) {
            desiredPlaying = !desiredPlaying
            if (desiredPlaying) remote?.play() else remote?.pause()
            return
        }
        if (desiredPlaying || playing) {
            desiredPlaying = false
            remote?.pause()
            return
        }
        val currentController = controllerForCurrentItem()
        if (currentController != null) {
            playQueuePosition(currentController, currentController.currentMediaItemIndex, if (completed) 0L else null)
            return
        }
        val id = current?.id ?: tracks.firstOrNull()?.id
        if (id == null) {
            notice = "请先导入一段音频。"
        } else {
            select(id, selectionQueue ?: queueIds.ifEmpty { tracks.map(AudioItem::id) })
        }
    }

    override fun startSleepTimer(minutes: Int) {
        if (sleepTimerDurationMs(minutes) == null) return
        requestSleepTimer(SleepTimerRequest.Start(minutes))
    }

    override fun cancelSleepTimer() {
        requestSleepTimer(SleepTimerRequest.Cancel)
    }

    private fun requestSleepTimer(request: SleepTimerRequest) {
        pendingSleepTimerRequest = request
        sleepTimerRequestRevision++
        dispatchPendingSleepTimerRequest()
    }

    private fun dispatchPendingSleepTimerRequest() {
        val request = pendingSleepTimerRequest ?: return
        val controller = mediaController
        if (controller == null) {
            connectToSession()
            return
        }
        pendingSleepTimerRequest = null
        val revision = sleepTimerRequestRevision
        val command = when (request) {
            is SleepTimerRequest.Start -> SessionCommand(SET_SLEEP_TIMER_ACTION, Bundle.EMPTY)
            SleepTimerRequest.Cancel -> SessionCommand(CANCEL_SLEEP_TIMER_ACTION, Bundle.EMPTY)
        }
        val args = Bundle().apply {
            if (request is SleepTimerRequest.Start) putInt(EXTRA_SLEEP_TIMER_MINUTES, request.minutes)
        }
        val result = controller.sendCustomCommand(command, args)
        result.addListener({
            if (cleared || revision != sleepTimerRequestRevision) return@addListener
            val succeeded = runCatching { result.get().resultCode == SessionResult.RESULT_SUCCESS }
                .getOrDefault(false)
            if (!succeeded) {
                notice = "睡眠定时服务暂时不可用，请重试。"
                return@addListener
            }
            when (request) {
                is SleepTimerRequest.Start -> sleepTimer.start(sleepTimerDurationMs(request.minutes) ?: return@addListener)
                SleepTimerRequest.Cancel -> sleepTimer.cancel()
            }
        }, mainExecutor)
    }

    override fun seek(ms: Long) {
        if (cleared || current == null) return
        val target = boundedPosition(ms, durationMs)
        val remote = controllerForCurrentItem()
        if (remote == null || preparing) {
            requestedSeek = target
            if (validPosition) {
                positionMs = target
                completed = false
            }
            return
        }
        sendSeek(target)
    }

    private fun sendSeek(target: Long) {
        val remote = mediaController ?: return
        val index = remote.currentMediaItemIndex
        if (index !in 0 until remote.mediaItemCount) {
            requestedSeek = target
            return
        }
        seekInFlight = true
        requestedSeek = null
        try {
            remote.seekTo(index, boundedPosition(target, durationMs))
            positionMs = remote.currentPosition.coerceAtLeast(0L)
            completed = false
            validPosition = true
            seekInFlight = false
            if (desiredPlaying) remote.play()
        } catch (_: Exception) {
            seekInFlight = false
            playbackFailed()
        }
    }

    override fun next() = skip(1)
    override fun previous() = skip(-1)

    private fun skip(offset: Int) {
        if (cleared) return
        val remote = controllerForCurrentItem()
        if (remote == null) {
            val index = queueIds.indexOf(current?.id)
            if (index >= 0 && (mediaController?.mediaItemCount ?: 0) == 0) {
                queueIds.getOrNull(index + offset)?.let { select(it, queueIds) }
            }
            return
        }
        if (!remote.isCommandAvailable(Player.COMMAND_SEEK_TO_MEDIA_ITEM)) return
        val target = remote.currentMediaItemIndex + offset
        if (target !in 0 until remote.mediaItemCount) return
        generation++
        playQueuePosition(remote, target, 0L)
    }

    override fun clearNotice() {
        notice = null
    }

    private fun playbackFailed() {
        val position = readNativePosition()
        if (position != null) positionMs = position
        desiredPlaying = false
        playing = false
        preparing = false
        seekInFlight = false
        requestedSeek = null
        validPosition = false
        completed = false
        main.removeCallbacks(positionTicker)
        mediaController?.pause()
        notice = "无法播放这条音频，请检查文件是否完整，或重新导入后重试。"
    }

    private fun finishSleepTimer() {
        notice = "睡眠定时结束，已暂停播放。"
    }

    private fun controllerForCurrentItem(): MediaController? {
        val selectedId = current?.id ?: return null
        return mediaController?.takeIf { it.currentMediaItem?.mediaId == selectedId }
    }

    private fun readNativePosition(): Long? = try {
        controllerForCurrentItem()?.takeIf { it.isConnected && it.playerError == null }
            ?.currentPosition?.coerceAtLeast(0L)
    } catch (_: IllegalStateException) {
        null
    }

    private fun publish(action: () -> Unit) {
        main.post { if (!cleared) action() }
    }

    override fun onCleared() {
        cleared = true
        generation++
        pendingPlayback = null
        main.removeCallbacks(positionTicker)
        sleepTimer.close()
        val controller = mediaController
        mediaController = null
        controller?.removeListener(controllerListener)
        controller?.release()
        val future = controllerFuture
        controllerFuture = null
        future?.let(MediaController::releaseFuture)
        storage.execute { store.close() }
        storage.shutdown()
        super.onCleared()
    }
}
