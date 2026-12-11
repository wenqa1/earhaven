@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.lastwave.app.playback

import android.net.Uri
import android.os.Looper
import androidx.annotation.MainThread
import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.CacheWriter
import coil.imageLoader
import coil.request.ImageRequest
import com.lastwave.app.data.local.HiResStart
import com.lastwave.app.data.lossless.LosslessMusicApi
import com.lastwave.app.playback.resolve.MetadataLog
import com.lastwave.app.playback.resolve.playbackIdentity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Cache warm-up and prefetch, split out of [MusicPlayer] as part of issue #57.
 *
 * All members here are moves of the original `MusicPlayer` implementation:
 * next-track resolve/prefix preloading, artwork/search warming and the
 * progressive current-track byte cache. Public entry points
 * ([MusicPlayer.warmLikelyPlays], [MusicPlayer.cancelSearchResultWarm]) remain
 * thin delegates on the class, so the public API is unchanged.
 */

internal fun MusicPlayer.warmArtwork(track: PlayableTrack) {
    val url = track.withYoutubeArtwork().artworkUrl?.takeIf(String::isNotBlank) ?: return
    val videoId = track.videoId
    thumbnailJob?.cancel()
    MetadataLog.delayed("thumbnail", videoId)
    thumbnailJob = applicationScope.launch {
        delay(MetadataLog.SETTLE_MS)
        MetadataLog.started("thumbnail", videoId)
        appContext.imageLoader.enqueue(ImageRequest.Builder(appContext).data(url).size(512).build())
    }
}

/**
 * Pre-resolves only the next track. The track after that stays unresolved
 * until it becomes the next selection.
 */
@MainThread
internal fun MusicPlayer.preloadNextQueueItem(currentIndex: Int) {
    if (player.repeatMode == Player.REPEAT_MODE_ONE) return
    val nextIndex = if (player.shuffleModeEnabled) player.nextMediaItemIndex else currentIndex + 1
    if (nextIndex == C.INDEX_UNSET || nextIndex !in 0 until player.mediaItemCount || nextIndex == currentIndex) return
    val nextItem = player.getMediaItemAt(nextIndex)
    if (nextItem.localConfiguration?.uri?.scheme != "lastwave") return
    preloadNextTrack(nextIndex, nextItem.toPlayableTrack())
}

/**
 * Warms the addon's server-side search cache for the few items after
 * [nextIndex] (the next item itself gets a full preload). A tap or skip
 * to any of them then skips the cold upstream lookup. Sequential, once
 * per track, after a short delay so it never competes with the real
 * next-track resolve.
 */
@MainThread
internal fun MusicPlayer.warmUpcomingSearches(nextIndex: Int) {
    val timeline = player.currentTimeline
    if (timeline.isEmpty || nextIndex !in 0 until timeline.windowCount) return
    val shuffle = player.shuffleModeEnabled
    val upcoming = ArrayList<PlayableTrack>(MusicPlayer.SEARCH_WARM_AHEAD)
    var idx = nextIndex
    var steps = 0
    while (upcoming.size < MusicPlayer.SEARCH_WARM_AHEAD && steps < MusicPlayer.SEARCH_WARM_AHEAD * 3) {
        steps++
        idx = timeline.getNextWindowIndex(idx, Player.REPEAT_MODE_OFF, shuffle)
        if (idx == C.INDEX_UNSET || idx == player.currentMediaItemIndex) break
        val item = player.getMediaItemAt(idx)
        if (item.localConfiguration?.uri?.scheme != "lastwave") continue
        val track = item.toPlayableTrack()
        if (track.playbackUrl != null || track.title.isBlank() || track.artist.isBlank()) continue
        upcoming += track
    }
    if (upcoming.isEmpty()) return
    val generation = playRequestGeneration.get()
    searchWarmJob?.cancel()
    searchWarmJob = applicationScope.launch(Dispatchers.IO) {
        delay(MusicPlayer.SEARCH_WARM_DELAY_MS)
        if (!canWarmPlayback(generation)) return@launch
        val misc = latestPlaybackSettings
        if (!misc.preferLosslessStreaming ||
            selectedStreamingQuality(misc) == LosslessMusicApi.QUALITY_YOUTUBE
        ) return@launch
        val quality = effectiveLosslessQuality(misc)
        for (track in upcoming) {
            if (!canWarmPlayback(generation) || losslessMusicApi.isCoolingDown) return@launch
            runCatching {
                losslessMusicApi.warmSearch(
                    track.title, track.artist, track.album, quality,
                    expectedDurationSeconds = track.durationMs?.takeIf { it > 0 }?.div(1_000)?.toInt(),
                )
            }.onFailure { if (it is CancellationException) throw it }
        }
    }
}

/**
 * Warms stream lookup for likely taps on an unmetered connection. The first
 * candidate with a known video ID can also reuse its opening audio bytes.
 */
internal fun MusicPlayer.warmLikelyPlaysImpl(tracks: List<PlayableTrack>) {
    searchResultWarmJob?.cancel()
    val targets = tracks
        .filter { it.mediaType == MediaType.SONG && it.title.isNotBlank() && it.playbackUrl == null }
        .distinctBy(PlayableTrack::mediaIdKey)
        .take(MusicPlayer.SEARCH_RESULT_WARM_COUNT)
    if (targets.isEmpty()) return
    val generation = playRequestGeneration.get()
    searchResultWarmJob = applicationScope.launch(Dispatchers.IO) {
        // Results land every debounce while typing; only warm a set the user is looking at.
        delay(MusicPlayer.SEARCH_RESULT_WARM_DWELL_MS)
        val misc = latestPlaybackSettings
        val quality = selectedStreamingQuality(misc)
        val firstVideoId = targets.firstNotNullOfOrNull { it.playbackIdentity()?.youtubeVideoId }
        for (track in targets) {
            if (!canWarmPlayback(generation)) break
            coroutineScope {
                if (misc.preferLosslessStreaming && quality != LosslessMusicApi.QUALITY_YOUTUBE &&
                    track.artist.isNotBlank() && !losslessMusicApi.isCoolingDown
                ) launch {
                    runCatching {
                        losslessMusicApi.warmSearch(
                            track.title, track.artist, track.album, effectiveLosslessQuality(misc, quality),
                            expectedDurationSeconds = track.durationMs?.takeIf { it > 0 }?.div(1_000)?.toInt(),
                        )
                    }.onFailure { if (it is CancellationException) throw it }
                }
                val identity = track.playbackIdentity()
                if (identity != null && streamResolver.playback.requested != identity) launch youtubeWarm@{
                    val stream = resolvePreloadYoutube(track, quality) ?: return@youtubeWarm
                    if (identity.youtubeVideoId == firstVideoId) {
                        warmStreamPrefix(stream, generation)
                    }
                }
            }
        }
    }
}

/** Playback was asked for but no audio is advancing yet (initial start or rebuffer). */
@MainThread
internal fun MusicPlayer.isCurrentTrackStarting(): Boolean {
    if (isCasting) return false
    val live = player
    return live.playWhenReady && !live.isPlaying &&
        live.playbackState != Player.STATE_ENDED && live.mediaItemCount > 0
}

@MainThread
internal fun MusicPlayer.releaseDeferredPreload() {
    val (nextIndex, requested) = deferredPreload ?: return
    if (isCurrentTrackStarting()) return
    deferredPreload = null
    // The queue may have changed while parked: only preload what is still there.
    if (nextIndex !in 0 until player.mediaItemCount || nextIndex == player.currentMediaItemIndex) return
    val live = player.getMediaItemAt(nextIndex).toPlayableTrack()
    if (requested != null && live.mediaIdKey() != requested.mediaIdKey()) return
    preloadNextTrack(nextIndex, live)
}

internal fun MusicPlayer.cancelSearchResultWarmImpl() {
    searchResultWarmJob?.cancel()
}

internal fun MusicPlayer.preloadNextTrack(nextIndex: Int, nextTrack: PlayableTrack?) {
    if (Looper.myLooper() != Looper.getMainLooper()) {
        onMain { preloadNextTrack(nextIndex, nextTrack) }
        return
    }
    // While the current track is still starting, its first CDN segments
    // and the next track's resolve/download would split the bandwidth
    // and delay first audio. Park the newest request until it plays.
    if (isCurrentTrackStarting()) {
        deferredPreload = nextIndex to nextTrack
        return
    }
    deferredPreload = null
    if (nextTrack == null || nextTrack.playbackUrl != null || nextTrack.title.isBlank()) return
    val identity = nextTrack.playbackIdentity()
    if (identity != null && streamResolver.playback.requested == identity) return
    warmArtwork(nextTrack)
    val generation = playRequestGeneration.get()
    preloadJob?.cancel()
    preloadJob = applicationScope.launch(Dispatchers.IO) {
        val misc = latestPlaybackSettings
        val quality = selectedStreamingQuality(misc)
        val wantProvider = misc.preferLosslessStreaming &&
            quality != LosslessMusicApi.QUALITY_YOUTUBE && !losslessMusicApi.isCoolingDown
        val preloadScope = this
        // These are read and written only on Main. A higher-quality, ready
        // result can replace the fallback while the item is still upcoming.
        var expectedMediaId = nextTrack.mediaIdKey()
        var prefixJob: Job? = null

        suspend fun publish(stream: MusicPlayer.ResolvedStream) = withContext(Dispatchers.Main.immediate) {
            if (playRequestGeneration.get() != generation) return@withContext
            val publishedId = publishNextPreparedStream(nextIndex, expectedMediaId, stream)
                ?: return@withContext
            if (prefixJob == null) warmUpcomingSearches(nextIndex)
            expectedMediaId = publishedId
            prefixJob?.cancel()
            val publishedUri = player.getMediaItemAt(nextIndex).localConfiguration?.uri
            prefixJob = preloadScope.launch {
                delay(MusicPlayer.NEXT_TRACK_PREFETCH_DELAY_MS)
                if (stream.mimeType == MimeTypes.APPLICATION_MPD) {
                    publishedUri?.let { warmDashPrefix(it, generation) }
                } else {
                    warmStreamPrefix(stream, generation)
                }
            }
        }

        val direct = misc.hiResStart == HiResStart.DIRECT
        val providerJob = if (wantProvider) launch {
            val candidate = withTimeoutOrNull(MusicPlayer.LOSSLESS_BACKGROUND_BUDGET_MS) {
                runCatching {
                    resolveLosslessTrackAudioStream(
                        track = nextTrack,
                        misc = misc,
                        excludedLosslessUrls = emptySet(),
                        expectedDurationSeconds = nextTrack.durationMs?.takeIf { it > 0 }?.div(1_000)?.toInt(),
                        requestedQuality = quality,
                    )
                }.onFailure { if (it is CancellationException) throw it }.getOrNull()
            }
            val probeTimeoutMs = if (direct) MusicPlayer.STARTUP_PROVIDER_RESOLVE_MS else MusicPlayer.STARTUP_PROVIDER_PROBE_MS
            // A DASH manifest cannot be byte-probed: the probe refused every
            // one, so the next track always started on Opus.
            val manifest = candidate != null &&
                (candidate.segmentedDrm != null || !candidate.mimeType.startsWith("audio/"))
            if (candidate != null && (if (manifest) direct else isProviderReadyForStartup(candidate, probeTimeoutMs))) {
                publish(candidate)
            }
        } else null
        launch {
            val youtube = resolvePreloadYoutube(nextTrack, quality)
            // "Best quality first": Opus published early was buffered and
            // played when the song changed before the provider answered.
            if (direct) providerJob?.join()
            youtube?.let { publish(it) }
        }
    }
}

internal suspend fun MusicPlayer.resolvePreloadYoutube(track: PlayableTrack, quality: Int): MusicPlayer.ResolvedStream? =
    runCatching {
        resolveYoutubeTrackAudioStream(
            track, track.videoId, claimPlayback = false, requestedQuality = quality,
        )
    }.onFailure { if (it is CancellationException) throw it }.getOrNull()

@MainThread
internal fun MusicPlayer.publishNextPreparedStream(
    index: Int,
    expectedMediaId: String,
    stream: MusicPlayer.ResolvedStream,
): String? {
    val live = player
    if (index !in 0 until live.mediaItemCount || index == live.currentMediaItemIndex) return null
    val item = live.getMediaItemAt(index)
    if (item.mediaId != expectedMediaId || stream.isExpired()) return null
    val config = item.localConfiguration ?: return null
    if (config.uri.scheme != "lastwave" && config.customCacheKey == null) return null
    val misc = latestPlaybackSettings
    val quality = selectedStreamingQuality(misc)
    if (!isStreamAllowedForQuality(stream, quality, misc)) return null
    val previous = config.customCacheKey?.let(preparedStreams::get)
    if (previous != null && !previous.isExpired() && isStreamAllowedForQuality(previous, quality, misc)) {
        if (StreamingQualityPolicy.rank(streamQualityTier(previous)) >= StreamingQualityPolicy.rank(streamQualityTier(stream))) return null
        // An armed deck may already be buffered for this transition.
        if (crossfadeStandbyArmed && standbyIndex == index) return null
    }

    val track = item.toPlayableTrack()
    val resolvedId = stream.youtubeCandidate?.videoId
    val identified = if (resolvedId != null &&
        (track.videoId.isNullOrBlank() || track.videoId == stream.rematchedFromVideoId)
    ) {
        track.copy(videoId = resolvedId, internalTrackId = resolvedId)
    } else {
        track
    }
    learnQueueVideoId(index, track, resolvedId, stream.rematchedFromVideoId)
    // Record metadata for the upcoming item without changing the active
    // item's duration or the shared HTTP defaults.
    preparedStreams[stream.cacheKey] = stream
    rememberKnownDuration(stream.cacheKey, stream.durationMs)
    rememberTrackDuration(identified, stream.durationMs)
    stagePendingQuality(identified.mediaIdKey(), stream)
    identified.videoId?.let { stagePendingQuality(it, stream) }
    replaceMediaItemPreservingShuffle(index, identified.toMediaItem(stream))
    if (preparedStreams.size > MusicPlayer.MAX_PREPARED_STREAMS) prunePreparedStreams()
    logStreamEvent("next-prepared", stream, retry = 0)
    return identified.mediaIdKey()
}

internal fun MusicPlayer.canWarmPlayback(generation: Long): Boolean =
    playRequestGeneration.get() == generation && !_state.value.isBuffering && networkMonitor.isUnmetered()

internal suspend fun MusicPlayer.warmStreamPrefix(stream: MusicPlayer.ResolvedStream, generation: Long) {
    if (!canWarmPlayback(generation) || stream.isExpired() || stream.segmentedDrm != null ||
        stream.mimeType == MimeTypes.APPLICATION_MPD || stream.mimeType.contains("mpegurl", ignoreCase = true)
    ) return
    val misc = latestPlaybackSettings
    if (!isStreamAllowedForQuality(stream, selectedStreamingQuality(misc), misc)) return
    if (mediaCache.isCached(stream.cacheKey, 0L, MusicPlayer.NEXT_TRACK_PREFETCH_BYTES)) return
    val uri = Uri.parse(stream.url)
    if (uri.scheme != "http" && uri.scheme != "https") return
    val headers = mediaRequestHeaders(stream)
    val request = DataSpec.Builder()
        .setUri(uri)
        .setPosition(0L)
        .setLength(MusicPlayer.NEXT_TRACK_PREFETCH_BYTES)
        .setKey(stream.cacheKey)
        .build()
        .withRequestHeaders(headers)
    val source = prefixDataSourceFactory.createDataSource()
    try {
        source.open(request)
        val buffer = ByteArray(16 * 1024)
        var remaining = MusicPlayer.NEXT_TRACK_PREFETCH_BYTES.toInt()
        while (remaining > 0 && canWarmPlayback(generation)) {
            currentCoroutineContext().ensureActive()
            val count = source.read(buffer, 0, minOf(remaining, buffer.size))
            if (count <= 0) break
            remaining -= count
        }
    } catch (_: java.io.IOException) {
        // A speculative prefix may fail while the stream remains usable.
    } finally {
        runCatching { source.close() }
    }
}

/** Caches the opening DASH segments under the keys the player's chunk source reads. */
internal suspend fun MusicPlayer.warmDashPrefix(manifestUri: Uri, generation: Long) {
    if (!canWarmPlayback(generation)) return
    try {
        val manifest = androidx.media3.exoplayer.upstream.ParsingLoadable.load(
            cacheDataSourceFactory.createDataSource(),
            com.lastwave.app.data.plugin.AlacDashManifestParser(),
            manifestUri,
            C.DATA_TYPE_MANIFEST,
        )
        // shortcut: first representation only, fine while manifests carry one; pick by track selection if that changes.
        val representation = manifest.getPeriod(0).adaptationSets.firstOrNull()?.representations?.firstOrNull() ?: return
        val index = representation.index ?: return
        val baseUrl = representation.baseUrls.firstOrNull()?.url ?: return
        val available = index.getSegmentCount(manifest.getPeriodDurationUs(0)).takeIf { it > 0 } ?: MusicPlayer.NEXT_TRACK_PREFETCH_SEGMENTS
        val first = index.firstSegmentNum
        val segments = listOfNotNull(representation.initializationUri) +
            (first until first + minOf(available, MusicPlayer.NEXT_TRACK_PREFETCH_SEGMENTS)).map(index::getSegmentUrl)
        for (segment in segments) {
            if (!canWarmPlayback(generation)) return
            cacheSingleChunk(androidx.media3.exoplayer.dash.DashUtil.buildDataSpec(representation, baseUrl, segment, 0))
        }
        android.util.Log.i("MusicPlayer", "[PRELOAD] warmed ${segments.size} DASH segments")
    } catch (_: java.io.IOException) {
        // A speculative prefix may fail while the stream remains usable.
    }
}

/**
 * Progressively caches the current stream ahead of playback under one
 * stable [MusicPlayer.ResolvedStream.cacheKey].
 *
 * Startup stays streaming-immediate: playback is prepared/started first
 * and this job begins only after [MusicPlayer.CURRENT_TRACK_CACHE_START_DELAY_MS],
 * then fills bounded [MusicPlayer.CURRENT_TRACK_CACHE_CHUNK_BYTES] windows with
 * [MusicPlayer.CURRENT_TRACK_CACHE_CHUNK_DELAY_MS] yields so it never competes as a
 * full-track predownload. Playback reads go through the same
 * CacheDataSource key (see [MusicPlayer.createPlayer]'s ResolvingDataSource), so
 * backward seeks hit ranges ExoPlayer already buffered and forward seeks
 * increasingly hit progressively cached ranges locally. YouTube fallback
 * resolution/playback is untouched; this job only adds cache.
 */
internal fun MusicPlayer.cacheCurrentTrackStream(stream: MusicPlayer.ResolvedStream?) {
    currentTrackCacheJob?.cancel()
    if (stream == null) return
    val uri = Uri.parse(stream.url)
    if (uri.scheme !in setOf("http", "https")) return
    val cacheKey = stream.cacheKey
    val requestHeaders = mediaRequestHeaders(stream)
    currentTrackCacheJob = applicationScope.launch(Dispatchers.IO) {
        // Let ExoPlayer open the stream and buffer the opening window
        // first; background caching must never delay audibility.
        delay(MusicPlayer.CURRENT_TRACK_CACHE_START_DELAY_MS)
        if (!_state.value.isPlaying) return@launch
        currentCoroutineContext().ensureActive()
        var offset = 0L
        while (isActive) {
            currentCoroutineContext().ensureActive()
            // Read-ahead beyond the player's own buffer is a byte
            // prefetch: only on unmetered routes, and paused on a handoff.
            if (_state.value.isBuffering || !_state.value.isPlaying || !networkMonitor.isUnmetered()) {
                delay(MusicPlayer.CURRENT_TRACK_CACHE_STANDBY_YIELD_MS)
                continue
            }
            // An armed crossfade standby needs the pipe to reach STATE_READY.
            // Yield while it holds the upcoming queue rather than
            // cancelling, so no progress is lost and caching resumes after
            // the hand-off. Only files big enough to still be downloading
            // at the fade ever hit this, which is why Opus never showed the
            // starvation that made lossless fades fail.
            if (crossfadeStandbyPreparing) {
                delay(MusicPlayer.CURRENT_TRACK_CACHE_STANDBY_YIELD_MS)
                continue
            }
            // Skip windows ExoPlayer already cached while playing so we
            // extend ahead of playback instead of re-downloading it.
            var skippedWindows = 0
            while (isActive && skippedWindows < MusicPlayer.CURRENT_TRACK_CACHE_MAX_SKIP_WINDOWS &&
                runCatching { mediaCache.isCached(cacheKey, offset, MusicPlayer.CURRENT_TRACK_CACHE_CHUNK_BYTES) }.getOrDefault(false)
            ) {
                offset += MusicPlayer.CURRENT_TRACK_CACHE_CHUNK_BYTES
                skippedWindows++
                if (offset >= MusicPlayer.CURRENT_TRACK_CACHE_MAX_BYTES) return@launch
            }
            if (offset >= MusicPlayer.CURRENT_TRACK_CACHE_MAX_BYTES) return@launch
            currentCoroutineContext().ensureActive()
            val dataSpec = DataSpec.Builder()
                .setUri(uri)
                .setPosition(offset)
                .setLength(MusicPlayer.CURRENT_TRACK_CACHE_CHUNK_BYTES)
                .setKey(cacheKey)
                .build()
                .withRequestHeaders(requestHeaders)
            try {
                cacheSingleChunk(dataSpec)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                // Upstream range failure (e.g. rotated signed URL) must
                // never break playback; ExoPlayer keeps streaming and the
                // next resolve restarts this job with the same stable key.
                break
            }
            offset += MusicPlayer.CURRENT_TRACK_CACHE_CHUNK_BYTES
            if (offset >= MusicPlayer.CURRENT_TRACK_CACHE_MAX_BYTES) break
            delay(MusicPlayer.CURRENT_TRACK_CACHE_CHUNK_DELAY_MS)
        }
    }
}

/** Caches one bounded [dataSpec] window; cancellable via the parent job. */
internal suspend fun MusicPlayer.cacheSingleChunk(dataSpec: DataSpec) {
    val cacheWriter = CacheWriter(
        cacheDataSourceFactory.createDataSource(),
        dataSpec,
        null,
        null,
    )
    val cancellationHandle = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
        if (cause is CancellationException) cacheWriter.cancel()
    }
    try {
        cacheWriter.cache()
    } finally {
        cancellationHandle?.dispose()
    }
}
