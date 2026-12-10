package com.lastwave.app.ui.feed

import androidx.compose.foundation.background
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import com.lastwave.app.ui.theme.LayerBackdrop
import com.lastwave.app.ui.theme.isLiquidGlassBackdropSupported
import com.lastwave.app.ui.theme.liquidGlass
import com.lastwave.app.ui.theme.liquidGlassSource
import com.lastwave.app.ui.theme.rememberLayerBackdrop
import com.lastwave.app.ui.shell.navigationRail
import io.github.fletchmckee.liquid.LiquidState
import io.github.fletchmckee.liquid.liquefiable

@Composable
internal fun rememberArtworkGlassFallback(state: LiquidState?): LayerBackdrop? =
    if (state == null && isLiquidGlassBackdropSupported()) rememberLayerBackdrop() else null

@Composable
internal fun Modifier.feedArtworkSource(state: LiquidState?, fallback: LayerBackdrop?): Modifier =
    if (state != null) liquefiable(state) else liquidGlassSource(fallback)

@Composable
internal fun Modifier.feedArtworkGlass(
    state: LiquidState?,
    shape: Shape,
    fallback: LayerBackdrop? = null,
): Modifier = when {
    state != null -> navigationRail(state, Color(0xAD111319), railShape = shape)
    fallback != null -> liquidGlass(
        backdrop = fallback,
        luminanceAnimation = 0.5f,
        shape = shape,
        interactive = false,
        minScrim = 0.60f,
        maxScrim = 0.70f,
        forceDark = true,
    )
    else -> background(Color(0xC6111319), shape)
}
