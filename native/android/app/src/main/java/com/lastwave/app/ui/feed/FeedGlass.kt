package com.lastwave.app.ui.feed

import androidx.compose.foundation.background
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import com.lastwave.app.ui.theme.LayerBackdrop
import com.lastwave.app.ui.theme.isLiquidGlassBackdropSupported
import com.lastwave.app.ui.theme.liquidGlass
import com.lastwave.app.ui.theme.rememberLayerBackdrop

@Composable
internal fun rememberArtworkGlassBackdrop(): LayerBackdrop? =
    if (isLiquidGlassBackdropSupported()) rememberLayerBackdrop() else null

@Composable
internal fun Modifier.feedArtworkGlass(backdrop: LayerBackdrop?, shape: Shape): Modifier =
    if (backdrop != null) {
        liquidGlass(
            backdrop = backdrop,
            luminanceAnimation = 0.5f,
            shape = shape,
            interactive = false,
            minScrim = 0.56f,
            forceDark = true,
        )
    } else {
        background(Color(0xFF23272F), shape)
    }
