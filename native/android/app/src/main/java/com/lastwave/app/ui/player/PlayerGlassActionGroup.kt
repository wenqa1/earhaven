package com.lastwave.app.ui.player

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.lastwave.app.ui.common.ExpressiveMotion
import com.lastwave.app.ui.theme.LocalLiquidGlassBackdrop
import com.lastwave.app.ui.theme.isLiquidGlassBackdropSupported
import com.lastwave.app.ui.theme.liquidGlass

@Composable
internal fun PlayerGlassActionGroup(
    modifier: Modifier = Modifier,
    useDarkFallback: Boolean = false,
    content: @Composable RowScope.() -> Unit,
) {
    val backdrop = LocalLiquidGlassBackdrop.current.takeIf { isLiquidGlassBackdropSupported() }
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = modifier,
        shape = CircleShape,
        color = when {
            backdrop != null -> Color.Transparent
            useDarkFallback -> Color(0xFF242428)
            else -> colors.surfaceContainerHigh
        },
        contentColor = if (backdrop != null || useDarkFallback) Color.White else colors.onSurface,
    ) {
        val glass = if (backdrop != null) {
            Modifier.liquidGlass(
                backdrop = backdrop,
                luminanceAnimation = 0.5f,
                shape = CircleShape,
                interactive = false,
                // White media titles and dimmer subtitles must stay legible over bright artwork.
                minScrim = if (useDarkFallback) 0.62f else 0.38f,
                maxScrim = if (useDarkFallback) 0.8f else 0.56f,
                forceDark = true,
            )
        } else {
            Modifier
        }
        Row(
            modifier = glass,
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
            content = content,
        )
    }
}

@Composable
internal fun PlayerGlassActionButton(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    active: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.83f else 1f,
        animationSpec = ExpressiveMotion.spatialSpring(),
        label = "playerActionScale",
    )
    IconButton(
        onClick = onClick,
        modifier = modifier.height(48.dp),
        interactionSource = interaction,
        colors = IconButtonDefaults.iconButtonColors(
            containerColor = if (active) colors.secondaryContainer else Color.Transparent,
            contentColor = if (active) colors.onSecondaryContainer else LocalContentColor.current,
        ),
    ) {
        Icon(
            icon,
            label,
            modifier = Modifier.size(22.dp).graphicsLayer {
                scaleX = scale
                scaleY = scale
            },
        )
    }
}
