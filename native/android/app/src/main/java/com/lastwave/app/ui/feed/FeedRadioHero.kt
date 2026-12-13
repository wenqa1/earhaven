package com.lastwave.app.ui.feed

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.lastwave.app.R
import com.lastwave.app.data.music.YouTubeMusicTrack

@Composable
internal fun InfiniteRadioHero(
    quickPicks: List<YouTubeMusicTrack>,
    loading: Boolean,
    onPlay: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val haptics = LocalHapticFeedback.current
    val cover = quickPicks.firstOrNull { !it.artworkUrl.isNullOrBlank() }?.artworkUrl
    val wash = lerp(colors.surfaceContainerHigh, colors.tertiaryContainer, 0.6f)
    BoxWithConstraints(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)
            .clip(RoundedCornerShape(28.dp))
            .background(Brush.linearGradient(listOf(colors.surfaceContainerHigh, wash)))
            .padding(16.dp),
    ) {
        val scale = LocalDensity.current.fontScale
        val sleeve = (maxWidth * 0.32f).coerceIn(76.dp, 144.dp)
        // At larger type sizes, give the copy the whole line and move the record beside Play.
        val sideBySide = maxWidth >= sleeve * RecordWidth + 16.dp + 144.dp * scale
        val compactRecord = !sideBySide && maxWidth >= 140.dp + 40.dp * scale
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    stringResource(R.string.home_section_infinite_radio_title),
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    color = colors.onSurface,
                    modifier = Modifier.semantics { heading() },
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    stringResource(R.string.earhaven_home_radio_summary),
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant,
                )
                Spacer(Modifier.height(16.dp))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    if (loading) {
                        Box(Modifier.size(100.dp, 48.dp).background(colors.surfaceContainerHighest, CircleShape))
                    } else {
                        val playLabel = stringResource(R.string.earhaven_home_radio_play)
                        Button(
                            onClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.ContextClick)
                                onPlay()
                            },
                            enabled = quickPicks.isNotEmpty(),
                            modifier = Modifier.heightIn(min = 48.dp),
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                        ) {
                            Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(20.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(
                                stringResource(R.string.feed_play_cd),
                                modifier = Modifier.clearAndSetSemantics { contentDescription = playLabel },
                            )
                        }
                    }
                    if (compactRecord) {
                        Spacer(Modifier.weight(1f))
                        RadioSleeve(cover, 48.dp)
                    }
                }
            }
            if (sideBySide) RadioSleeve(cover, sleeve)
        }
    }
}

private const val RecordWidth = 1.36f

@Composable
private fun RadioSleeve(cover: String?, edge: Dp) {
    val colors = MaterialTheme.colorScheme
    Box(Modifier.size(width = edge * RecordWidth, height = edge)) {
        Canvas(Modifier.align(Alignment.CenterEnd).size(edge)) {
            val radius = size.minDimension / 2f
            drawCircle(lerp(colors.scrim, colors.tertiary, 0.2f))
            val groove = lerp(colors.tertiaryContainer, colors.onTertiaryContainer, 0.5f)
            repeat(7) { index ->
                drawCircle(
                    color = groove.copy(alpha = 0.38f),
                    radius = radius * (0.48f + index * 0.075f),
                    style = Stroke(width = 0.6.dp.toPx()),
                )
            }
            drawCircle(colors.tertiaryContainer, radius * 0.4f)
        }
        Box(
            modifier = Modifier.align(Alignment.CenterStart).size(edge)
                .clip(RoundedCornerShape(12.dp)).background(colors.tertiary),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Filled.GraphicEq, null, Modifier.size(edge * 0.45f), tint = colors.onTertiary)
            if (cover != null) {
                AsyncImage(
                    model = cover,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }
}
