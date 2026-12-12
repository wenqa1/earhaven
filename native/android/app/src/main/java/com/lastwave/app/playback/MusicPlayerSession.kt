package com.lastwave.app.playback

import android.content.Context
import android.content.Intent
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.os.SystemClock
import androidx.annotation.MainThread
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import com.lastwave.app.data.local.musicHapticsConfig
import com.lastwave.app.data.localmusic.importedVideoDirectory
import com.lastwave.app.data.fnmusic.FnMusicException
import com.lastwave.app.data.lyrics.LyricLine
import com.lastwave.app.data.lyrics.LyricsResult
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheWriter
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.database.StandaloneDatabaseProvider
import android.media.MediaCodecList
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.RendererCapabilities
import androidx.media3.exoplayer.dash.DashMediaSource
import androidx.media3.exoplayer.audio.AudioCapabilities
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer
import androidx.media3.exoplayer.drm.DrmSessionManager
import androidx.media3.exoplayer.drm.DrmSessionManagerProvider
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.exoplayer.source.ShuffleOrder.DefaultShuffleOrder
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.mp3.Mp3Extractor
import androidx.media3.extractor.ts.AdtsExtractor
import com.lastwave.app.R
import com.lastwave.app.data.download.Fmp4IndexBuilder
import com.lastwave.app.data.plugin.SegmentedMpdBuilder
import coil.imageLoader
import coil.request.ImageRequest
import com.lastwave.app.data.discover.DiscoverRepository
import com.lastwave.app.data.generate.GeneratedTrack
import com.lastwave.app.data.generate.youtubeVideoIdOrNull
import com.lastwave.app.data.local.MiscSettings
import com.lastwave.app.data.local.CacheStoragePolicy
import com.lastwave.app.data.local.AdaptiveCacheEvictor
import com.lastwave.app.data.local.EqualizerPreferences
import com.lastwave.app.data.local.SettingsPreferences
import com.lastwave.app.data.local.db.DownloadedTrackEntity
import com.lastwave.app.data.music.InnerTubeMusicApi
import com.lastwave.app.data.music.ConfirmedUnplayableMediaException
import com.lastwave.app.data.music.YouTubeAudioStream
import com.lastwave.app.data.music.YouTubeMusicTrack
import com.lastwave.app.data.music.YOUTUBE_WEB_USER_AGENT
import com.lastwave.app.data.lossless.LosslessAudioStream
import com.lastwave.app.data.lossless.LosslessMusicApi
import com.lastwave.app.data.network.NetworkMonitor
import com.lastwave.app.data.playlist.PlaylistRepository
import com.lastwave.app.data.plugin.ModuleDrmFactory
import com.lastwave.app.data.plugin.SegmentedDashBridge
import com.lastwave.app.data.plugin.stableCacheKey
import com.lastwave.app.data.recommend.RecommendationRepository
import com.lastwave.app.data.ytmusic.YtMusicAuthManager
import com.lastwave.app.playback.resolve.MetadataLog
import com.lastwave.app.playback.resolve.PlaybackStartupLog
import com.lastwave.app.playback.resolve.StreamCache
import com.lastwave.app.playback.resolve.StreamResolveCoordinator
import com.lastwave.app.playback.resolve.TrackIdentity
import com.lastwave.app.playback.resolve.playbackIdentity
import com.lastwave.app.playback.resolve.toYouTubeAudioStream
import com.lastwave.app.playback.usb.UsbExclusivePrefs
import com.lastwave.app.widget.WidgetUpdater
import kotlinx.coroutines.flow.first
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.isActive
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import javax.inject.Inject
import javax.inject.Singleton
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random


internal fun MusicPlayer.restorePlaybackSession(): Boolean =
        restoreFnMusicPlaybackSession() ?: restorePreferencesPlaybackSession()

/**
 * Reads the queue encrypted with the FnOS Music session key. Returns null
 * when no record exists so the shared-preferences session can be tried. A
 * damaged record is deleted rather than retried on every launch.
 */
private fun MusicPlayer.restoreFnMusicPlaybackSession(): Boolean? {
        val raw = try {
            fnMusicRepository.loadPlaybackQueue()
        } catch (_: FnMusicException) {
            runCatching { fnMusicRepository.clearPlaybackQueue() }
            return null
        } ?: return null
        val session = runCatching {
            persistenceJson.decodeFromString<PersistedPlaybackSession>(raw)
        }.getOrElse {
            runCatching { fnMusicRepository.clearPlaybackQueue() }
            return null
        }
        return restorePersistedPlaybackSession(session, PlaybackSessionStore.FN_MUSIC)
    }

private fun MusicPlayer.restorePreferencesPlaybackSession(): Boolean {
        val raw = playbackPreferences.getString(PLAYBACK_SESSION_KEY, null) ?: return false
        val session = runCatching {
            persistenceJson.decodeFromString<PersistedPlaybackSession>(raw)
        }.getOrElse {
            clearPersistedPlaybackSession()
            return false
        }
        return restorePersistedPlaybackSession(session, PlaybackSessionStore.PREFERENCES)
    }

private fun MusicPlayer.restorePersistedPlaybackSession(
        session: PersistedPlaybackSession,
        store: PlaybackSessionStore,
    ): Boolean {
        val savedVideoDirectory = importedVideoDirectory(appContext.filesDir)
        val restoredEntries = session.queue.withIndex()
            .filter { (_, track) ->
                track.title.isNotBlank() && track.artist.isNotBlank() &&
                    (!track.isLocalVideo() || track.savedVideoFile(savedVideoDirectory)
                        ?.let { it.isFile && it.length() > 0L } == true)
            }
        val restoredQueue = restoredEntries.map { (_, it) ->
            val isLocal = it.playbackUrl?.let { url ->
                url.startsWith("/") || url.startsWith("content://") || url.startsWith("file://")
            } == true
            // The encrypted FnOS Music record keeps its private references
            // and the FnOS URLs its session can replay; the shared-preferences
            // record may never hold a remote URL.
            if (isLocal || (store == PlaybackSessionStore.FN_MUSIC && it.isFnMusicTrack())) it
            else it.copy(playbackUrl = null, playbackMimeType = null)
        }
        if (restoredQueue.isEmpty()) {
            clearPersistedPlaybackSession()
            return false
        }
        val restoredIndex = restoredEntries.indexOfFirst { it.index >= session.currentIndex }
            .takeIf { it >= 0 } ?: restoredQueue.lastIndex
        val sameCurrent = restoredEntries[restoredIndex].index == session.currentIndex
        val restoredPosition = if (sameCurrent) session.positionMs.coerceAtLeast(0) else 0L
        val restoredTrack = restoredQueue[restoredIndex]
        discoverQueueActive = session.isEndlessQueue && session.sourceLabel == "Discover"
        radioQueueActive = session.isEndlessQueue && session.sourceLabel != "Discover" && autoplaySimilarEnabled
        val restoredDuration = session.durationMs.takeIf { sameCurrent && it > 0L }
            ?: restoredTrack.durationMs
            ?: findKnownDuration(restoredTrack)
            ?: 0L
        resetPlayhead(restoredPosition, restoredTrack.mediaIdKey())
        _state.update { live -> MusicPlayerState(
            current = restoredTrack,
            queue = restoredQueue,
            queueEntryIds = List(restoredQueue.size) { newQueueEntryId() },
            currentIndex = restoredIndex,
            sourceLabel = session.sourceLabel,
            isEndlessQueue = session.isEndlessQueue,
            positionMs = restoredPosition,
            durationMs = restoredDuration,
            shuffleEnabled = session.shuffleEnabled,
            repeatMode = session.repeatMode,
            speed = session.speed,
            pitch = session.pitch,
        ).withSubsystemStateFrom(live, replacesQueue = true) }
        localVideoUriPermissions.updateActiveQueue(restoredQueue)
        localVideoUriPermissions.updateSavedQueue(restoredQueue)
        durationOwnerMediaId = restoredTrack.mediaIdKey()
        pendingRestoredSession = session.copy(
            queue = restoredQueue,
            currentIndex = restoredIndex,
            positionMs = restoredPosition,
            durationMs = restoredDuration,
            shuffleOrder = session.shuffleOrder.takeIf { restoredEntries.size == session.queue.size }.orEmpty(),
        )
        persistedQueueStore = store
        if (store == PlaybackSessionStore.FN_MUSIC) {
            // The queue lives in exactly one store; the preferences record,
            // if any, belongs to an older queue.
            synchronized(playbackPersistenceLock) {
                playbackPreferences.edit().remove(PLAYBACK_SESSION_KEY).apply()
            }
        }
        restoredTrack.videoId?.takeIf(String::isNotBlank)?.let { videoId ->
            applicationScope.launch(Dispatchers.IO) { innerTube.warmPlaybackCipher(videoId) }
        }
        return true
    }

    /**
     * Narrow gate for the dead-videoId rematch: only explicit unplayability
     * (video removed, region-locked, no playable format) â€” never transient
     * network trouble, which must reach the normal retry path untouched.
     */
internal fun MusicPlayer.isDeadVideoIdFailure(error: Throwable): Boolean =
        error.causeChain().any { cause ->
            cause is ConfirmedUnplayableMediaException ||
                (cause is java.io.IOException && cause.message?.let { msg ->
                    msg.contains("Unable to resolve a playable audio stream", ignoreCase = true) ||
                    msg.contains("No reliable YouTube Music match found", ignoreCase = true) ||
                    msg.contains("No playable match found", ignoreCase = true)
                } == true)
        }

internal fun MusicPlayer.isExplicitlyUnplayableFailure(error: Throwable): Boolean =
        error.causeChain().any { cause ->
            cause is ConfirmedUnplayableMediaException ||
                (cause is java.io.IOException && cause.message?.let { msg ->
                    msg.contains("No reliable YouTube Music match found", ignoreCase = true) ||
                    msg.contains("No playable match found", ignoreCase = true) ||
                    msg.contains("Unable to resolve a playable audio stream", ignoreCase = true) ||
                    msg.contains("No video ID or search query available", ignoreCase = true) ||
                    msg.contains("Rejected mismatched stream", ignoreCase = true) ||
                    msg.contains("No audio stream available", ignoreCase = true)
                } == true)
        }

internal fun MusicPlayer.isUnsupportedMediaFailure(error: Throwable): Boolean =
        error.causeChain().filterIsInstance<PlaybackException>().any {
            it.errorCode in PERMANENT_PLAYBACK_ERROR_CODES
        }

internal fun Throwable.causeChain(): Sequence<Throwable> =
        generateSequence(this) { it.cause }.take(12)

internal fun MusicPlayer.persistPlaybackSession() {
        val snapshot = _state.value
        val sourceQueue = snapshot.queue.ifEmpty {
            snapshot.current?.let(::listOf).orEmpty()
        }
        localVideoUriPermissions.updateActiveQueue(sourceQueue)
        // NAS paths and temporary video documents are not reopened on a cold
        // start. WebDAV queues keep their existing no-persist behaviour.
        if (sourceQueue.isEmpty() || sourceQueue.any(PlayableTrack::isWebDavTrack)) return
        val savedVideoDirectory = importedVideoDirectory(appContext.filesDir)
        if (sourceQueue.any { it.isLocalVideo() && it.savedVideoFile(savedVideoDirectory) == null }) {
            persistenceGeneration++
            playbackPersistenceJob?.cancel()
            playbackPersistenceJob = null
            lastPersistedSignature = ""
            persistedQueueStore = null
            synchronized(playbackPersistenceLock) {
                playbackPreferences.edit().remove(PLAYBACK_SESSION_KEY).apply()
                runCatching { fnMusicRepository.clearPlaybackQueue() }
            }
            localVideoUriPermissions.updateSavedQueue(emptyList())
            return
        }
        val sourceIndex = snapshot.currentIndex.coerceIn(sourceQueue.indices)
        // A queue that fits is saved whole. Trimming played songs off the
        // front shrank playlists after a restart, and under shuffle those
        // "earlier" list positions are usually songs that have not played yet.
        val startIndex = if (sourceQueue.size <= MAX_PERSISTED_QUEUE_SIZE) 0
        else (sourceIndex - RESTORED_PREVIOUS_TRACKS).coerceAtLeast(0)
        val endIndex = minOf(sourceQueue.size, startIndex + MAX_PERSISTED_QUEUE_SIZE)
        val persistedQueue = sourceQueue.subList(startIndex, endIndex).map {
            val isLocal = it.playbackUrl?.let { url ->
                url.startsWith("/") || url.startsWith("content://") || url.startsWith("file://")
            } == true
            // The encrypted FnOS Music record keeps its private references;
            // the shared-preferences record may never hold a remote URL.
            if (isLocal || it.isFnMusicTrack()) it
            else it.copy(playbackUrl = null, playbackMimeType = null)
        }
        // The store follows the saved window, not the whole queue: a long
        // queue can leave its only FnOS Music track outside the window, and
        // the encrypted record must then still hold the window's remote URLs.
        val store = playbackSessionStore(persistedQueue) ?: return
        val persistedIndex = sourceIndex - startIndex
        val persistedShuffleOrder = if (
            snapshot.shuffleEnabled && startIndex == 0 && endIndex == sourceQueue.size &&
            Looper.myLooper() == Looper.getMainLooper() && playerDelegate.isInitialized() &&
            player.shuffleModeEnabled && player.mediaItemCount == sourceQueue.size
        ) currentPlayOrder() else emptyList()
        val signature = buildString {
            append(store).append('|')
            append(persistedQueue.size).append('|')
            append(persistedIndex).append('|')
            append(persistedQueue[persistedIndex].queueKey()).append('|')
            append(snapshot.positionMs / POSITION_PERSIST_INTERVAL_MS).append('|')
            append(snapshot.sourceLabel).append('|')
            append(snapshot.isEndlessQueue).append('|')
            append(snapshot.shuffleEnabled).append('|')
            append(snapshot.repeatMode).append('|')
            append(snapshot.speed).append('|')
            append(snapshot.pitch).append('|')
            append(persistedShuffleOrder.hashCode())
        }
        if (signature == lastPersistedSignature) {
            localVideoUriPermissions.updateSavedQueue(persistedQueue)
            return
        }
        val currentDuration = snapshot.durationMs.takeIf { it > 0L }
            ?: snapshot.current?.durationMs
            ?: 0L
        val session = PersistedPlaybackSession(
            queue = persistedQueue,
            currentIndex = persistedIndex,
            positionMs = snapshot.positionMs.coerceAtLeast(0),
            sourceLabel = snapshot.sourceLabel,
            isEndlessQueue = snapshot.isEndlessQueue,
            shuffleEnabled = snapshot.shuffleEnabled,
            repeatMode = snapshot.repeatMode,
            speed = snapshot.speed,
            pitch = snapshot.pitch,
            durationMs = currentDuration,
            shuffleOrder = persistedShuffleOrder,
        )
        lastPersistedSignature = signature
        val generation = ++persistenceGeneration
        playbackPersistenceJob?.cancel()
        playbackPersistenceJob = applicationScope.launch(Dispatchers.IO) {
            val encoded = runCatching { persistenceJson.encodeToString(session) }.getOrNull()
                ?: return@launch
            synchronized(playbackPersistenceLock) {
                if (generation == persistenceGeneration) {
                    val saved = if (store == PlaybackSessionStore.FN_MUSIC) {
                        runCatching { fnMusicRepository.savePlaybackQueue(encoded) }.isSuccess
                    } else {
                        playbackPreferences.edit().putString(PLAYBACK_SESSION_KEY, encoded).apply()
                        true
                    }
                    if (saved) {
                        // Keep exactly one resumable queue across both stores.
                        if (store == PlaybackSessionStore.FN_MUSIC) {
                            playbackPreferences.edit().remove(PLAYBACK_SESSION_KEY).apply()
                        } else if (persistedQueueStore == PlaybackSessionStore.FN_MUSIC) {
                            runCatching { fnMusicRepository.clearPlaybackQueue() }
                        }
                        persistedQueueStore = store
                        localVideoUriPermissions.updateSavedQueue(persistedQueue)
                    }
                }
            }
        }
    }

internal fun PlayableTrack.savedVideoFile(directory: File): File? {
    if (!isLocalVideo()) return null
    val path = playbackUrl ?: return null
    val localPath = when {
        path.startsWith("file://") -> Uri.parse(path).path ?: return null
        path.startsWith("/") -> path
        else -> return null
    }
    return File(localPath).takeIf { it.parentFile == directory }
}

internal fun MusicPlayer.clearPersistedPlaybackSession() {
        pendingRestoredSession = null
        persistenceGeneration++
        playbackPersistenceJob?.cancel()
        playbackPersistenceJob = null
        lastPersistedSignature = ""
        persistedQueueStore = null
        synchronized(playbackPersistenceLock) {
            playbackPreferences.edit().remove(PLAYBACK_SESSION_KEY).apply()
            runCatching { fnMusicRepository.clearPlaybackQueue() }
        }
        localVideoUriPermissions.clearQueues()
    }

