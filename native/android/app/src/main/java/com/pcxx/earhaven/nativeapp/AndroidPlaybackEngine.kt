package com.pcxx.earhaven.nativeapp

import android.os.Handler
import android.os.SystemClock
import android.util.Log
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.pcxx.earhaven.nativeapp.domain.AudioItem
import com.pcxx.earhaven.nativeapp.domain.PlaybackMode
import com.pcxx.earhaven.nativeapp.domain.PlaybackState
import com.pcxx.earhaven.nativeapp.domain.PlaybackStatus
import com.pcxx.earhaven.nativeapp.domain.SleepTimerState
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@UnstableApi
internal class AndroidPlaybackEngine(
    private val player: ExoPlayer,
    private val store: LibraryStore,
    private val session: AndroidPlaybackSession,
    private val sleepTimer: SleepTimer,
) : Player.Listener {
    private enum class Selection { RESTORE, LIBRARY, QUEUE }

    private data class ResolvedPlayback(
        val queue: List<AudioItem>,
        val item: AudioItem,
        val source: PlaybackSource,
        val positionMs: Long,
    )

    private data class InstalledPlayback(
        val item: AudioItem,
        val identity: PlaybackIdentity,
        var ready: Boolean = false,
    )

    private val handler = Handler(player.applicationLooper)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val policy = PlaybackEnginePolicy()
    private val checkpoints = ServicePlaybackCheckpoints(store, handler)
    private val knownLocations = mutableMapOf<String, String>()
    private var queue = emptyList<AudioItem>()
    private var queueIds = emptyList<String>()
    private var installed: InstalledPlayback? = null
    private var loadJob: Job? = null
    private var selection = Selection.RESTORE
    private var mode = PlaybackMode.SINGLE
    private var loadFailed = false
    private var notice: String? = null
    private var endEvent: PlaybackIdentity? = null
    private var installingAutoplay: PlaybackIdentity? = null
    private var lastCheckpointMs = 0L
    private var closed = false
    private val ticker = object : Runnable {
        override fun run() {
            publish(refreshController = false)
            if (SystemClock.elapsedRealtime() - lastCheckpointMs >= 5_000L) save()
            scheduleTick()
        }
    }

    init {
        player.addListener(this)
    }

    val sessionPlayer = SessionPlaybackPlayer(player, this)
    val snapshot: PlaybackState get() = session.state.value
    val waitingForSource: Boolean get() = policy.pending != null || policy.continuing

    fun restore() = startLoad(Selection.RESTORE, audioId = null, playWhenReady = false)

    fun selectAudio(audioId: String) {
        sleepTimer.expireIfDue()
        startLoad(Selection.LIBRARY, audioId, playWhenReady = true)
    }

    fun selectQueuedAudio(audioId: String): Boolean {
        if (audioId !in queueIds) return false
        sleepTimer.expireIfDue()
        startLoad(Selection.QUEUE, audioId, playWhenReady = true)
        return true
    }

    fun setMode(value: PlaybackMode) {
        mode = value
        publish()
    }

    fun clearNotice() {
        notice = null
        publish(refreshController = false)
    }

    fun setPlaying(play: Boolean) {
        if (!play) {
            interrupt()
            if (player.playWhenReady) player.pause()
            save()
            publish()
            return
        }
        sleepTimer.expireIfDue()
        if (policy.continuing) return
        val pending = policy.pending
        val active = installed
        when {
            pending != null -> {
                if (!pending.playWhenReady) startLoad(selection, pending.audioId, playWhenReady = true)
            }
            active == null -> startLoad(Selection.RESTORE, audioId = null, playWhenReady = true)
            player.playerError != null -> startLoad(Selection.QUEUE, active.item.id, playWhenReady = true)
            else -> {
                loadFailed = false
                notice = null
                if (player.playbackState == Player.STATE_IDLE) {
                    // ExoPlayer.stop retains the installed source and position for prepare.
                    if (policy.completed) {
                        policy.seek(0L, actualDuration(active))
                        player.seekTo(0L)
                    }
                    active.ready = false
                    player.prepare()
                } else if (policy.completed || player.playbackState == Player.STATE_ENDED) {
                    if (!canSeek(active)) {
                        startLoad(Selection.QUEUE, active.item.id, playWhenReady = true)
                        return
                    }
                    seek(0L)
                }
                policy.play()
                player.play()
                publish()
            }
        }
    }

    fun stop() {
        interrupt()
        save()
        if (player.playWhenReady) player.pause()
        player.stop()
        publish()
    }

    fun seek(positionMs: Long) {
        val active = installed ?: return
        if (!canSeek(active)) return
        val duration = actualDuration(active)
        val position = boundedPosition(positionMs, duration)
        policy.seek(position, duration)
        player.seekTo(position)
        publish()
    }

    fun step(offset: Int) {
        if (waitingForSource) return
        val id = installed?.item?.id ?: return
        val next = queue.getOrNull(queueIds.indexOf(id) + offset) ?: return
        sleepTimer.expireIfDue()
        startLoad(Selection.QUEUE, next.id, playWhenReady = true)
    }

    fun move(fromIndex: Int, toIndex: Int, newIndex: Int) {
        if (!snapshot.canEditQueue || fromIndex !in queue.indices || toIndex !in (fromIndex + 1)..queue.size) return
        val moved = queue.subList(fromIndex, toIndex)
        setQueue(queue.toMutableList().apply {
            subList(fromIndex, toIndex).clear()
            addAll(newIndex.coerceIn(0, size), moved)
        })
        save()
        publish()
    }

    private fun startLoad(origin: Selection, audioId: String?, playWhenReady: Boolean, sleepQueueRevision: Long? = null) {
        loadJob?.cancel()
        save()
        val request = policy.begin(audioId, playWhenReady, sleepQueueRevision)
        selection = origin
        loadFailed = false
        notice = null
        val requestedQueue = queue
        val preferredLocation = audioId?.let(knownLocations::get)
        publish()
        loadJob = scope.launch {
            val loaded = try {
                withContext(Dispatchers.IO) { resolve(request, origin, requestedQueue, preferredLocation) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (policy.discard(request)) {
                    sleepTimer.cancelEndOfQueue(request.sleepQueueRevision)
                    loadFailed = installed == null || player.playerError != null
                    notice = "无法打开这条音频，请检查文件后重试。"
                    publish()
                }
                return@launch
            }
            if (loaded == null) {
                if (policy.discard(request)) publish()
            } else {
                install(request, loaded)
            }
        }
    }

    private fun resolve(
        request: PlaybackLoad,
        origin: Selection,
        requestedQueue: List<AudioItem>,
        preferredLocation: String?,
    ): ResolvedPlayback? {
        awaitPlaybackCheckpointWrites()
        val library = if (origin == Selection.QUEUE) null else store.load()
        val restored = library?.playback
        val items = library?.items ?: requestedQueue
        val byId = items.associateBy(AudioItem::id)
        val item = when (origin) {
            Selection.LIBRARY, Selection.QUEUE -> byId[request.audioId] ?: throw IOException()
            Selection.RESTORE -> byId[restored?.currentId] ?: items.firstOrNull().takeIf { request.playWhenReady }
        } ?: return null
        val restoredQueue = if (origin == Selection.RESTORE) restored?.queueIds.orEmpty().mapNotNull(byId::get) else items
        val nextQueue = restoredQueue.takeIf { list -> list.any { it.id == item.id } } ?: items
        val location = preferredLocation ?: restored?.takeIf { it.currentId == item.id }?.locationId
        val source = store.resolveAudio(item.id, location) ?: throw IOException()
        val position = store.readPosition(item.id, source.locationId)
        return ResolvedPlayback(nextQueue, item, source, position)
    }

    private fun install(request: PlaybackLoad, loaded: ResolvedPlayback) {
        if (request != policy.pending) return
        if (request.playWhenReady && sleepTimer.expireIfDue()) return
        val previous = installed
        val position = if (previous != null && previous.item.id == loaded.item.id &&
            previous.identity.locationId == loaded.source.locationId && previous.ready &&
            nativeIdentity() == previous.identity && player.playerError == null
        ) {
            if (policy.completed || player.playbackState == Player.STATE_ENDED) 0L else player.currentPosition
        } else {
            loaded.positionMs
        }
        save()
        val identity = policy.install(request, loaded.item.id, loaded.source.locationId) ?: return
        installed = InstalledPlayback(loaded.item, identity)
        installingAutoplay = identity.takeIf { request.playWhenReady }
        knownLocations[loaded.item.id] = loaded.source.locationId
        setQueue(loaded.queue)
        endEvent = null
        if (player.playWhenReady) player.pause()
        val media = MediaItem.Builder()
            .setMediaId(loaded.item.id)
            .setUri(loaded.source.uri)
            .setMediaMetadata(playbackMetadata(loaded.item))
            .setTag(identity)
            .build()
        player.setMediaItem(media, boundedPosition(position, loaded.item.durationMs))
        player.prepare()
        // A synchronous focus or route callback can interrupt preparation before playback starts.
        if (installingAutoplay == identity) {
            installingAutoplay = null
            player.play()
        }
        publish()
    }

    override fun onPlaybackSuppressionReasonChanged(playbackSuppressionReason: Int) {
        if (playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS) setPlaying(false)
    }

    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
        if (playWhenReady) return
        when (reason) {
            Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM -> endEvent = nativeIdentity()
            Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS,
            Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY,
            Player.PLAY_WHEN_READY_CHANGE_REASON_SUPPRESSED_TOO_LONG -> {
                interrupt()
                if (player.playWhenReady) player.pause()
            }
            Player.PLAY_WHEN_READY_CHANGE_REASON_REMOTE,
            Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST -> Unit
        }
    }

    override fun onPlayerError(error: PlaybackException) {
        val identity = nativeIdentity()
        if (!waitingForSource && identity != null && identity == policy.active && player.playerError === error) {
            sleepTimer.cancelEndOfQueue(identity.sleepQueueRevision)
            Log.w("EarHaven", "Playback failed (${error.errorCodeName})")
            notice = "无法播放这条音频，请检查文件格式。"
        }
    }

    override fun onEvents(player: Player, events: Player.Events) {
        val active = installed
        if (active != null && nativeIdentity() == active.identity && player.playbackState == Player.STATE_READY) {
            active.ready = true
        }
        val end = endEvent
        endEvent = null
        if (end != null) onNaturalEnd(end)
        if (events.containsAny(
                Player.EVENT_TIMELINE_CHANGED,
                Player.EVENT_PLAYBACK_STATE_CHANGED,
                Player.EVENT_POSITION_DISCONTINUITY,
                Player.EVENT_PLAY_WHEN_READY_CHANGED,
                Player.EVENT_IS_PLAYING_CHANGED,
                Player.EVENT_PLAYER_ERROR,
            )
        ) {
            save()
            scheduleTick()
        }
        publish(refreshController = false)
    }

    private fun onNaturalEnd(identity: PlaybackIdentity) {
        if (identity != nativeIdentity() || player.playWhenReady) return
        val following = queue.getOrNull(queueIds.indexOf(identity.audioId) + 1)
        if (sleepTimer.expireIfDue()) {
            // Record a real completion even when the wall-clock deadline wins the transport race.
            if (policy.naturalEnd(identity, mode, hasNext = following != null) != null) save()
            return
        }
        val end = policy.naturalEnd(identity, mode, hasNext = following != null, timer = sleepTimer.state) ?: return
        if (end.finishesTimer) sleepTimer.cancel()
        if (end.action == EndAction.PAUSE) return
        val sleepQueueRevision = sleepTimer.endOfQueueRevision.takeIf { end.continuesTimer }
        handler.post {
            if (closed || sleepTimer.expireIfDue() || !policy.claimContinuation(end)) return@post
            when (end.action) {
                EndAction.NEXT -> following?.let {
                    startLoad(Selection.QUEUE, it.id, playWhenReady = true, sleepQueueRevision = sleepQueueRevision)
                }
                EndAction.REPEAT -> setPlaying(true)
                EndAction.PAUSE -> Unit
            }
        }
    }

    private fun interrupt() {
        policy.interrupt()
        installingAutoplay = null
        loadJob?.cancel()
        loadJob = null
    }

    private fun setQueue(items: List<AudioItem>) {
        val nextIds = items.map(AudioItem::id)
        if (sleepTimer.state == SleepTimerState.EndOfQueue && replacesPlaybackQueue(queueIds, nextIds)) {
            sleepTimer.cancel()
        }
        queue = items
        queueIds = nextIds
    }

    private fun nativeIdentity(): PlaybackIdentity? = player.currentMediaItem?.localConfiguration?.tag as? PlaybackIdentity

    private fun canSeek(active: InstalledPlayback): Boolean = active.ready && !waitingForSource &&
        nativeIdentity() == active.identity && player.playerError == null &&
        (player.playbackState == Player.STATE_READY || player.playbackState == Player.STATE_ENDED) &&
        player.isCurrentMediaItemSeekable

    private fun actualDuration(active: InstalledPlayback): Long = player.duration.takeIf { it > 0L }
        ?: active.item.durationMs.coerceAtLeast(0L)

    private fun checkpoint(): PlaybackCheckpoint? {
        if (player.playbackState == Player.STATE_IDLE) return null
        val active = installed?.takeIf { it.identity == nativeIdentity() } ?: return null
        val state = when {
            player.playerError != null -> CheckpointPlaybackState.FAILED
            policy.completed -> CheckpointPlaybackState.ENDED
            player.playbackState == Player.STATE_READY -> CheckpointPlaybackState.READY
            player.playbackState == Player.STATE_ENDED && active.ready -> CheckpointPlaybackState.READY
            else -> CheckpointPlaybackState.WAITING
        }
        return playbackCheckpoint(active.identity, player.currentPosition, actualDuration(active), queueIds, state)
    }

    private fun save() {
        checkpoints.save(checkpoint())
        lastCheckpointMs = SystemClock.elapsedRealtime()
    }

    private fun scheduleTick() {
        handler.removeCallbacks(ticker)
        if (player.isPlaying) handler.postDelayed(ticker, 250L)
    }

    private fun publish(refreshController: Boolean = true) {
        val previous = snapshot
        val active = installed
        val pending = policy.pending
        val matching = active != null && nativeIdentity() == active.identity
        val error = matching && player.playerError != null
        val playWhenReady = pending?.playWhenReady ?: (policy.continuing || matching && !error && player.playWhenReady)
        val status = when {
            waitingForSource -> PlaybackStatus.BUFFERING
            error || loadFailed -> PlaybackStatus.ERROR
            !matching -> PlaybackStatus.IDLE
            policy.completed && player.playbackState != Player.STATE_IDLE -> PlaybackStatus.ENDED
            player.playbackState == Player.STATE_BUFFERING -> PlaybackStatus.BUFFERING
            player.isPlaying -> PlaybackStatus.PLAYING
            else -> PlaybackStatus.PAUSED
        }
        val realPosition = active?.takeIf { matching && it.ready && !waitingForSource && !error }
        val duration = realPosition?.let(::actualDuration) ?: previous.durationMs
        session.publish(previous.copy(
            queue = queue,
            current = active?.item,
            positionMs = if (realPosition == null) previous.positionMs else boundedPosition(player.currentPosition, duration),
            durationMs = duration,
            status = status,
            sessionId = pending?.sessionId ?: active?.identity?.sessionId,
            locationId = active?.identity?.locationId,
            mode = mode,
            playWhenReady = playWhenReady,
            canEditQueue = matching && !waitingForSource && player.playbackState != Player.STATE_IDLE && queue.size > 1,
            canSeek = active?.let(::canSeek) == true,
            notice = notice,
        ))
        if (refreshController) sessionPlayer.refresh()
    }

    fun close() {
        closed = true
        scope.cancel()
        handler.removeCallbacks(ticker)
        player.removeListener(this)
        checkpoints.close(checkpoint())
        sessionPlayer.release()
        session.publish(PlaybackState())
    }
}
