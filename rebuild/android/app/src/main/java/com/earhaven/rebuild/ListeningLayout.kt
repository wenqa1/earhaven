package com.earhaven.rebuild

internal enum class LibraryArrangement { Single, WithPlaybackPreview }

/** Use available content space after insets, not the device model or raw screen pixels. */
internal fun libraryArrangement(widthDp: Float, heightDp: Float, fontScale: Float): LibraryArrangement {
    val valid = widthDp.isFinite() && heightDp.isFinite() && fontScale.isFinite() && fontScale > 0
    return if (valid && widthDp >= 840f && heightDp >= 520f && fontScale < 1.5f)
        LibraryArrangement.WithPlaybackPreview else LibraryArrangement.Single
}
