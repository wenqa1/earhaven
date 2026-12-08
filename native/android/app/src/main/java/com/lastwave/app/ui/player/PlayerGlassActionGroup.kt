package com.lastwave.app.ui.player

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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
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
                minScrim = if (useDarkFallback) 0.62f else 0.57f,
                maxScrim = if (useDarkFallback) 0.68f else 0.67f,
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
    IconButton(
        onClick = onClick,
        modifier = modifier.height(48.dp),
        colors = IconButtonDefaults.iconButtonColors(
            containerColor = if (active) colors.secondaryContainer else Color.Transparent,
            contentColor = if (active) colors.onSecondaryContainer else LocalContentColor.current,
        ),
    ) {
        Icon(icon, label, modifier = Modifier.size(22.dp))
    }
}
