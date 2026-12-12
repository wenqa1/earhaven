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
import com.lastwave.app.util.AppLocaleManager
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
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random


internal fun MusicPlayer.initializeCastImpl(): Boolean = runCatching {
        if (castPlayback == null) {
            val castContext = com.google.android.gms.cast.framework.CastContext.getSharedInstance(appContext)
            castPlayback = com.lastwave.app.playback.cast.CastPlayback(appContext, this, applicationScope, castContext)
            castPlayback?.initialize()
        }
        true
    }.getOrElse {
        android.util.Log.w("MusicPlayer", "Google Cast unavailable", it)
        false
    }

internal fun MusicPlayer.prepareForCast(): MusicPlayerState {
        val snapshot = _state.value
        // A previous receiver's fade bookkeeping must not leak into the new
        // session; the countdown itself keeps running and re-arms the fade.
        resetCastSleepFade()
        pendingRestoredSession = null
        cancelPendingPlaybackResolution()
        queueEnrichmentJob?.cancel()
        discoverQueueLoadJob?.cancel()
        radioQueueLoadJob?.cancel()
        cancelCrossfade()
        if (playerDelegate.isInitialized()) {
            player.stop()
            player.clearMediaItems()
        }
        clearQueueSleepTimer()
        if (snapshot.current != null) ensureForegroundService()
        musicHapticsController.setCastingOrAutoActive(true)
        // While casting, the volume UI shows/controls the cast device.
        _state.update {
            it.copy(
                isCasting = true,
                appVolume = castVolume,
                canSetSleepTimerAtQueueEnd = false,
                queueGeneration = it.queueGeneration + 1,
            )
        }
        return snapshot
    }

internal suspend fun MusicPlayer.resolveCastStream(track: PlayableTrack): ResolvedStream =
        track.playbackUrl?.let { url ->
            if (track.isPrivateRemoteTrack()) {
                throw IOException(AppLocaleManager.wrap(appContext).getString(track.privateRemoteCastError()))
            }
            if (track.isLocalVideo()) throw IOException(AppLocaleManager.wrap(appContext).getString(R.string.local_video_cast_unavailable))
            val mime = track.playbackMimeType ?: withContext(Dispatchers.IO) {
                if (url.startsWith("content://")) appContext.contentResolver.getType(Uri.parse(url)) else null
            } ?: android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(
                url.substringBefore('?').substringAfterLast('.').lowercase(),
            ) ?: "audio/mpeg"
            ResolvedStream(url, mime, null, null, url)
        } ?: resolveTrackAudioStreamWithRetry(track, track.videoId, allowLossless = true)

internal fun MusicPlayer.castBuffering(playing: Boolean) {
        _state.update { it.copy(isCasting = true, isPlaying = playing, isBuffering = true, error = null) }
    }

internal fun MusicPlayer.castError(message: String) {
        _state.update { it.copy(isPlaying = false, isBuffering = false, error = message) }
    }

internal fun MusicPlayer.updateCastState(playing: Boolean, buffering: Boolean, position: Long, duration: Long, speed: Float) {
        val validPos = position.coerceAtLeast(0)
        val validDur = duration.coerceAtLeast(0)
        playheadPosMs = validPos
        playheadWallMs = SystemClock.elapsedRealtime()
        _state.update { it.copy(
            isCasting = true,
            isPlaying = playing,
            isBuffering = buffering,
            positionMs = validPos,
            durationMs = if (validDur > 0) validDur else it.durationMs,
            speed = speed.takeIf { rate -> rate in 0.5f..2f } ?: it.speed
        ) }
        persistPlaybackSession()
    }

    /**
     * Cast device volume reported by the receiver. Kept separate from the
     * local in-app volume: it used to overwrite and PERSIST [appVolume], so
     * after one cast session (receivers often sit at 30-50%) local playback
     * stayed attenuated and the phone's max volume was no longer loud.
     */
internal fun MusicPlayer.onCastVolumeChanged(volume: Float) = onMain {
        val clamped = volume.coerceIn(0f, 1f)
        // While the sleep fade owns the receiver level, the SDK reports the
        // levels we just sent. Treating those as user changes would make the
        // base volume walk down with every step of the fade. The guard window
        // covers the last faded levels that arrive after the restore command.
        if (castSleepFadeBaseVolume != null ||
            SystemClock.elapsedRealtime() < castSleepFadeEchoGuardUntilMs
        ) return@onMain
        castVolume = clamped
        if (isCasting) _state.update { it.copy(appVolume = clamped) }
    }

/**
 * Moves the Cast receiver along the sleep fade.
 *
 * Cast playback never passes through [MusicPlayer.localPlaybackVolume]: the
 * receiver applies its own volume, so the only in-app path is the Cast volume
 * command. One step per ticker pass is coarse by design (the SDK round-trip is
 * asynchronous); [castVolume] stays the user's real level so cancelling or
 * finishing the fade can restore it exactly.
 */
internal fun MusicPlayer.applyCastSleepFadeVolume() {
        val receiver = castPlayback?.takeIf { it.active } ?: return
        val gain = sleepFade.gain
        if (gain >= 1f) {
            // The countdown's pause is asynchronous on Cast. Restoring here
            // would put the receiver back to full volume while the remote
            // transport may still be running, turning the fade into a burst.
            // onCastPlaybackPaused() restores once the receiver confirms.
            if (castSleepFadeAwaitingPause) return
            val base = castSleepFadeBaseVolume ?: return
            castSleepFadeBaseVolume = null
            castSleepFadeEchoGuardUntilMs =
                SystemClock.elapsedRealtime() + CAST_SLEEP_FADE_ECHO_GUARD_MS
            receiver.setVolume(base)
            return
        }
        val base = castSleepFadeBaseVolume ?: castVolume.also { castSleepFadeBaseVolume = it }
        val target = (base * gain).coerceIn(0f, 1f)
        val sent = castSleepFadeSentVolume
        if (sent != null && kotlin.math.abs(target - sent) < CAST_SLEEP_FADE_MIN_STEP) return
        castSleepFadeSentVolume = target
        receiver.setVolume(target)
    }

/** Forget the cast fade base/echo state without touching the receiver. */
internal fun MusicPlayer.resetCastSleepFade() {
        castSleepFadeBaseVolume = null
        castSleepFadeSentVolume = null
        castSleepFadeEchoGuardUntilMs = 0L
        castSleepFadeAwaitingPause = false
    }

/**
 * The receiver confirmed PAUSED after a sleep-fade pause. Now the faded level
 * can go back to the user's volume without being heard.
 */
internal fun MusicPlayer.onCastPlaybackPaused() {
        if (!castSleepFadeAwaitingPause) return
        castSleepFadeAwaitingPause = false
        applyCastSleepFadeVolume()
    }

/**
 * Cast playback is starting (user resume, new load). A fade that completed
 * while the receiver was silent must not leave the new stream muted; an
 * in-flight fade keeps its current level.
 */
internal fun MusicPlayer.onCastPlaybackStarting() {
        castSleepFadeAwaitingPause = false
        applyCastSleepFadeVolume()
    }

/** Coarse enough for the Cast round-trip, fine enough to sound like a ramp. */
private const val CAST_SLEEP_FADE_MIN_STEP = 0.01f
/** Ignore the last faded levels that arrive after the restore command. */
private const val CAST_SLEEP_FADE_ECHO_GUARD_MS = 2_000L

internal fun MusicPlayer.castTrackEnded() {
        if (_state.value.repeatMode == Player.REPEAT_MODE_ONE) {
            castPlayback?.load(_state.value.copy(positionMs = 0))
        } else {
            next()
        }
    }

internal fun MusicPlayer.finishCasting() {
        musicHapticsController.setCastingOrAutoActive(false)
        resetCastSleepFade()
        // Back to local output: show/use the local in-app volume again.
        _state.update {
            it.copy(
                isCasting = false,
                isPlaying = false,
                isBuffering = false,
                appVolume = appVolume,
                queueGeneration = it.queueGeneration + 1,
            )
        }
        persistPlaybackSession()
    }
