package com.lastwave.app.ui.common

import androidx.compose.animation.core.InfiniteRepeatableSpec
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.foundation.basicMarquee
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier

/** False while this content cannot be seen (off-screen tab, or under the fully open player). */
val LocalAmbientAnimationsActive = compositionLocalOf { true }

val LocalArtworkViewModel = staticCompositionLocalOf<ArtworkViewModel?> { null }
val LocalArtworkCellular = compositionLocalOf<Boolean?> { null }

@Composable
fun AmbientAnimationsGate(visible: () -> Boolean, content: @Composable () -> Unit) {
    val parent = LocalAmbientAnimationsActive.current
    CompositionLocalProvider(LocalAmbientAnimationsActive provides (parent && visible()), content = content)
}

/**
 * An endless float animation that holds [initialValue] while this content cannot be seen.
 * Off-screen tabs stay composed, and an ungated loop kept requesting a frame every vsync.
 */
@Composable
fun rememberAmbientFloat(
    initialValue: Float,
    targetValue: Float,
    animationSpec: InfiniteRepeatableSpec<Float>,
    label: String,
): State<Float> {
    if (!LocalAmbientAnimationsActive.current) return remember { mutableFloatStateOf(initialValue) }
    return rememberInfiniteTransition(label).animateFloat(initialValue, targetValue, animationSpec, label)
}

// An endless marquee on a long title redrew the paused player every frame (~50 fps, measured).
// A paused title must keep its normal wrapping: basicMarquee forces a single clipped line and
// swallows TextOverflow.Ellipsis, so the caller's maxLines = 2 never got an ellipsis. Applying
// it only while playing returns the text to maxLines + Ellipsis when playback stops.
fun Modifier.playingMarquee(isPlaying: Boolean): Modifier =
    if (isPlaying) basicMarquee(iterations = Int.MAX_VALUE) else this
