package com.pcxx.earhaven.nativeapp.domain

data class AudioItem(
    val id: String,
    val title: String,
    val artist: String,
    val durationMs: Long,
    val artworkPath: String? = null,
)
