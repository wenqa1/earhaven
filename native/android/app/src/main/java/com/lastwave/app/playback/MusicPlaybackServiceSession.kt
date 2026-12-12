package com.lastwave.app.playback

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.PowerManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.PlaybackState as PlatformPlaybackState
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.MediaStore
import android.support.v4.media.MediaBrowserCompat
import android.support.v4.media.MediaDescriptionCompat
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.RatingCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import android.view.KeyEvent
import android.view.View
import android.widget.RemoteViews
import androidx.compose.ui.graphics.toArgb
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.drawable.toBitmap
import androidx.media.MediaBrowserServiceCompat
import androidx.media.VolumeProviderCompat
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import com.lastwave.app.MainShellActivity
import com.lastwave.app.R
import com.lastwave.app.data.local.ScrobblerPreferences
import com.lastwave.app.data.local.ScrobblerSettings
import com.lastwave.app.data.playlist.LIKED_SONGS_MODE
import com.lastwave.app.data.playlist.PlaylistRepository
import com.lastwave.app.data.playlist.SavedPlaylist
import com.lastwave.app.data.playlist.TrackLikeController
import com.lastwave.app.data.repository.ScrobbleRepository
import com.lastwave.app.data.repository.ThemeRepository
import com.lastwave.app.playback.resolve.MetadataLog
import com.lastwave.app.util.AppLocaleManager

import com.lastwave.app.widget.ActiveMediaSessionHolder
import com.lastwave.app.widget.WidgetUpdater
import com.lastwave.app.widget.wave.WavePlaylistShortcut
import com.lastwave.app.widget.wave.WaveWidgetActions
import com.lastwave.app.widget.wave.WaveWidgetActionReceiver
import com.lastwave.app.widget.wave.WaveWidgetUpdater
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject
import kotlin.math.abs



internal fun MusicPlaybackService.handleWaveWidgetMediaButton(intent: Intent) {
        @Suppress("DEPRECATION")
        val event = intent.getParcelableExtra<KeyEvent>(Intent.EXTRA_KEY_EVENT) ?: return
        if (event.action != KeyEvent.ACTION_DOWN) return
        when (event.keyCode) {
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
            KeyEvent.KEYCODE_HEADSETHOOK,
            -> musicPlayer.togglePlayPause()
            KeyEvent.KEYCODE_MEDIA_NEXT -> musicPlayer.next()
            KeyEvent.KEYCODE_MEDIA_PREVIOUS -> musicPlayer.previous()
        }
    }

internal fun MusicPlaybackService.cleanTrackMetadata(title: String, artist: String): CleanTrackMetadata {
        if (title == cleanedSourceTitle && artist == cleanedSourceArtist) return cleanedMetadata
        var cleanArtist = artist.trim()
            .replace(TOPIC_SUFFIX_REGEX, "")
            .replace(VEVO_SUFFIX_REGEX, "")
            .trim()
        if (com.lastwave.app.util.ArtistHelper.isPlayCountOrStat(cleanArtist)) {
            cleanArtist = ""
        }
        val cleanTitle = title.trim()
            .replace(TITLE_SUFFIX_REGEX, "")
            .trim()
        cleanedSourceTitle = title
        cleanedSourceArtist = artist
        return CleanTrackMetadata(
            cleanTitle.ifBlank { title },
            cleanArtist.ifBlank { artist },
        ).also { cleanedMetadata = it }
    }

internal fun MusicPlaybackService.detectTransition(state: MusicPlayerState) {
        val track = state.current ?: return
        val isEpisode = track.mediaType != com.lastwave.app.playback.MediaType.SONG ||
            !track.showId.isNullOrBlank() ||
            track.artist.equals("Podcast", ignoreCase = true)
        val (cleanTitle, cleanArtist) = cleanTrackMetadata(track.title, track.artist)
        val privateTrack = track.isPrivateRemoteTrack()
        val key = when {
            privateTrack -> "private-remote"
            isEpisode -> "podcast:${track.videoId.orEmpty()}"
            else -> "${cleanArtist.lowercase()}|${cleanTitle.lowercase()}"
        }
        if (key == detectedKey) {
            if (state.isPlaying && key != nowPlayingAnnouncedKey) {
                announceNowPlaying(state)
            }
            return
        }

        // If previous track reached threshold before transition but wasn't submitted yet, submit now.
        // Deferred submits get the same duration/percentage threshold as the live
        // detector, otherwise skipping a track after 30s but before its threshold
        // (e.g. 35s into a 4-minute song at 50%) would still hit the history.
        val prev = pendingPreviousTrack
        val deferPreviousScrobble =
            prev != null && !submissionAttempted &&
                accumulatedMs >= scrobbleThresholdMs(prev.durationMs ?: 0L, settings)
        if (prev != null && deferPreviousScrobble) {
            val (prevTitle, prevArtist) = cleanTrackMetadata(prev.title, prev.artist)
            val prevStartedAt = pendingPreviousStartedAt
            // Remember this listen: a repository retry owned by the detector for
            // this same play must not post it a second time (see startDetector).
            queuedScrobble = ScrobbleListen(prevArtist, prevTitle, prev.album, prevStartedAt)
            scope.launch(Dispatchers.IO) {
                runCatching {
                    scrobbleRepository.scrobble(
                        artist = prevArtist,
                        track = prevTitle,
                        album = prev.album,
                        timestampSec = prevStartedAt,
                    )
                }.onFailure { error ->
                    android.util.Log.e("MusicPlaybackService", "Deferred scrobble failed", error)
                }
            }
        }

        detectedKey = key
        pendingPreviousTrack = if (isEpisode || privateTrack) null else track
        pendingPreviousStartedAt = System.currentTimeMillis() / 1000
        nowPlayingAnnouncedKey = ""
        scrobbleRepository.resetNowPlaying()
        accumulatedMs = 0
        lastPositionMs = 0
        retryCount = 0
        startedAtEpochSec = System.currentTimeMillis() / 1000
        submissionAttempted = false
        // A listen still pending from an earlier detection belongs to this play:
        // hand it over now. Without this, skipping songs faster than the detector
        // ticks would leave plays that passed their threshold unscrobbled.
        val carryOver = pendingPreviousTrack
        if (!deferPreviousScrobble && carryOver != null) {
            val (carryTitle, carryArtist) = cleanTrackMetadata(carryOver.title, carryOver.artist)
            val carryStartedAt = pendingPreviousStartedAt
            queuedScrobble = ScrobbleListen(carryArtist, carryTitle, carryOver.album, carryStartedAt)
            scope.launch(Dispatchers.IO) {
                runCatching {
                    scrobbleRepository.scrobble(
                        artist = carryArtist,
                        track = carryTitle,
                        album = carryOver.album,
                        timestampSec = carryStartedAt,
                    )
                }.onFailure { error ->
                    android.util.Log.e("MusicPlaybackService", "Deferred scrobble failed", error)
                }
            }
        }

        if (state.isPlaying) {
            announceNowPlaying(state)
        }
    }

internal fun MusicPlaybackService.announceNowPlaying(state: MusicPlayerState) {
        val track = state.current ?: return
        if (track.isPrivateRemoteTrack() || track.mediaType != com.lastwave.app.playback.MediaType.SONG ||
            !track.showId.isNullOrBlank() ||
            track.artist.equals("Podcast", ignoreCase = true)
        ) return
        if (!state.isPlaying || !settings.submitNowPlaying) return
        // One announcement in flight at a time: during a rate-limit cooldown
        // each write can wait seconds on the shared write mutex — without this
        // guard the 1s detector loop would stack duplicate announcements that
        // all fire once the cooldown clears.
        if (nowPlayingInFlight) return
        val (cleanTitle, cleanArtist) = cleanTrackMetadata(track.title, track.artist)
        val key = "${cleanArtist.lowercase()}|${cleanTitle.lowercase()}"
        nowPlayingAnnouncedKey = key
        nowPlayingInFlight = true
        scope.launch(Dispatchers.IO) {
            try {
                val result = scrobbleRepository.updateNowPlaying(cleanArtist, cleanTitle, track.album)
                when {
                    result is ScrobbleRepository.Result.Success -> Unit
                    result is ScrobbleRepository.Result.Failed && result.retryable -> {
                        // Transient (rate limit / network): clear the announced key so
                        // the 1s detector loop re-attempts once the rate shield
                        // clears, instead of leaving Now Playing silently dead for
                        // the rest of the track.
                        if (nowPlayingAnnouncedKey == key) nowPlayingAnnouncedKey = ""
                    }
                    else -> Unit
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                // A throw here used to escape via try/finally with no catch
                // and (before the scope handler existed) kill the process.

                android.util.Log.e("MusicPlaybackService", "updateNowPlaying failed", e)
            } finally {
                nowPlayingInFlight = false
            }
        }
    }

internal fun MusicPlaybackService.startDetector() {
        detectorJob?.cancel()
        detectorJob = scope.launch {
            var wasPlaying = false
            while (true) {
                delay(1_000)
                val state = musicPlayer.state.value
                val track = state.current

                if (track == null) {
                    wasPlaying = false
                    continue
                }

                if (track.isPrivateRemoteTrack() || track.mediaType != com.lastwave.app.playback.MediaType.SONG ||
                    !track.showId.isNullOrBlank() ||
                    track.artist.equals("Podcast", ignoreCase = true)
                ) {
                    // Keep position bookkeeping in sync for podcasts and private streams so the
                    // timer below does not count stale seconds. The scrobble
                    // latch stays untouched: the next song must be able to
                    // scrobble normally.
                    wasPlaying = state.isPlaying
                    lastPositionMs = state.positionMs
                    accumulatedMs = 0L
                    continue
                }

                val (cleanTitle, cleanArtist) = cleanTrackMetadata(track.title, track.artist)
                val key = "${cleanArtist.lowercase()}|${cleanTitle.lowercase()}"

                // Announce Now Playing when transitioning to playing or if not yet announced
                if (state.isPlaying && (!wasPlaying || key != nowPlayingAnnouncedKey)) {
                    announceNowPlaying(state)
                }
                wasPlaying = state.isPlaying

                if (!state.isPlaying) continue

                // Check for track replay / restart
                if (state.positionMs in 1..4_000 && lastPositionMs > 20_000L && accumulatedMs > 15_000L) {
                    accumulatedMs = 0L
                    startedAtEpochSec = System.currentTimeMillis() / 1000
                    submissionAttempted = false
                    retryCount = 0
                    nowPlayingAnnouncedKey = ""
                    scrobbleRepository.resetNowPlaying()
                    announceNowPlaying(state)
                }
                lastPositionMs = state.positionMs

                accumulatedMs += 1_000

                if (submissionAttempted) continue

                // Calculate threshold with fallback for streaming tracks where duration is not yet reported
                val threshold = scrobbleThresholdMs(state.durationMs, settings)

                if (accumulatedMs < threshold) continue

                submissionAttempted = true
                val submittedStartedAt = startedAtEpochSec
                scope.launch(Dispatchers.IO) {
                    runCatching {
                        when (val result = scrobbleRepository.scrobble(
                            artist = cleanArtist,
                            track = cleanTitle,
                            album = track.album,
                            timestampSec = submittedStartedAt,
                        )) {
                            ScrobbleRepository.Result.Success -> {
                                val current = musicPlayer.state.value
                                if (settings.submitNowPlaying && current.isPlaying &&
                                    current.current == track && startedAtEpochSec == submittedStartedAt
                                ) {
                                    scrobbleRepository.updateNowPlaying(cleanArtist, cleanTitle, track.album)
                                }
                            }
                            ScrobbleRepository.Result.NoSessionKey -> Unit
                            is ScrobbleRepository.Result.Failed -> {
                                // Retry ownership stays with ScrobbleRepository: a retryable
                                // failure was queued for an offline flush, and the repository
                                // never queues the same listen twice. Resubmitting it from
                                // here would post the queued copy and a fresh one, so only
                                // give the submission back to the detector when the repository
                                // did not take it over — and never for a play we already sent
                                // once (deferred at transition, or still in the queue).
                                if (result.retryable) {
                                    val playKey = ScrobbleListen(cleanArtist, cleanTitle, track.album, submittedStartedAt)
                                    if (playKey != queuedScrobble && repositoryOwnedScrobbles.add(playKey)) {
                                        if (startedAtEpochSec == submittedStartedAt) {
                                            submissionAttempted = false
                                        }
                                    }
                                }
                            }
                        }
                    }.onFailure { error ->
                        android.util.Log.e("MusicPlaybackService", "Scrobble submission crashed", error)
                    }
                }
            }
        }
    }

internal fun MusicPlaybackService.publishSystemState(state: MusicPlayerState) {
        val track = state.current
        val privateVideo = track?.isLocalVideo() == true
        val presentationState = if (privateVideo) {
            state.copy(
                current = track?.withSafeExternalMetadata(this),
                queue = state.queue.map { it.withSafeExternalMetadata(this) },
            )
        } else state
        // Transport-control target is cheap and must stay fresh every emission.
        val active = ActiveMediaSessionHolder.controller
        val otherAppIsPlaying = active?.packageName != packageName &&
            active?.playbackState?.state == PlatformPlaybackState.STATE_PLAYING
        if (track != null && (state.isPlaying || active == null || !otherAppIsPlaying)) {
            ActiveMediaSessionHolder.controller = ownController
        }

        // setMetadata/setPlaybackState are binder IPC into system_server. The
        // player state emits ~4x/second while playing; republishing on every
        // emission meant ~240 binder transactions/minute for identical data —
        // a constant main-thread tax that compounds into visible jank and
        // "app stopped responding" spells. PlaybackState carries position +
        // speed, so the system extrapolates between publishes; only actual
        // changes (track, duration, play/buffer state, artwork, or a seek
        // while paused) need to cross the binder.
        val playbackState = when {
            state.isBuffering -> PlaybackStateCompat.STATE_BUFFERING
            state.isPlaying -> PlaybackStateCompat.STATE_PLAYING
            track != null -> PlaybackStateCompat.STATE_PAUSED
            else -> PlaybackStateCompat.STATE_NONE
        }
        // Legacy stock-Android broadcasts KWGT/Tasker/Zooper-style widgets
        // still listen for. Sent even when the OEM media stack is broken
        // (session == null) so the fallback path keeps working.
        broadcastLegacyState(presentationState)
        val session = mediaSession ?: return
        updateMediaSessionVolumeRouting(state.isCasting, state.appVolume)
        publishSessionQueue(session, presentationState)
        val isPrivate = track?.isPrivateRemoteTrack() == true
        val publicTrack = track?.asExternalMediaMetadata(this)
        // Private tracks (fnOS Music, WebDAV) and local videos keep their real
        // name inside the app but only expose a generic label to the system.
        val publishedTrack = if (isPrivate) publicTrack else presentationState.current
        val isLiked = !isPrivate && track != null && trackLikeController.isLiked(track)
        // Android 13+ draws its media card from the session metadata, not the
        // notification's content text, so the armed sleep-timer mode has to
        // ride in the published metadata too. It is appended to the artist
        // line (the only secondary line every host renders) and mirrored in
        // the display subtitle for hosts that show one.
        // AppLocaleManager.wrap: the card follows the in-app language, not the system one.
        val timerMode = sleepTimerModeLabel(AppLocaleManager.wrap(this), state)
        val sessionArtist = listOfNotNull(
            publishedTrack?.artist?.takeIf(String::isNotBlank),
            timerMode,
        ).joinToString(" · ")
        val signature = buildString {
            append(isPrivate).append('|')
            append(state.currentIndex).append('|')
            append(presentationState.current?.title).append('|')
            append(sessionArtist).append('|')
            append(presentationState.current?.album).append('|')
            append(timerMode).append('|')
            append(state.durationMs).append('|')
            append(playbackState).append('|')
            append(state.shuffleEnabled).append('|')
            append(state.repeatMode).append('|')
            append(state.isCasting).append('|')
            append(state.appVolume).append('|')
            append(artworkUrl.takeUnless { privateVideo }).append('|')
            append(artworkBitmap?.takeUnless { privateVideo } != null).append('|')
            append(isLiked)
            if (!state.isPlaying) append("|pos=").append(state.positionMs)
        }
        if (signature == systemStateSignature) return
        systemStateSignature = signature

        val artUri = if (privateVideo || isPrivate) "" else artworkUrl ?: track?.artworkUrl.orEmpty()
        runCatching {
            session.setMetadata(
                MediaMetadataCompat.Builder()
                    // Unique per track: the OriginOS music card ignores a new
                    // track whose media id is the same as the one before.
                    .putString(
                        MediaMetadataCompat.METADATA_KEY_MEDIA_ID,
                        track?.let { OriginOsMusicCard.mediaIdOf(state.currentIndex, it, originOsMediaIdSalt) }
                            ?: state.currentIndex.toString(),
                    )
                    .putString(MediaMetadataCompat.METADATA_KEY_TITLE, publishedTrack?.title.orEmpty())
                    .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, sessionArtist)
                    .putString(MediaMetadataCompat.METADATA_KEY_ALBUM, publishedTrack?.album.orEmpty())
                    .apply {
                        // Only while a timer is armed: with the key absent some
                        // hosts fall back to the album line again.
                        timerMode?.let { putString(MediaMetadataCompat.METADATA_KEY_DISPLAY_SUBTITLE, it) }
                    }
                    .apply {
                        // Same artwork keys Media3 (and SimpMusic) publish: the
                        // cover URL in the three URI keys, only when there is one.
                        if (artUri.isNotBlank()) {
                            putString(MediaMetadataCompat.METADATA_KEY_DISPLAY_ICON_URI, artUri)
                            putString(MediaMetadataCompat.METADATA_KEY_ALBUM_ART_URI, artUri)
                            putString(MediaMetadataCompat.METADATA_KEY_ART_URI, artUri)
                        }
                    }
                    .putLong(MediaMetadataCompat.METADATA_KEY_DURATION, state.durationMs)
                    .putRating(MediaMetadataCompat.METADATA_KEY_RATING, RatingCompat.newHeartRating(isLiked))
                    .putLong(OriginOsMusicCard.KEY_SUPPORT_EVENT, OriginOsMusicCard.SUPPORTED_EVENTS)
                    .putLong(
                        OriginOsMusicCard.KEY_LOOP_MODE,
                        OriginOsMusicCard.loopModeOf(state.shuffleEnabled, state.repeatMode).toLong(),
                    )
                    .apply {
                        // Media3 / SimpMusic style: one bitmap in DISPLAY_ICON and
                        // ALBUM_ART, capped at the platform's own metadata artwork
                        // limit so MediaSession never rescales (or recycles) it.
                        val rawArt = artworkBitmap?.takeIf { !privateVideo && !isPrivate && !it.isRecycled }
                        val limit = sessionArtworkLimitPx
                        val art = if (rawArt != null && (rawArt.width > limit || rawArt.height > limit)) {
                            val scale = limit.toFloat() / maxOf(rawArt.width, rawArt.height)
                            Bitmap.createScaledBitmap(
                                rawArt,
                                (rawArt.width * scale).toInt().coerceAtLeast(1),
                                (rawArt.height * scale).toInt().coerceAtLeast(1),
                                true,
                            )
                        } else rawArt
                        if (art != null) {
                            putBitmap(MediaMetadataCompat.METADATA_KEY_DISPLAY_ICON, art)
                            putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, art)
                        }
                    }
                    .build(),
            )
            session.setPlaybackState(
                PlaybackStateCompat.Builder()
                    .setActions(
                        PlaybackStateCompat.ACTION_PLAY or PlaybackStateCompat.ACTION_PAUSE or
                            PlaybackStateCompat.ACTION_PLAY_PAUSE or PlaybackStateCompat.ACTION_SEEK_TO or
                            PlaybackStateCompat.ACTION_SKIP_TO_NEXT or PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS or
                            PlaybackStateCompat.ACTION_SKIP_TO_QUEUE_ITEM or PlaybackStateCompat.ACTION_STOP or
                            PlaybackStateCompat.ACTION_PLAY_FROM_MEDIA_ID or PlaybackStateCompat.ACTION_PLAY_FROM_SEARCH or
                            PlaybackStateCompat.ACTION_SET_SHUFFLE_MODE or PlaybackStateCompat.ACTION_SET_REPEAT_MODE or
                            PlaybackStateCompat.ACTION_SET_RATING,
                    )
                    .apply {
                        // Android 13+ takes the two outer buttons from session custom actions.
                        // Places Favorite on the far left and Repeat on the far right (replacing Shuffle).
                        if (track != null) {
                            val strings = AppLocaleManager.wrap(this@publishSystemState)
                            val customActions = NotificationRepeatAction.buildCustomLayout(isLiked, state.repeatMode)
                            for (ca in customActions) {
                                addCustomAction(ca.action, strings.getString(ca.labelRes), ca.iconRes)
                            }
                        }
                    }
                    .setActiveQueueItemId(state.currentIndex.toLong())
                    .setBufferedPosition(state.bufferedPositionMs)
                    .setState(playbackState, state.positionMs, if (state.isPlaying) state.speed else 0f)
                    .build(),
            )
            session.setShuffleMode(
                if (state.shuffleEnabled) PlaybackStateCompat.SHUFFLE_MODE_ALL
                else PlaybackStateCompat.SHUFFLE_MODE_NONE,
            )
            session.setRepeatMode(
                when (state.repeatMode) {
                    androidx.media3.common.Player.REPEAT_MODE_ONE -> PlaybackStateCompat.REPEAT_MODE_ONE
                    androidx.media3.common.Player.REPEAT_MODE_ALL -> PlaybackStateCompat.REPEAT_MODE_ALL
                    else -> PlaybackStateCompat.REPEAT_MODE_NONE
                },
            )
        }.onFailure { error ->
            // Binder IPC into a broken OEM media stack must not kill the
            // state collector that also drives notifications and widget.
            android.util.Log.w("MusicPlaybackService", "Media session publish failed", error)
        }
    }


internal fun MusicPlaybackService.updateMediaSessionVolumeRouting(isCasting: Boolean, appVolume: Float) {
        val session = mediaSession ?: return
        if (isCasting) {
            val maxVolume = 100
            val current = (appVolume * maxVolume).toInt().coerceIn(0, maxVolume)
            val existing = castVolumeProvider
            if (existing != null) {
                existing.currentVolume = current
            } else {
                val newProvider = object : VolumeProviderCompat(
                    VOLUME_CONTROL_ABSOLUTE,
                    maxVolume,
                    current,
                ) {
                    override fun onSetVolumeTo(volume: Int) {
                        val target = volume.toFloat() / maxVolume
                        musicPlayer.setReceiverVolume(target)
                    }

                    override fun onAdjustVolume(direction: Int) {
                        val step = when (direction) {
                            android.media.AudioManager.ADJUST_RAISE -> 0.05f
                            android.media.AudioManager.ADJUST_LOWER -> -0.05f
                            else -> 0f
                        }
                        if (step != 0f) {
                            musicPlayer.adjustReceiverVolume(step)
                        }
                    }
                }
                castVolumeProvider = newProvider
                session.setPlaybackToRemote(newProvider)
            }
        } else {
            if (castVolumeProvider != null) {
                castVolumeProvider = null
                session.setPlaybackToLocal(android.media.AudioManager.STREAM_MUSIC)
            }
        }
    }

internal fun MusicPlaybackService.publishSessionQueue(session: MediaSessionCompat, state: MusicPlayerState) {
        val signature = state.sourceLabel + "|" + state.queue.joinToString(separator = "|") {
            "${it.isPrivateRemoteTrack()}:${it.videoId.orEmpty()}:${it.title}:${it.artist}"
        }
        if (signature == sessionQueueSignature) return
        sessionQueueSignature = signature
        val start = (state.currentIndex - MAX_CAR_QUEUE_BEFORE_CURRENT).coerceAtLeast(0)
        val end = (start + MAX_CAR_QUEUE_ITEMS).coerceAtMost(state.queue.size)
        val queue = (start until end).map { index ->
            val track = state.queue[index]
            val presentationTrack = track.withSafeExternalMetadata(this).asExternalMediaMetadata(this)
            MediaSessionCompat.QueueItem(
                MediaDescriptionCompat.Builder()
                    .setMediaId("queue:$index")
                    .setTitle(presentationTrack.title)
                    .setSubtitle(presentationTrack.artist)
                    .setDescription(presentationTrack.album)
                    .build(),
                index.toLong(),
            )
        }
        runCatching {
            session.setQueue(queue)
            session.setQueueTitle(state.sourceLabel)
        }.onFailure { error ->
            android.util.Log.w("MusicPlaybackService", "Media session queue publish failed", error)
        }
    }

internal suspend fun MusicPlaybackService.loadWavePlaylistShortcuts(): List<WavePlaylistShortcut> =
        withContext(Dispatchers.IO) {
            val playlists = try {
                playlistRepository.getAll()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                android.util.Log.w("MusicPlaybackService", "Wave playlist shortcuts unavailable", error)
                emptyList()
            }
            playlists
                .asSequence()
                .filter { playlist ->
                    playlist.mode != LIKED_SONGS_MODE &&
                        playlist.title.isNotBlank() &&
                        (playlist.tracks.isNotEmpty() || (playlist.remoteTrackCount ?: 0) > 0)
                }
                .sortedWith(
                    compareByDescending<SavedPlaylist> { it.isPinned }
                        .thenByDescending { it.createdAtMillis },
                )
                .take(MAX_WAVE_USER_PLAYLISTS)
                .map { playlist ->
                    WavePlaylistShortcut(
                        id = WaveWidgetActions.PLAYLIST_USER_PREFIX + playlist.id,
                        title = playlist.title.trim(),
                    )
                }
                .toList()
        }

    /**
     * The service's main collector deliberately drops ordinary playing-position
     * ticks. Watch the unfiltered stream only for a real discontinuity so a
     * seek can reset the Wave widget's extrapolation anchor without restoring
     * the high-frequency widget work that collector avoids.
     */
internal fun MusicPlaybackService.detectWaveSeek(state: MusicPlayerState) {
        val nowMs = SystemClock.elapsedRealtime()
        val previous = lastWaveObservedState
        if (
            previous != null &&
            previous.current == state.current &&
            previous.current != null &&
            previous.isPlaying &&
            state.isPlaying
        ) {
            val elapsedMs = (nowMs - lastWaveObservedAtMs).coerceAtLeast(0L)
            val expectedAdvanceMs = (elapsedMs * previous.speed.coerceAtLeast(0f)).toLong()
            val actualAdvanceMs = state.positionMs - previous.positionMs
            if (abs(actualAdvanceMs - expectedAdvanceMs) >= WAVE_SEEK_DISCONTINUITY_MS) {
                publishWaveWidget(state, force = true)
            }
        }
        lastWaveObservedState = state
        lastWaveObservedAtMs = nowMs
    }

internal fun MusicPlaybackService.publishWaveWidget(state: MusicPlayerState, force: Boolean = false) {
        val track = state.current
        val privateVideo = track?.isLocalVideo() == true
        val presentationState = if (privateVideo) {
            state.copy(
                current = track?.withSafeExternalMetadata(this),
                queue = state.queue.map { it.withSafeExternalMetadata(this) },
            )
        } else state
        val isLiked = track?.let(trackLikeController::isLiked) == true && !privateVideo
        val shortcuts = wavePlaylistShortcuts
        val resolvedArtworkUri = if (privateVideo) null else artworkUrl ?: track?.artworkUrl
        val bitmap = artworkBitmap.takeUnless { privateVideo }
        val signature = buildString {
            append(presentationState.current).append('|')
            append(presentationState.queue.hashCode()).append('|')
            append(state.currentIndex).append('|')
            append(state.isPlaying).append('|')
            append(state.positionMs).append('|')
            append(state.durationMs).append('|')
            append(state.shuffleEnabled).append('|')
            append(state.repeatMode).append('|')
            append(isLiked).append('|')
            append(resolvedArtworkUri).append('|')
            append(bitmap?.let { System.identityHashCode(it) } ?: 0).append('|')
            append(shortcuts.hashCode())
        }
        if (!force && signature == waveWidgetSignature) return
        waveWidgetSignature = signature
        scope.launch {
            WaveWidgetUpdater.publish(
                context = this@publishWaveWidget,
                playerState = presentationState,
                isLiked = isLiked,
                artworkUri = resolvedArtworkUri,
                bitmap = bitmap,
                playlists = shortcuts,
            )
        }
    }
