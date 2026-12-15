package com.earhaven.rebuild

/** Conservative first pass: only a declared MP4 with real picture and sound tracks. */
internal object LocalVideoPolicy {
    fun accepts(type: String?): Boolean = type?.trim()?.equals("video/mp4", ignoreCase = true) == true

    fun aspect(width: Int, height: Int, durationMs: Long, video: Boolean, audio: Boolean): Float? {
        if (!video || !audio || width <= 0 || height <= 0 || durationMs <= 0L) return null
        return (width.toFloat() / height).takeIf { it in 0.05f..20f }
    }

    // Never seek past EOF when reopening a transient surface after rotation.
    fun resumeAt(positionMs: Long, durationMs: Long): Long =
        if (durationMs > 0) positionMs.coerceIn(0L, durationMs) else 0L
}
