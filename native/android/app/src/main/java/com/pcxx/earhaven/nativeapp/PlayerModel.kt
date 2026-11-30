package com.pcxx.earhaven.nativeapp

import android.app.Application
import android.content.ComponentName
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.Player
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
import com.pcxx.earhaven.nativeapp.domain.PlaybackMode
import com.pcxx.earhaven.nativeapp.domain.playNextDestination
import com.pcxx.earhaven.nativeapp.features.PlayerPresentation
import dagger.hilt.android.lifecycle.HiltViewModel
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
    private val playbackSession: AndroidPlaybackSession,
) : AndroidViewModel(application), PlayerPresentation {
    override val state = playbackSession.state
    override var tracks: List<AudioItem> by mutableStateOf(emptyList())
        private set
    override var notice: String? by mutableStateOf(null)
        private set
    override var importReport: ImportReport? by mutableStateOf(null)
        private set
    private var loadingLibrary by mutableStateOf(true)
    private var importing by mutableStateOf(false)
    override val busy: Boolean get() = loadingLibrary || importing
    override val isImporting: Boolean get() = importing

    private val app = application.applicationContext
    private val storage = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val mainExecutor = Executor { command -> main.post(command) }
    private var importBatchId = 0L
    private var mediaController: MediaController? = null
    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var pendingCommand: ((MediaController) -> Unit)? = null
    private var commandRevision = 0L
    @Volatile
    private var cleared = false

    private val sessionListener = object : MediaController.Listener {
        override fun onDisconnected(controller: MediaController) {
            if (mediaController !== controller) return
            mediaController = null
            connectionFailed()
        }
    }

    init {
        connectToSession()
        viewModelScope.launch {
            playbackCheckpointSaveFailed.collect { failed ->
                if (failed) notice = "播放进度暂未保存，继续播放或再次暂停时会重试。"
            }
        }
        storage.execute {
            val result = runCatching { store.load().items }
            publish {
                result.onSuccess { tracks = it }
                    .onFailure { notice = "资料库暂时无法读取，请重新打开应用后重试。" }
                loadingLibrary = false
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
            val connected = runCatching { future.get() }.getOrNull()
            if (connected == null || !connected.isConnected) {
                connected?.release()
                connectionFailed()
                return@addListener
            }
            mediaController = connected
            val command = pendingCommand
            pendingCommand = null
            command?.let { executeCommand(connected, it) }
        }, mainExecutor)
    }

    private fun connectionFailed() {
        pendingCommand = null
        commandRevision++
        notice = "播放控制服务暂时不可用，请重试。"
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

    override fun play(id: String) = sendAudio(PLAY_AUDIO_ACTION, id)

    override fun playFromQueue(id: String) = sendAudio(PLAY_QUEUE_AUDIO_ACTION, id)

    private fun sendAudio(action: String, id: String) {
        send(action, Bundle().apply { putString(EXTRA_AUDIO_ID, id) }, "无法打开这条音频，请刷新资料库后重试。")
    }

    override fun toggle() {
        val playback = state.value
        if (playback.current == null && !playback.preparing) {
            val first = tracks.firstOrNull()
            if (first == null) notice = "请先导入一段音频。" else play(first.id)
            return
        }
        control { controller ->
            if (state.value.playWhenReady) controller.pause() else controller.play()
        }
    }

    override fun seek(ms: Long) = control { controller ->
        if (controller.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)) controller.seekTo(ms)
    }

    override fun next() = control { controller ->
        if (controller.isCommandAvailable(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)) controller.seekToNextMediaItem()
    }

    override fun previous() = control { controller ->
        if (controller.isCommandAvailable(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)) controller.seekToPreviousMediaItem()
    }

    override fun moveQueueItemNext(id: String) = control { controller ->
        if (!controller.isCommandAvailable(Player.COMMAND_CHANGE_MEDIA_ITEMS)) return@control
        val itemIndex = (0 until controller.mediaItemCount)
            .firstOrNull { controller.getMediaItemAt(it).mediaId == id } ?: return@control
        val destination = playNextDestination(controller.currentMediaItemIndex, itemIndex, controller.mediaItemCount)
            ?: return@control
        controller.moveMediaItem(itemIndex, destination)
    }

    override fun setPlaybackMode(mode: PlaybackMode) {
        send(SET_PLAYBACK_MODE_ACTION, Bundle().apply { putString(EXTRA_PLAYBACK_MODE, mode.name) }, "暂时无法切换播放模式。")
    }

    override fun startSleepTimer(minutes: Int) {
        if (sleepTimerDurationMs(minutes) == null) return
        val arguments = Bundle().apply { putInt(EXTRA_SLEEP_TIMER_MINUTES, minutes) }
        send(SET_SLEEP_TIMER_ACTION, arguments, "睡眠定时暂时无法设置，请重试。")
    }

    override fun sleepAfterCurrent() = setSleepTimerEnd(SLEEP_TIMER_END_CURRENT)

    override fun sleepAfterQueue() = setSleepTimerEnd(SLEEP_TIMER_END_QUEUE)

    private fun setSleepTimerEnd(mode: String) {
        val arguments = Bundle().apply { putString(EXTRA_SLEEP_TIMER_END, mode) }
        send(SET_SLEEP_TIMER_ACTION, arguments, "睡眠定时暂时无法设置，请重试。")
    }

    override fun cancelSleepTimer() {
        send(CANCEL_SLEEP_TIMER_ACTION, Bundle.EMPTY, "睡眠定时暂时无法取消，请重试。")
    }

    private fun send(action: String, arguments: Bundle, failure: String) = control { controller ->
        val revision = commandRevision
        val result = controller.sendCustomCommand(SessionCommand(action, Bundle.EMPTY), arguments)
        result.addListener({
            if (cleared || revision != commandRevision || mediaController !== controller) return@addListener
            if (runCatching { result.get().resultCode != SessionResult.RESULT_SUCCESS }.getOrDefault(true)) {
                notice = failure
            }
        }, mainExecutor)
    }

    private fun control(command: (MediaController) -> Unit) {
        if (cleared) return
        commandRevision++
        notice = null
        val controller = mediaController
        if (controller == null) {
            pendingCommand = command
            connectToSession()
        } else {
            executeCommand(controller, command)
        }
    }

    private fun executeCommand(controller: MediaController, command: (MediaController) -> Unit) {
        try {
            command(controller)
        } catch (_: IllegalStateException) {
            controller.release()
            if (mediaController === controller) mediaController = null
            connectionFailed()
        }
    }

    override fun clearNotice() {
        if (state.value.notice != null) {
            control { it.sendCustomCommand(SessionCommand(CLEAR_PLAYBACK_NOTICE_ACTION, Bundle.EMPTY), Bundle.EMPTY) }
        } else {
            notice = null
        }
    }

    private fun publish(action: () -> Unit) {
        main.post { if (!cleared) action() }
    }

    override fun onCleared() {
        cleared = true
        pendingCommand = null
        val controller = mediaController
        mediaController = null
        controller?.release()
        val future = controllerFuture
        controllerFuture = null
        future?.let(MediaController::releaseFuture)
        storage.shutdown()
        super.onCleared()
    }
}
