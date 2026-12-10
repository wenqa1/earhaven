package com.lastwave.app.ui.player

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.lastwave.app.R
import com.lastwave.app.ui.common.ExpressiveMotion
import com.lastwave.app.ui.theme.LiquidGlassPreset
import com.lastwave.app.ui.theme.LiquidGlassSurface
import com.lastwave.app.ui.theme.LocalLiquidGlass
import com.lastwave.app.ui.theme.liquidGlassChrome
import com.lastwave.app.ui.theme.liquidGlassContainerColor

@Composable
internal fun LocalVideoModeSelector(watching: Boolean, onSelect: (Boolean) -> Unit) {
    val position by animateFloatAsState(
        targetValue = if (watching) 1f else 0f,
        animationSpec = ExpressiveMotion.spatialSpring(),
        label = "localVideoModePosition",
    )
    PlayerGlassActionGroup(useDarkFallback = true) {
        Row(
            Modifier.width(IntrinsicSize.Max).selectableGroup().drawWithCache {
                val inset = 4.dp.toPx()
                val highlightHeight = size.height - 2 * inset
                val cellWidth = size.width / 2f
                val corner = CornerRadius(highlightHeight / 2f)
                val highlightSize = Size(cellWidth - 2 * inset, highlightHeight)
                val sheen = Brush.verticalGradient(
                    listOf(Color.White.copy(alpha = 0.34f), Color.White.copy(alpha = 0.16f)),
                    startY = inset,
                    endY = size.height - inset,
                )
                val edge = Stroke(1.dp.toPx())
                onDrawBehind {
                    if (highlightSize.width > 0f && highlightSize.height > 0f) {
                        val fraction = position.coerceIn(0f, 1f)
                        val start = if (layoutDirection == LayoutDirection.Ltr) fraction else 1f - fraction
                        val offset = Offset(inset + cellWidth * start, inset)
                        drawRoundRect(sheen, topLeft = offset, size = highlightSize, cornerRadius = corner)
                        drawRoundRect(Color.White.copy(alpha = 0.25f), topLeft = offset, size = highlightSize,
                            cornerRadius = corner, style = edge)
                    }
                }
            },
        ) {
            LocalVideoModeOption(stringResource(R.string.local_video_listen), !watching, Modifier.weight(1f)) { onSelect(false) }
            LocalVideoModeOption(stringResource(R.string.local_video_watch), watching, Modifier.weight(1f)) { onSelect(true) }
        }
    }
}

@Composable
private fun LocalVideoModeOption(label: String, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.92f else 1f,
        animationSpec = ExpressiveMotion.spatialSpring(),
        label = "localVideoModeScale",
    )
    val changeMode = hapticClick(action = onClick)
    Box(
        modifier = modifier
            .defaultMinSize(minHeight = 48.dp)
            .clip(CircleShape)
            .selectable(
                selected = selected,
                interactionSource = interaction,
                indication = null,
                role = Role.Tab,
                onClick = { if (!selected) changeMode() },
            )
            .padding(4.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                }
                .padding(horizontal = 14.dp, vertical = 7.dp),
        )
    }
}

@Composable
internal fun LocalVideoCoverButton(onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.82f else 1f,
        animationSpec = ExpressiveMotion.spatialSpring(),
        label = "localVideoCoverScale",
    )
    LiquidGlassSurface(
        glassModifier = Modifier.liquidGlassChrome(
            CircleShape, LocalLiquidGlass.current, LiquidGlassPreset.PlayerControls, interactionSource = interaction,
        ),
        onClick = hapticClick(action = onClick),
        interactionSource = interaction,
        shape = CircleShape,
        color = liquidGlassContainerColor(Color.White.copy(alpha = 0.14f)),
        contentColor = Color.White.copy(alpha = 0.90f),
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
        modifier = Modifier.size(48.dp).graphicsLayer {
            scaleX = scale
            scaleY = scale
        },
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Icon(
                Icons.Filled.Edit,
                contentDescription = stringResource(R.string.local_video_edit_cover),
                modifier = Modifier.size(22.dp),
            )
        }
    }
}
