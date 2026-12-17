package com.earhaven.rebuild

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

@Composable
internal fun BuiltInExtensionsSetting(layout: PlayerLayoutPreference, theme: MoonlitCovePreference) {
    var open by remember { mutableStateOf(false) }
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
            GalleryLayoutSketch(applied, video = false, modifier = Modifier.size(width = 48.dp, height = 58.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(stringResource(galleryTitle(applied)), style = MaterialTheme.typography.labelLarge,
                    color = colors.primary)
                Text(stringResource(R.string.extension_gallery_entry_hint),
                    style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
            }
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null,
                modifier = Modifier.size(20.dp), tint = colors.onSurfaceVariant)
        }
        HorizontalDivider(color = colors.onSurface.copy(alpha = .16f))
    }
    if (open) BuiltInExtensionGallery(layout, theme, close = { open = false })
}

@Composable
private fun BuiltInExtensionGallery(
    layout: PlayerLayoutPreference, theme: MoonlitCovePreference, close: () -> Unit,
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
                            fontFamily = if (browsing) FontFamily.Serif else null,
                            fontWeight = if (browsing) FontWeight.SemiBold else null,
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
                                BuiltInLayoutCard(preset, applied = preset == applied) {
                                    draft = BuiltInLayoutDraft.preview(preset, applied)
                                }
                            }
                            if (applied != PlayerLayoutPreset.Default) {
                                OutlinedButton(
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
private fun BuiltInLayoutCard(preset: PlayerLayoutPreset, applied: Boolean, preview: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val glass = LocalHomeGlass.current
    // Keep text on a solid reading surface. Only a shallow tint and the rim
    // respond to the glass controls; no translucent layers over the text.
    val tint = if (!glass.translucent) 0f else {
        val frost = glass.finish.opacity.coerceIn(0f, 1f)
        if (applied) .17f - .08f * frost else .083f - .05f * frost
    }
    val base = lerp(colors.surface, colors.primary, tint)
    val rimColor = if (applied) colors.primary else colors.outline
    val rim = if (glass.translucent) {
        val edge = glass.finish.edge.coerceIn(0f, 1f)
        val strength = if (applied) .43f else .24f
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
        BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp)) {
            val showSketch = maxWidth >= 258.dp && LocalDensity.current.fontScale <= 1.35f
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (showSketch) {
                    GalleryLayoutSketch(preset, video = false, modifier = Modifier.size(width = 48.dp, height = 60.dp))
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
                        LayoutAppliedLabel(applied, base)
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
private fun LayoutAppliedLabel(applied: Boolean, base: Color) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = if (applied) Modifier.clip(CircleShape)
            .background(lerp(base, colors.primary, .17f)).padding(horizontal = 7.dp, vertical = 2.dp)
        else Modifier.padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (applied && LocalDensity.current.fontScale <= 1.35f) {
            Icon(Icons.Default.Check, null, modifier = Modifier.size(13.dp), tint = colors.onSurface)
        }
        Text(
            stringResource(if (applied) R.string.extension_gallery_applied else R.string.extension_gallery_not_applied),
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (applied) FontWeight.SemiBold else FontWeight.Normal,
            color = if (applied) colors.onSurface else colors.onSurfaceVariant,
        )
    }
}

@Composable
private fun BuiltInLayoutPreview(
    draft: BuiltInLayoutDraft, applied: PlayerLayoutPreset, modifier: Modifier = Modifier,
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
        GalleryLayoutSketch(draft.preset, video)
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
                    OutlinedButton(onClick = disable, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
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

@Composable
private fun GalleryLayoutSketch(
    preset: PlayerLayoutPreset, video: Boolean, modifier: Modifier = Modifier.fillMaxWidth().height(164.dp),
) {
    val scheme = MaterialTheme.colorScheme
    val shell = scheme.surfaceVariant
    val ink = scheme.onSurfaceVariant
    val accent = scheme.primary
    val glow = scheme.primaryContainer
    // Decorative, intentionally not a live player: no artwork lookup, media view or gestures.
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        fun slab(x: Float, y: Float, width: Float, height: Float, opacity: Float) {
            drawRoundRect(ink.copy(alpha = opacity), Offset(w * x, h * y), Size(w * width, h * height),
                CornerRadius(h * .025f))
        }
        fun specimen(x: Float, y: Float, width: Float, height: Float) {
            val available = w * width
            val frameHeight = h * height
            val frameWidth = if (video) minOf(available, frameHeight * (16f / 9f)) else available
            val left = w * x + (available - frameWidth) / 2f
            drawRoundRect(Brush.linearGradient(listOf(accent, glow),
                start = Offset(left, h * y), end = Offset(left + frameWidth, h * (y + height))),
                Offset(left, h * y), Size(frameWidth, frameHeight), CornerRadius(h * .04f))
            drawCircle(glow, minOf(frameWidth, frameHeight) * .14f,
                Offset(left + frameWidth * .67f, h * (y + height * .37f)))
        }
        fun controls(y: Float) {
            slab(.12f, y, .76f, .022f, .6f)
            for (index in 0..2) drawCircle(
                if (index == 1) accent else ink.copy(alpha = .62f),
                h * (if (index == 1) .057f else .04f),
                Offset(w * (.36f + index * .14f), h * (y + .11f)),
            )
        }
        drawRoundRect(shell, cornerRadius = CornerRadius(h * .09f))
        when (preset) {
            PlayerLayoutPreset.Immersive -> {
                specimen(.08f, .08f, .84f, .54f)
                slab(.12f, .67f, .40f, .035f, .72f)
                controls(.76f)
            }
            PlayerLayoutPreset.Compact -> {
                if (video) {
                    controls(.12f)
                    specimen(.08f, .36f, .84f, .52f)
                } else {
                    specimen(.08f, .13f, .19f, .26f)
                    slab(.31f, .19f, .52f, .04f, .72f)
                    slab(.31f, .29f, .31f, .025f, .52f)
                    controls(.53f)
                }
            }
            PlayerLayoutPreset.LyricsFirst -> {
                slab(.12f, .14f, .55f, .05f, .76f)
                slab(.12f, .24f, .70f, .036f, .65f)
                slab(.12f, .33f, .43f, .028f, .50f)
                if (video) specimen(.08f, .42f, .84f, .28f)
                else specimen(.12f, .42f, .22f, .22f)
                controls(.76f)
            }
        }
    }
}
