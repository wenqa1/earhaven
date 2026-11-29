package com.pcxx.earhaven.nativeapp.domain

data class AudioItem(
    val id: String,
    val title: String,
    val artist: String,
    val durationMs: Long,
    val artworkPath: String? = null,
    val origin: AudioOrigin = AudioOrigin.LOCAL_AUDIO,
    val dedupeKey: String? = null,
    val coverMode: CoverMode = CoverMode.AUTO,
    val creatorId: String? = null,
    val createdAt: Long = 0L,
)
