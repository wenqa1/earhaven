package com.earhaven.rebuild

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

private val StageBlack = Color(0xFF06090E)
private val DeckInk = Color(0xFF16202D)

@Composable
private fun Modifier.watchGlass(shape: Shape, accent: Boolean = false): Modifier {
    val glass = LocalHomeGlass.current
    val strong = moonlitSystemHighContrast()
    val shade = if (strong) Color.Black else DeckInk
    val tint = if (accent) PlayerAmber else PlayerIvory
    return if (glass.translucent && !strong) {
        val edge = glass.finish.edge.coerceIn(0f, 1f)
        val frost = glass.finish.opacity.coerceIn(0f, 1f)
        val light = lerp(shade, tint, .09f + edge * .04f)
        background(Brush.verticalGradient(listOf(light.copy(alpha = .85f + .15f * frost), shade)), shape)
            .border(1.dp, Brush.linearGradient(listOf(
                tint.copy(alpha = .43f + edge * .19f), tint.copy(alpha = .17f),
            )), shape)
    } else {
        background(shade, shape).border(1.dp, tint.copy(alpha = if (strong) .84f else .46f), shape)
    }
}

@Composable
internal fun VideoWatchHeader(temporary: Boolean, closeLabel: Int, options: () -> Unit, close: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(top = 7.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (LocalDensity.current.fontScale <= 1.35f) {
                Box(Modifier.size(18.dp, 2.dp).background(PlayerAmber, CircleShape))
            }
            Text(stringResource(R.string.video_title),
                modifier = if (temporary) Modifier.semantics { heading() } else Modifier,
                style = if (temporary) MaterialTheme.typography.titleLarge else MaterialTheme.typography.labelLarge,
                color = if (temporary) PlayerIvory else PlayerAmber,
                fontFamily = if (temporary) FontFamily.Serif else null)
        }
        Row(Modifier.watchGlass(CircleShape)) {
            PlayerLayoutIcon(options)
            IconButton(onClick = close, modifier = Modifier.size(48.dp)) {
                Icon(Icons.Default.Close, stringResource(closeLabel), tint = PlayerIvory)
            }
        }
    }
}

@Composable
internal fun VideoWatchAction(
    label: Int, icon: ImageVector, onClick: () -> Unit, modifier: Modifier = Modifier,
) {
    TextButton(
        onClick = onClick,
        modifier = modifier.heightIn(min = 48.dp).watchGlass(CircleShape, accent = true),
    ) {
        Icon(icon, null, Modifier.size(19.dp), tint = PlayerAmber)
        Spacer(Modifier.width(8.dp))
        Text(stringResource(label), color = PlayerIvory, textAlign = TextAlign.Center)
    }
}

@Composable
internal fun VideoWatchTransport(
    model: ListeningModel, playing: Boolean, ready: Boolean, toggle: () -> Unit,
    afterSeek: @Composable () -> Unit,
    listenOnly: (() -> Unit)? = null,
) {
    Column(
        Modifier.fillMaxWidth().watchGlass(MaterialTheme.shapes.extraLarge).padding(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        afterSeek()
        Box(Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
            AppVolumeButton(model, modifier = Modifier.align(Alignment.CenterStart).watchGlass(CircleShape),
                tint = PlayerIvory)
            FilledIconButton(
                onClick = toggle, enabled = ready, modifier = Modifier.align(Alignment.Center).size(56.dp),
                colors = IconButtonDefaults.filledIconButtonColors(
                    containerColor = PlayerAmber, contentColor = PlayerInk,
                    disabledContainerColor = DeckInk, disabledContentColor = PlayerMuted,
                ),
            ) {
                Icon(if (playing) Icons.Default.Pause else Icons.Default.PlayArrow,
                    stringResource(if (playing) R.string.pause else R.string.play))
            }
        }
        if (listenOnly != null) {
            VideoWatchAction(R.string.video_listen, Icons.Default.Headphones, listenOnly, Modifier.fillMaxWidth())
        } else {
            Text(stringResource(R.string.video_hint), Modifier.fillMaxWidth().padding(bottom = 2.dp),
                style = MaterialTheme.typography.labelMedium, color = PlayerMuted, textAlign = TextAlign.Center)
        }
    }
}

/** One measured picture slot, including during preset changes and window resizes. */
@Composable
internal fun PlayerVideoLayout(
    layout: PlayerLayoutPreference, palette: Palette, ratio: Float?, title: String? = null,
    header: @Composable () -> Unit, lyrics: @Composable () -> Unit,
    controls: @Composable () -> Unit, picture: @Composable BoxScope.() -> Unit,
) {
    val preset = layout.visible
    val showLyrics = preset == PlayerLayoutPreset.LyricsFirst
    val compact = preset == PlayerLayoutPreset.Compact
    val highContrast = moonlitSystemHighContrast()
    val base = if (highContrast) Color.Black else PlayerInk
    val wash = if (LocalHomeGlass.current.translucent && !highContrast) lerp(base, palette.haze, .10f) else base
    BoxWithConstraints(
        Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(base, wash, base))).safeDrawingPadding(),
        contentAlignment = Alignment.TopCenter,
    ) {
        val viewport = maxHeight
        val sideBySide = useVideoLayoutColumns(maxWidth.value, viewport.value, LocalDensity.current.fontScale)
        val edge = if (maxWidth < 360.dp) 12.dp else if (maxWidth < 600.dp) 14.dp else 24.dp
        val gap = if (sideBySide) 22.dp else if (viewport < 520.dp) 10.dp else 16.dp
        Layout(
            modifier = Modifier.widthIn(max = 1_120.dp).fillMaxWidth().verticalScroll(rememberScrollState()),
            content = {
                Column(Modifier.fillMaxWidth()) {
                    header()
                    PlayerLayoutPreviewBanner(layout)
                }
                Box { if (showLyrics) lyrics() }
                Box { controls() }
                Box(
                    Modifier.background(StageBlack)
                        .border(1.dp, Brush.linearGradient(listOf(
                            PlayerIvory.copy(alpha = if (highContrast) 1f else .41f),
                            PlayerIvory.copy(alpha = if (highContrast) 1f else .19f),
                        )), RectangleShape)
                        .padding(1.dp),
                    contentAlignment = Alignment.Center,
                    content = picture,
                )
                Box {
                    if (title != null) {
                        Text(title, Modifier.fillMaxWidth().semantics { heading() }, color = PlayerIvory,
                            style = MaterialTheme.typography.headlineSmall, fontFamily = FontFamily.Serif,
                            fontWeight = FontWeight.SemiBold, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    }
                }
            },
        ) { slots, constraints ->
            val width = constraints.maxWidth
            val inset = edge.roundToPx().coerceAtMost((width - 1).coerceAtLeast(0) / 2)
            val usable = (width - 2 * inset).coerceAtLeast(1)
            val space = gap.roundToPx()
            val viewportPx = viewport.roundToPx()
            val heading = slots[0].measure(Constraints.fixedWidth(usable))
            val body = (viewportPx - heading.height).coerceAtLeast(1)
            val deckWidth = if (sideBySide) (usable * .35f).roundToInt().coerceIn(202.dp.roundToPx(), 378.dp.roundToPx())
                else minOf(usable, 600.dp.roundToPx())
            val notes = slots[1].measure(Constraints.fixedWidth(deckWidth))
            val deck = slots[2].measure(Constraints.fixedWidth(deckWidth))
            val stageRoom = if (sideBySide) usable - deckWidth - space else usable
            val heightLimit = if (sideBySide) (body - 2 * space).coerceIn(104.dp.roundToPx(), 680.dp.roundToPx())
                else videoLayoutHeight(preset, body.toDp().value).dp.roundToPx().coerceAtMost(680.dp.roundToPx())
            val frameInset = 2 * 1.dp.roundToPx()
            val (imageWidth, imageHeight) = fittedVideoSize(ratio, stageRoom - frameInset, heightLimit - frameInset)
            val frame = slots[3].measure(Constraints.fixed(imageWidth + frameInset, imageHeight + frameInset))
            val caption = slots[4].measure(Constraints.fixedWidth(if (sideBySide) stageRoom else usable))
            val captionHeight = if (caption.height > 0) caption.height + space / 2 else 0
            val notesHeight = if (showLyrics) notes.height + space else 0
            val groupHeight = if (sideBySide) maxOf(frame.height, deck.height + notesHeight)
                else frame.height + deck.height + notesHeight + space
            // Keep the image and controls together; long notes and accessibility text scroll.
            val titleTop = heading.height + maxOf(space, (body - groupHeight - captionHeight) / 2)
            val top = titleTop + captionHeight
            layout(width, maxOf(viewportPx, top + groupHeight + space)) {
                heading.placeRelative(inset, 0)
                if (captionHeight > 0) {
                    caption.placeRelative(if (sideBySide && compact) inset + deckWidth + space else inset, titleTop)
                }
                if (sideBySide) {
                    val rail = if (compact) inset else inset + stageRoom + space
                    val image = (if (compact) inset + deckWidth + space else inset) + (stageRoom - frame.width) / 2
                    val railTop = top + (groupHeight - deck.height - notesHeight) / 2
                    if (showLyrics) notes.placeRelative(rail, railTop)
                    frame.placeRelative(image, top + (groupHeight - frame.height) / 2)
                    deck.placeRelative(rail, railTop + notesHeight)
                } else {
                    val middle = (width - deckWidth) / 2
                    if (showLyrics) notes.placeRelative(middle, top)
                    frame.placeRelative((width - frame.width) / 2, top + notesHeight + if (compact) deck.height + space else 0)
                    deck.placeRelative(middle, top + if (compact) 0 else notesHeight + frame.height + space)
                }
            }
        }
    }
}
