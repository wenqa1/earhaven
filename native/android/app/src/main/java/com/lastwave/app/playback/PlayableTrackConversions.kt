package com.lastwave.app.playback

import android.net.Uri
import com.lastwave.app.data.generate.GeneratedTrack
import com.lastwave.app.data.generate.LocalAudioFormats

internal fun PlayableTrack.toGeneratedTrack() = GeneratedTrack(
    name = title,
    artist = artist,
    artworkUrl = artworkUrl,
    album = album,
    trackNumber = trackNumber,
    durationMs = durationMs,
    isVideo = isLocalVideo(),
    // Pure device-local files (no videoId) keep their storage path/URI so offline likes
    // and offline playlists operate on the file directly.
    url = when {
        isLocalVideo() && playbackUrl?.startsWith("file://") == true -> Uri.parse(playbackUrl).path.orEmpty()
        videoId.isNullOrBlank() -> LocalAudioFormats.importedPathOrNull(playbackUrl).orEmpty()
        else -> LocalAudioFormats.importedPathOrNull(playbackUrl) ?: "https://music.youtube.com/watch?v=$videoId"
    },
)
