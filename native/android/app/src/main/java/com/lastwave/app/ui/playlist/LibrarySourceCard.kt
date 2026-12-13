package com.lastwave.app.ui.playlist

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForwardIos
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.lastwave.app.ui.player.PlayingWaveBars

/**
 * Shared library entry: the icon and artwork are decorative; the entire surface is
 * one button. Titles can wrap as font scale grows instead of losing the entry name.
 */
@Composable
internal fun LibrarySourceCard(
    title: String,
    subtitle: String,
    icon: ImageVector,
    emphasized: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    playing: Boolean = false,
    compact: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    val container = if (emphasized) colors.primaryContainer else colors.surfaceContainerHigh
    val foreground = if (emphasized) colors.onPrimaryContainer else colors.onSurface
    val secondary = if (emphasized) foreground else colors.onSurfaceVariant
    val iconBackground = if (emphasized) colors.primary else colors.secondaryContainer
    val iconForeground = if (emphasized) colors.onPrimary else colors.onSecondaryContainer

    Surface(
        onClick = onClick,
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        color = container,
        contentColor = foreground,
    ) {
        Box {
            if (emphasized) {
                RecordGrooves(
                    color = foreground,
                    modifier = Modifier.matchParentSize(),
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = if (compact) 76.dp else 96.dp)
                    .padding(horizontal = 16.dp, vertical = if (compact) 10.dp else 16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = iconBackground,
                    contentColor = iconForeground,
                    modifier = Modifier.size(48.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        if (playing) {
                            PlayingWaveBars(waveColor = iconForeground, containerColor = Color.Transparent)
                        } else {
                            Icon(icon, contentDescription = null, modifier = Modifier.size(22.dp))
                        }
                    }
                }

                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = foreground,
                    )
                    Text(text = subtitle, style = MaterialTheme.typography.bodySmall, color = secondary)
                }

                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowForwardIos,
                    contentDescription = null,
                    tint = secondary,
                    modifier = Modifier.size(12.dp),
                )
            }
        }
    }
}

@Composable
private fun RecordGrooves(color: Color, modifier: Modifier) {
    Canvas(modifier) {
        val radius = size.height * 1.1f
        val end = if (layoutDirection == LayoutDirection.Ltr) size.width else 0f
        val center = Offset(end, size.height * .46f)
        listOf(.52f, .63f, .74f, .85f, .96f).forEach { ring ->
            drawCircle(
                color = color.copy(alpha = .09f),
                radius = radius * ring,
                center = center,
                style = Stroke(width = 1.dp.toPx()),
            )
        }
    }
}
