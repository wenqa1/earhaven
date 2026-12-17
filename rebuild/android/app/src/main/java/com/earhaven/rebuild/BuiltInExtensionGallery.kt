package com.earhaven.rebuild

import android.graphics.BitmapFactory
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun BuiltInExtensionsSetting(layout: PlayerLayoutPreference, theme: MoonlitCovePreference) {
    var open by remember { mutableStateOf(false) }
    // Share one 384 × 256 still among the entry, cards and enlarged examples.
    // No user artwork, media session or network access is involved.
    val resources = LocalContext.current.resources
    val artwork by produceState<ImageBitmap?>(null, resources) {
        value = withContext(Dispatchers.Default) {
            val options = BitmapFactory.Options().apply { inSampleSize = 4; inScaled = false }
            BitmapFactory.decodeResource(resources, R.drawable.editorial_dusk, options)?.asImageBitmap()
        }
    }
    val title = stringResource(R.string.extension_gallery_title)
    val applied = layout.selection.saved
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth()) {
        HorizontalDivider(color = colors.onSurface.copy(alpha = .16f))
        Row(
            Modifier.fillMaxWidth().clip(MaterialTheme.shapes.large)
                .clickable(role = Role.Button) { open = true }
                .heightIn(min = 76.dp).padding(horizontal = 8.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val decorative = LocalDensity.current.fontScale <= 1.35f
            if (decorative) {
                GalleryLayoutSketch(applied, artwork, video = false, modifier = Modifier.size(48.dp, 58.dp))
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(stringResource(galleryTitle(applied)), style = MaterialTheme.typography.labelLarge,
                    color = colors.primary)
                Text(stringResource(R.string.extension_gallery_entry_hint),
                    style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
            }
            if (decorative) {
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null,
                    modifier = Modifier.size(20.dp), tint = colors.onSurfaceVariant)
            }
        }
        HorizontalDivider(color = colors.onSurface.copy(alpha = .16f))
    }
    if (open) BuiltInExtensionGallery(layout, theme, artwork, close = { open = false })
}

@Composable
private fun BuiltInExtensionGallery(
    layout: PlayerLayoutPreference, theme: MoonlitCovePreference, artwork: ImageBitmap?, close: () -> Unit,
) {
    // Previews live only in this dialog. They neither set nor reuse the real player's draft.
    var draft by remember { mutableStateOf<BuiltInLayoutDraft?>(null) }
    var themeDraft by remember { mutableStateOf<Boolean?>(null) }
    val listScroll = rememberScrollState()
    val applied = layout.selection.saved
    val galleryTitle = stringResource(R.string.extension_gallery_title)
    val browsing = draft == null && themeDraft == null
    Dialog(
        onDismissRequest = {
            when {
                themeDraft != null -> themeDraft = null
                draft != null -> draft = null
                else -> close()
            }
        },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 12.dp, vertical = 10.dp),
            contentAlignment = Alignment.Center,
        ) {
            Surface(
                modifier = Modifier.widthIn(max = 680.dp).fillMaxWidth()
                    .then(if (browsing) Modifier else Modifier.fillMaxHeight())
                    .semantics { paneTitle = galleryTitle },
                shape = MaterialTheme.shapes.extraLarge,
                color = MaterialTheme.colorScheme.surface,
            ) {
                Column {
                    Row(
                        Modifier.fillMaxWidth().padding(start = 18.dp, end = 8.dp, top = 8.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            galleryTitle, Modifier.weight(1f).semantics { heading() },
                            style = MaterialTheme.typography.titleLarge,
                            fontFamily = FontFamily.Serif, fontWeight = FontWeight.SemiBold,
                        )
                        IconButton(onClick = close, modifier = Modifier.size(48.dp)) {
                            Icon(Icons.Default.Close, stringResource(R.string.extension_gallery_close))
                        }
                    }
                    HorizontalDivider()
                    val pending = draft
                    val themeAtOpen = themeDraft
                    if (themeAtOpen != null) {
                        MoonlitCovePreview(
                            appliedAtOpen = themeAtOpen,
                            current = theme.applied,
                            modifier = Modifier.weight(1f).fillMaxWidth(),
                            close = { themeDraft = null },
                            confirm = { enabled ->
                                if (theme.applied == themeAtOpen) theme.select(enabled)
                                themeDraft = null
                            },
                        )
                    } else if (pending == null) {
                        Column(
                            Modifier.weight(1f, fill = false).fillMaxWidth().verticalScroll(listScroll).padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(stringResource(R.string.extension_gallery_scope),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(stringResource(R.string.player_layout_title), Modifier.semantics { heading() },
                                style = MaterialTheme.typography.titleMedium)
                            for (preset in PlayerLayoutPreset.entries) {
                                BuiltInLayoutCard(preset, artwork, applied = preset == applied) {
                                    draft = BuiltInLayoutDraft.preview(preset, applied)
                                }
                            }
                            if (applied != PlayerLayoutPreset.Default) {
                                HomeGlassAction(
                                    onClick = { draft = BuiltInLayoutDraft.restore(applied) },
                                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                                ) { Text(stringResource(R.string.extension_gallery_restore)) }
                            }
                            Text(stringResource(R.string.moonlit_cove_heading), Modifier.semantics { heading() },
                                style = MaterialTheme.typography.titleMedium)
                            MoonlitCoveCard(theme.applied) { themeDraft = theme.applied }
                        }
                    } else {
                        key(pending) {
                            BuiltInLayoutPreview(
                                draft = pending,
                                artwork = artwork,
                                applied = applied,
                                modifier = Modifier.weight(1f).fillMaxWidth(),
                                cancel = { draft = null },
                                disable = { draft = BuiltInLayoutDraft.disable(pending.preset, layout.selection.saved) },
                                confirm = {
                                    pending.confirmed(layout.selection.saved)?.let { target ->
                                        layout.preview(target)
                                        layout.apply()
                                    }
                                    draft = null
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BuiltInLayoutCard(
    preset: PlayerLayoutPreset, artwork: ImageBitmap?, applied: Boolean, preview: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val glass = LocalHomeGlass.current
    // Opaque under the text, even at minimum frost. The selected wash follows
    // the user's palette, not the artwork; solid and high-contrast modes have no wash.
    val frost = glass.finish.opacity.coerceIn(0f, 1f)
    val base = when {
        !glass.translucent -> colors.surface
        applied -> lerp(colors.surface, colors.background, .76f)
        else -> lerp(colors.surface, colors.primary, .083f - .05f * frost)
    }
    val finish = if (applied && glass.translucent) {
        val glow = lerp(base, colors.primary, .18f - .09f * frost)
        Modifier.background(Brush.linearGradient(listOf(base, glow)))
    } else Modifier
    val rimColor = if (applied) colors.primary else colors.outline
    val rim = if (glass.translucent) {
        val edge = glass.finish.edge.coerceIn(0f, 1f)
        val strength = if (applied) .60f else .24f
        BorderStroke(1.dp, Brush.linearGradient(listOf(
            lerp(base, rimColor, strength + edge * .28f),
            lerp(base, rimColor, strength),
            lerp(base, rimColor, strength * .82f),
        )))
    } else BorderStroke(1.dp, rimColor.copy(alpha = if (applied) .88f else .58f))

    OutlinedCard(
        onClick = preview,
        modifier = Modifier.fillMaxWidth().heightIn(min = 84.dp),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.outlinedCardColors(containerColor = base, contentColor = colors.onSurface),
        border = rim,
    ) {
        BoxWithConstraints(Modifier.fillMaxWidth().then(finish).padding(horizontal = 12.dp, vertical = 10.dp)) {
            val showSketch = maxWidth >= 258.dp && LocalDensity.current.fontScale <= 1.35f
            val sketch = if (maxWidth >= 340.dp) Modifier.size(64.dp, 82.dp) else Modifier.size(48.dp, 60.dp)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (showSketch) {
                    GalleryLayoutSketch(preset, artwork, video = false, modifier = sketch)
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(stringResource(galleryTitle(preset)),
                        style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text(stringResource(gallerySummary(preset)), style = MaterialTheme.typography.bodyMedium,
                        color = colors.onSurfaceVariant)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                        itemVerticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(stringResource(R.string.extension_gallery_built_in),
                            style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                        LayoutAppliedLabel(applied)
                        Text(stringResource(R.string.player_layout_preview),
                            style = MaterialTheme.typography.labelMedium, color = colors.primary)
                    }
                }
                if (showSketch) {
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null,
                        modifier = Modifier.size(20.dp), tint = colors.primary)
                }
            }
        }
    }
}

@Composable
private fun LayoutAppliedLabel(applied: Boolean) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = if (applied) Modifier.background(colors.primary, RoundedCornerShape(9.dp))
            .padding(horizontal = 8.dp, vertical = 3.dp)
        else Modifier.padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (applied && LocalDensity.current.fontScale <= 1.35f) {
            Icon(Icons.Default.Check, null, modifier = Modifier.size(13.dp), tint = colors.onPrimary)
        }
        Text(
            stringResource(if (applied) R.string.extension_gallery_applied else R.string.extension_gallery_not_applied),
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (applied) FontWeight.SemiBold else FontWeight.Normal,
            color = if (applied) colors.onPrimary else colors.onSurfaceVariant,
        )
    }
}

@Composable
private fun BuiltInLayoutPreview(
    draft: BuiltInLayoutDraft, artwork: ImageBitmap?, applied: PlayerLayoutPreset, modifier: Modifier = Modifier,
    cancel: () -> Unit, disable: () -> Unit, confirm: () -> Unit,
) {
    var video by remember { mutableStateOf(false) }
    val current = draft.isCurrent(applied)
    val selected = draft.preset == applied
    Column(
        modifier.verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        TextButton(onClick = cancel, modifier = Modifier.heightIn(min = 48.dp)) {
            Text(stringResource(R.string.extension_gallery_back))
        }
        Text(stringResource(R.string.player_layout_previewing, stringResource(galleryTitle(draft.preset))),
            Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
        Text(stringResource(gallerySummary(draft.preset)), style = MaterialTheme.typography.bodyMedium)
        Text(stringResource(R.string.extension_gallery_preview_hint),
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Column(Modifier.selectableGroup().fillMaxWidth()) {
            for (example in listOf(false, true)) {
                val label = if (example) R.string.extension_gallery_video else R.string.extension_gallery_audio
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(
                        selected = video == example, role = Role.RadioButton, onClick = { video = example },
                    ),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = video == example, onClick = null)
                    Text(stringResource(label), Modifier.weight(1f).padding(vertical = 6.dp))
                }
            }
        }
        GalleryLayoutSketch(draft.preset, artwork, video)
        when {
            !current -> Text(stringResource(R.string.extension_gallery_preview_stale),
                color = MaterialTheme.colorScheme.error)
            draft.intent != BuiltInLayoutIntent.Preview -> {
                Text(stringResource(R.string.extension_gallery_default_hint), style = MaterialTheme.typography.bodyMedium)
                Button(onClick = confirm, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text(stringResource(if (draft.intent == BuiltInLayoutIntent.Disable)
                        R.string.extension_gallery_disable else R.string.extension_gallery_restore))
                }
            }
            !selected -> Button(onClick = confirm, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Text(stringResource(R.string.player_layout_apply))
            }
            else -> {
                Text(stringResource(R.string.extension_gallery_applied), style = MaterialTheme.typography.labelLarge)
                if (applied != PlayerLayoutPreset.Default) {
                    HomeGlassAction(onClick = disable, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.extension_gallery_disable))
                    }
                }
            }
        }
    }
}

private fun galleryTitle(preset: PlayerLayoutPreset): Int = when (preset) {
    PlayerLayoutPreset.Immersive -> R.string.player_layout_immersive
    PlayerLayoutPreset.Compact -> R.string.player_layout_compact
    PlayerLayoutPreset.LyricsFirst -> R.string.player_layout_lyrics
}

private fun gallerySummary(preset: PlayerLayoutPreset): Int = when (preset) {
    PlayerLayoutPreset.Immersive -> R.string.player_layout_immersive_hint
    PlayerLayoutPreset.Compact -> R.string.player_layout_compact_hint
    PlayerLayoutPreset.LyricsFirst -> R.string.player_layout_lyrics_hint
}

/** A noninteractive miniature: keep transport, playhead and picture in the real player's order. */
@Composable
private fun GalleryLayoutSketch(
    preset: PlayerLayoutPreset, artwork: ImageBitmap?, video: Boolean,
    modifier: Modifier = Modifier.fillMaxWidth().height(164.dp),
) {
    Canvas(modifier.clip(MaterialTheme.shapes.medium)) {
        val w = size.width
        val h = size.height
        if (size.minDimension <= 0f) return@Canvas
        val unit = minOf(w, h)
        val mist = PlayerMuted.copy(alpha = .56f)
        drawRect(Brush.verticalGradient(listOf(Color(0xFF223448), PlayerInk)))

        fun cover(left: Float, top: Float, width: Float, height: Float) {
            val art = artwork ?: return
            // Use the same off-centre focal point as PlayerArtwork. Crop, never stretch.
            val scale = minOf(art.width / width, art.height / height)
            val sw = (width * scale).roundToInt().coerceIn(1, art.width)
            val sh = (height * scale).roundToInt().coerceIn(1, art.height)
            val crop = IntOffset(((art.width - sw) * .725f).roundToInt(), (art.height - sh) / 2)
            val radius = minOf(width, height) * .12f
            val clip = Path().apply {
                addRoundRect(RoundRect(left, top, left + width, top + height, CornerRadius(radius)))
            }
            clipPath(clip) {
                drawImage(art, srcOffset = crop, srcSize = IntSize(sw, sh),
                    dstOffset = IntOffset(left.roundToInt(), top.roundToInt()),
                    dstSize = IntSize(width.roundToInt().coerceAtLeast(1), height.roundToInt().coerceAtLeast(1)))
            }
        }
        fun line(x: Float, y: Float, length: Float, thickness: Float, color: Color) {
            drawRoundRect(color, Offset(x, y - thickness / 2), Size(length, thickness), CornerRadius(thickness / 2))
        }
        fun seek(x: Float, y: Float, length: Float) {
            line(x, y, length, unit * .024f, mist)
            line(x, y, length * .31f, unit * .024f, PlayerAmber)
            drawCircle(PlayerIvory, unit * .025f, Offset(x + length * .31f, y))
        }
        fun control(x: Float, y: Float, direction: Int = 0) {
            val r = unit * .09f
            val isPlay = direction == 0
            val dx = if (direction < 0) -r else r
            if (isPlay) drawCircle(PlayerAmber, r, Offset(x, y))
            val triangle = Path().apply {
                moveTo(x - dx * .33f, y - r * .52f)
                lineTo(x + dx * .52f, y)
                lineTo(x - dx * .33f, y + r * .52f)
                close()
            }
            drawPath(triangle, if (isPlay) PlayerInk else PlayerIvory)
            if (!isPlay) {
                val end = x + dx * .57f
                drawLine(PlayerIvory, Offset(end, y - r * .50f), Offset(end, y + r * .50f), r * .26f)
            }
        }
        fun transport(x: Float, y: Float) {
            control(x - unit * .24f, y, -1)
            control(x, y)
            control(x + unit * .24f, y, 1)
        }
        fun lyrics(y: Float) {
            line(.12f * w, y, .52f * w, .026f * h, mist)
            line(.12f * w, y + .087f * h, .71f * w, .048f * h, PlayerAmber)
            line(.12f * w, y + .174f * h, .43f * w, .026f * h, mist)
        }

        if (video) {
            val compact = preset == PlayerLayoutPreset.Compact
            val words = preset == PlayerLayoutPreset.LyricsFirst
            if (words) lyrics(.08f * h)
            val top = when { compact -> .30f; words -> .33f; else -> .06f }
            val bottom = if (compact) .94f else .72f
            val width = minOf(w * .88f, h * (bottom - top) * 16 / 9)
            val height = width * 9 / 16
            cover((w - width) / 2, (h * (bottom + top) - height) / 2, width, height)
            val y = h * if (compact) .16f else .85f
            control(.11f * w + unit * .04f, y)
            seek(.27f * w, y, .61f * w)
        } else if (preset == PlayerLayoutPreset.Compact) {
            // Wide previews use the two-column form. Both show the controls before the scrubber.
            val wide = w >= h * 1.8f
            val side = if (wide) h * .76f else minOf(.43f * h, .60f * w)
            val x = if (wide) w * .53f else w * .12f
            val length = w * .88f - x
            cover(if (wide) (w * .52f - side) / 2 else (w - side) / 2,
                if (wide) h * .12f else h * .068f, side, side)
            line(x, h * if (wide) .24f else .57f, length * .73f, .04f * h, PlayerIvory)
            if (wide) line(x, h * .34f, length * .46f, .022f * h, mist)
            transport(x + length / 2, h * if (wide) .56f else .74f)
            seek(x, h * if (wide) .79f else .89f, length)
        } else {
            if (preset == PlayerLayoutPreset.Immersive) {
                cover(.055f * w, .05f * h, .89f * w, .5f * h)
                line(.12f * w, .62f * h, .51f * w, .04f * h, PlayerIvory)
            } else {
                val side = .20f * unit
                cover(.12f * w, .095f * h, side, side)
                line(.12f * w + 1.25f * side, .095f * h + side / 2, .42f * w, .04f * h, PlayerIvory)
                lyrics(.38f * h)
            }
            seek(.12f * w, .713f * h, .76f * w)
            transport(.5f * w, .86f * h)
        }
    }
}
