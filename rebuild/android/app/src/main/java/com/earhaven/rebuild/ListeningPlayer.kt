package com.earhaven.rebuild

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.earhaven.rebuild.audio.AudioState

@Composable
internal fun NowPlaying(model: ListeningModel, state: AudioState, toggle: () -> Unit, pick: () -> Unit) {
    val track = model.selected
    val size = if (track == null) 172.dp else 208.dp
    BoxWithConstraints(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 6.dp)) {
        val split = maxWidth >= size + 28.dp + 282.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
        if (split) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(28.dp),
            ) {
                WaveCover(model.palette, Modifier.size(size))
                Box(Modifier.weight(1f)) {
                    Details(model, track, state, toggle, pick, centered = false)
                }
            }
        } else {
            Column(
                Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(22.dp),
            ) {
                WaveCover(model.palette, Modifier.widthIn(max = size).fillMaxWidth().aspectRatio(1f))
                Details(model, track, state, toggle, pick, centered = true)
            }
        }
    }
}

// A square sleeve in every theme. The warm sky, paper-cut swells and fine
// contour lines share the palette, not the settings screen's style thumbnails.
@Composable
private fun WaveCover(palette: Palette, modifier: Modifier) {
    val shape = RoundedCornerShape(20.dp)
    Canvas(
        modifier.shadow(9.dp, shape).clip(shape).border(1.dp, Color.White.copy(alpha = .26f), shape),
    ) {
        val side = size.minDimension
        if (side <= 0f) return@Canvas
        val cream = lerp(palette.sun, Color.White, .60f)
        val ink = lerp(palette.seed, Color.Black, .55f)
        drawRect(Brush.linearGradient(listOf(palette.haze, cream, palette.sun)))
        val sun = Offset(side * .70f, side * .31f)
        drawCircle(lerp(cream, Color.White, .67f), side * .115f, sun)

        fun swell(y: Float, peak: Float, valley: Float, end: Float) = Path().apply {
            moveTo(0f, y * side)
            cubicTo(.31f * side, peak * side, .46f * side, valley * side, side, end * side)
        }

        fun layer(y: Float, peak: Float, valley: Float, end: Float, light: Color, dark: Color) {
            val path = swell(y, peak, valley, end).apply {
                lineTo(side, side)
                lineTo(0f, side)
                close()
            }
            drawPath(path, Brush.linearGradient(listOf(light, dark)))
        }
        layer(.43f, .09f, .82f, .34f, palette.haze, lerp(cream, palette.seed, .60f))
        layer(.55f, .91f, .20f, .48f, palette.seed, palette.haze)
        layer(.52f, .13f, .92f, .62f, lerp(palette.seed, ink, .64f), palette.seed)
        layer(.74f, .88f, .40f, .66f, palette.seed, ink)
        repeat(9) { index ->
            val shift = index * .018f
            drawPath(
                path = swell(.82f + shift, .93f + shift, .40f + 2 * shift, .69f + shift),
                color = cream.copy(alpha = .40f - index * .033f),
                style = Stroke(width = side * .003f),
            )
        }
    }
}

@Composable
private fun Details(
    model: ListeningModel,
    track: Track?,
    state: AudioState,
    toggle: () -> Unit,
    pick: () -> Unit,
    centered: Boolean,
) {
    val align = if (centered) TextAlign.Center else TextAlign.Start
    val colors = MaterialTheme.colorScheme
    val status = when {
        track == null || state.error -> R.string.local_audio
        state.isPlaying -> R.string.current
        state.durationMs == 0L -> R.string.loading
        state.positionMs == 0L -> R.string.ready
        else -> R.string.paused
    }
    Column(
        Modifier.fillMaxWidth(),
        horizontalAlignment = if (centered) Alignment.CenterHorizontally else Alignment.Start,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Icon(
                if (track != null && state.isPlaying) Icons.Default.GraphicEq else Icons.Default.MusicNote,
                null, modifier = Modifier.size(16.dp), tint = colors.primary,
            )
            Text(
                stringResource(status), style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold, letterSpacing = .8.sp, color = colors.primary,
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(
            track?.title ?: stringResource(R.string.empty_title),
            modifier = Modifier.semantics { heading() },
            style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold,
            maxLines = 3, overflow = TextOverflow.Ellipsis, textAlign = align,
        )
        if (track == null) {
            Spacer(Modifier.height(8.dp))
            Text(
                stringResource(R.string.open_hint), textAlign = align,
                style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant,
            )
            Spacer(Modifier.height(20.dp))
            Button(onClick = pick, modifier = Modifier.heightIn(min = 50.dp)) {
                Icon(Icons.Default.Add, null, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.add_file))
            }
            return@Column
        }

        Spacer(Modifier.height(18.dp))
        Panel(Modifier.fillMaxWidth()) {
            Column(
                Modifier.padding(horizontal = 18.dp, vertical = 14.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (state.error) {
                    Text(stringResource(R.string.error_read), color = colors.error, textAlign = TextAlign.Center)
                } else {
                    SeekBar(track, state, model.audio::seekTo)
                }
                Transport(model, track, state, toggle)
            }
        }
    }
}

@Composable
private fun Transport(model: ListeningModel, track: Track, state: AudioState, toggle: () -> Unit) {
    val index = model.tracks.indexOf(track)
    val (symbol, action) = when {
        state.error -> Icons.Default.Refresh to R.string.retry
        state.isPlaying -> Icons.Default.Pause to R.string.pause
        else -> Icons.Default.PlayArrow to R.string.play
    }
    Row(
        modifier = Modifier.widthIn(max = 238.dp).fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        IconButton(
            onClick = { model.tracks.getOrNull(index - 1)?.let(model::play) },
            enabled = index > 0, modifier = Modifier.size(48.dp),
        ) {
            Icon(Icons.Default.SkipPrevious, stringResource(R.string.previous), Modifier.size(26.dp))
        }
        FilledIconButton(onClick = toggle, modifier = Modifier.size(62.dp), shape = CircleShape) {
            Icon(symbol, stringResource(action), Modifier.size(32.dp))
        }
        IconButton(
            onClick = { model.tracks.getOrNull(index + 1)?.let(model::play) },
            enabled = index >= 0 && index < model.tracks.lastIndex, modifier = Modifier.size(48.dp),
        ) {
            Icon(Icons.Default.SkipNext, stringResource(R.string.next), Modifier.size(26.dp))
        }
    }
}

@Composable
private fun SeekBar(track: Track, state: AudioState, seek: (Long) -> Unit) {
    val duration = state.durationMs
    var drag by remember(track.uri, duration) { mutableStateOf<Float?>(null) }
    val current = drag?.let { (it * duration).toLong() } ?: state.positionMs
    val value = if (duration > 0) current.toFloat() / duration else 0f
    val position = timeLabel(current)
    val length = if (duration > 0) timeLabel(duration) else "–:––"
    val description = stringResource(R.string.seek)
    val colors = MaterialTheme.colorScheme
    Column {
        Slider(
            value = value.coerceIn(0f, 1f),
            enabled = duration > 0,
            onValueChange = { drag = it },
            onValueChangeFinished = {
                drag?.let { seek((it * duration).toLong()) }
                drag = null
            },
            modifier = Modifier.heightIn(min = 48.dp).semantics {
                contentDescription = description
                stateDescription = "$position / $length"
            },
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(position, style = MaterialTheme.typography.labelMedium, color = colors.primary)
            Text(length, style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
        }
    }
}
