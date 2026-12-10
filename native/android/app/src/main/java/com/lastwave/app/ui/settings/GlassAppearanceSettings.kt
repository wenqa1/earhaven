package com.lastwave.app.ui.settings

import android.os.Build
import androidx.annotation.StringRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.QueueMusic
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.kyant.backdrop.backdrops.LayerBackdrop
import com.lastwave.app.R
import com.lastwave.app.data.local.GlassParams
import com.lastwave.app.data.local.GlassPreset
import com.lastwave.app.ui.theme.LocalIsDarkTheme
import com.lastwave.app.ui.theme.drawInteractiveGlass
import com.lastwave.app.ui.theme.isDeviceGlassCapable
import com.lastwave.app.ui.theme.isLiquidGlassBackdropSupported
import com.lastwave.app.ui.theme.liquidGlassSource
import com.lastwave.app.ui.theme.rememberGlassInteraction
import com.lastwave.app.ui.theme.rememberLayerBackdrop
import java.text.NumberFormat
import java.util.Locale
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.debounce

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun GlassAppearanceSettings(
    enabled: Boolean,
    preset: GlassPreset,
    params: GlassParams,
    savedCustom: GlassParams?,
    onSelectPreset: (GlassPreset) -> Unit,
    onSetCustomParams: (GlassParams) -> Unit,
    onReset: () -> Unit,
) {
    val deviceSupported = isDeviceGlassCapable()
    val editable = deviceSupported && enabled
    val lensSupported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
    var showAdvanced by rememberSaveable { mutableStateOf(false) }

    Card(
        shape = CardOuterShape,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                stringResource(R.string.settings_glass_preview),
                modifier = Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleMedium,
            )
            GlassPreview(params, showGlass = editable, height = 144.dp)
            val status = when {
                !deviceSupported -> R.string.settings_glass_preview_unsupported
                !enabled -> R.string.settings_glass_preview_disabled
                !lensSupported -> R.string.settings_glass_preview_blur_only
                else -> null
            }
            if (status != null) {
                Text(
                    stringResource(status),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (option in GlassPreset.entries) {
                    val label = when (option) {
                        GlassPreset.HEADER -> continue
                        GlassPreset.CLEAR -> R.string.settings_glass_preset_clear
                        GlassPreset.BALANCED -> R.string.settings_glass_preset_balanced
                        GlassPreset.FROSTED -> R.string.settings_glass_preset_frosted
                        GlassPreset.CUSTOM -> R.string.settings_glass_preset_custom
                    }
                    FilterChip(
                        selected = preset == option,
                        onClick = {
                            if (option == GlassPreset.CUSTOM) {
                                if (savedCustom != null && preset != option) onSelectPreset(option)
                                showAdvanced = true
                            } else if (option != preset) {
                                onSelectPreset(option)
                            }
                        },
                        label = { Text(stringResource(label)) },
                        enabled = editable,
                    )
                }
            }
            TextButton(onClick = onReset, enabled = editable, modifier = Modifier.align(Alignment.End)) {
                Text(stringResource(R.string.settings_glass_reset))
            }
        }
    }
    if (showAdvanced && editable) {
        GlassTuningSheet(
            params = savedCustom ?: params,
            lensSupported = lensSupported,
            onSubmit = onSetCustomParams,
            onDismiss = { showAdvanced = false },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class, FlowPreview::class)
@Composable
private fun GlassTuningSheet(
    params: GlassParams,
    lensSupported: Boolean,
    onSubmit: (GlassParams) -> Unit,
    onDismiss: () -> Unit,
) {
    // Keep the drag local. An echo from DataStore can arrive during the next drag.
    var draft by remember { mutableStateOf(params) }
    var submitted by remember { mutableStateOf(params) }
    val currentOnSubmit by rememberUpdatedState(onSubmit)
    fun submitDraft() {
        if (draft != submitted) {
            submitted = draft
            currentOnSubmit(draft)
        }
    }
    LaunchedEffect(Unit) {
        snapshotFlow { draft }.debounce(300).collect { candidate ->
            if (candidate == draft) submitDraft()
        }
    }
    val dismiss = {
        submitDraft()
        onDismiss()
    }
    ModalBottomSheet(
        onDismissRequest = dismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        BoxWithConstraints(Modifier.fillMaxHeight(0.92f).fillMaxWidth()) {
            val compact = maxHeight < 420.dp
            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        stringResource(R.string.settings_glass_advanced),
                        modifier = Modifier.weight(1f).semantics { heading() },
                        style = MaterialTheme.typography.titleLarge,
                    )
                    IconButton(onClick = dismiss) {
                        Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.common_close))
                    }
                }
                GlassPreview(draft, showGlass = true, height = if (compact) 94.dp else 144.dp)
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    contentPadding = PaddingValues(top = 12.dp, bottom = 12.dp),
                ) {
                    items(glassSliders, key = { it.label }) { slider ->
                        GlassSlider(
                            slider = slider,
                            value = slider.read(draft),
                            enabled = !slider.requiresLens || lensSupported,
                            onValueChange = { draft = slider.update(draft, it) },
                        )
                    }
                    item {
                        GlassSwitch(
                            label = R.string.settings_glass_color_dispersion,
                            checked = draft.chromaticAberration,
                            enabled = lensSupported,
                            onCheckedChange = { draft = draft.copy(chromaticAberration = it) },
                        )
                    }
                    item {
                        GlassSwitch(
                            label = R.string.settings_glass_depth,
                            checked = draft.depthEffect,
                            enabled = lensSupported,
                            onCheckedChange = { draft = draft.copy(depthEffect = it) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun GlassPreview(params: GlassParams, showGlass: Boolean, height: Dp) {
    val backdrop = if (showGlass && isLiquidGlassBackdropSupported()) rememberLayerBackdrop() else null
    val isDark = LocalIsDarkTheme.current
    val compact = height < 120.dp
    val foreground = if (isDark) Color(0xFFEAF5F2) else Color(0xFF183432)
    val gradient = if (isDark) listOf(Color(0xFF16292F), Color(0xFF2B5658))
        else listOf(Color(0xFFDFEDE7), Color(0xFF8BB5AB))
    val previewLabel = stringResource(R.string.settings_glass_preview)

    Box(
        Modifier.fillMaxWidth().height(height).clip(RoundedCornerShape(20.dp))
            .clearAndSetSemantics { contentDescription = previewLabel },
    ) {
        Box(Modifier.matchParentSize().liquidGlassSource(backdrop).background(Brush.horizontalGradient(gradient))) {
            Canvas(Modifier.matchParentSize()) {
                drawCircle(Color(0xFFD69C76), size.height * 0.46f, Offset(size.width * 0.79f, size.height * 0.32f))
                drawCircle(Color(0xFF4F968C), size.height * 0.38f, Offset(size.width * 0.58f, size.height * 0.83f))
                drawCircle(Color(0xFFADD2BD), size.height * 0.23f, Offset(size.width * 0.9f, size.height * 0.86f))
            }
            Row(
                Modifier.align(Alignment.TopStart).padding(if (compact) 8.dp else 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                AsyncImage(
                    model = R.drawable.podcast_hero_fallback,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.size(if (compact) 40.dp else 58.dp).clip(RoundedCornerShape(12.dp)),
                )
                Column {
                    Text(
                        stringResource(R.string.app_name),
                        color = foreground,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (!compact) {
                        Text(
                            stringResource(R.string.settings_glass_preview_scene),
                            color = foreground,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
        val sampleSize = if (compact) 36.dp else 44.dp
        Row(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(if (compact) 8.dp else 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val glyph = if (backdrop == null) MaterialTheme.colorScheme.onSurface else foreground
            GlassPreviewPiece(backdrop, RoundedCornerShape(50), params, Modifier.weight(1f).height(sampleSize)) {
                Canvas(Modifier.size(width = 64.dp, height = 16.dp)) {
                    val middle = size.height / 2f
                    val gap = size.width / (previewWaveform.size + 1)
                    previewWaveform.forEachIndexed { index, amplitude ->
                        val x = gap * (index + 1)
                        drawLine(
                            glyph, Offset(x, middle - middle * amplitude), Offset(x, middle + middle * amplitude),
                            strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round,
                        )
                    }
                }
            }
            GlassPreviewPiece(backdrop, CircleShape, params, Modifier.size(sampleSize)) {
                Icon(Icons.Filled.PlayArrow, contentDescription = null, tint = glyph)
            }
            GlassPreviewPiece(backdrop, RoundedCornerShape(12.dp), params, Modifier.size(sampleSize)) {
                Icon(Icons.Filled.QueueMusic, contentDescription = null, tint = glyph)
            }
        }
    }
}

private val previewWaveform = listOf(0.22f, 0.44f, 0.76f, 0.51f, 1f, 0.62f, 0.43f, 0.24f)

@Composable
private fun GlassPreviewPiece(
    backdrop: LayerBackdrop?,
    shape: Shape,
    params: GlassParams,
    modifier: Modifier,
    content: @Composable () -> Unit,
) {
    val surface = if (backdrop != null) {
        Modifier.drawInteractiveGlass(
            isDark = LocalIsDarkTheme.current,
            backdrop = backdrop,
            luminanceAnimation = 0.5f,
            shape = shape,
            interaction = rememberGlassInteraction(),
            params = params,
        )
    } else {
        Modifier.background(MaterialTheme.colorScheme.surfaceContainerHighest, shape)
    }
    Box(modifier.then(surface), contentAlignment = Alignment.Center) { content() }
}

private data class GlassSliderSpec(
    @StringRes val label: Int,
    val range: ClosedFloatingPointRange<Float>,
    val read: (GlassParams) -> Float,
    val update: GlassParams.(Float) -> GlassParams,
    val dimension: Boolean = false,
    val requiresLens: Boolean = false,
)

private val glassSliders = listOf(
    GlassSliderSpec(R.string.settings_glass_blur, 0f..40f, GlassParams::blurDp, { copy(blurDp = it) }, dimension = true),
    GlassSliderSpec(R.string.settings_glass_refraction_height, 0f..0.5f, GlassParams::refractionHeight, { copy(refractionHeight = it) }, requiresLens = true),
    GlassSliderSpec(R.string.settings_glass_refraction_amount, 0f..1f, GlassParams::refractionAmount, { copy(refractionAmount = it) }, requiresLens = true),
    GlassSliderSpec(R.string.settings_glass_saturation, 0.5f..2f, GlassParams::saturation, { copy(saturation = it) }),
    GlassSliderSpec(R.string.settings_glass_brightness, -0.5f..0.5f, GlassParams::brightness, { copy(brightness = it) }),
    GlassSliderSpec(R.string.settings_glass_scrim, 0f..0.8f, GlassParams::scrimAlpha, { copy(scrimAlpha = it) }),
    GlassSliderSpec(R.string.settings_glass_highlight, 0f..3f, GlassParams::highlightWidthDp, { copy(highlightWidthDp = it) }, dimension = true),
    GlassSliderSpec(R.string.settings_glass_shadow, 0f..48f, GlassParams::shadowRadiusDp, { copy(shadowRadiusDp = it) }, dimension = true),
    GlassSliderSpec(R.string.settings_glass_shadow_alpha, 0f..0.5f, GlassParams::shadowAlpha, { copy(shadowAlpha = it) }),
    GlassSliderSpec(R.string.settings_glass_inner_shadow, 0f..24f, GlassParams::innerShadowRadiusDp, { copy(innerShadowRadiusDp = it) }, dimension = true),
    GlassSliderSpec(R.string.settings_glass_inner_shadow_alpha, 0f..0.5f, GlassParams::innerShadowAlpha, { copy(innerShadowAlpha = it) }),
    GlassSliderSpec(R.string.settings_glass_press_scale, 1f..1.3f, GlassParams::pressScale, { copy(pressScale = it) }),
)

@Composable
private fun GlassSlider(
    slider: GlassSliderSpec,
    value: Float,
    enabled: Boolean,
    onValueChange: (Float) -> Unit,
) {
    val label = stringResource(slider.label)
    val locale = LocalConfiguration.current.locales[0] ?: Locale.ENGLISH
    val format = remember(locale, slider.dimension) {
        val display = if (slider.dimension) NumberFormat.getNumberInstance(locale) else NumberFormat.getPercentInstance(locale)
        display.apply { maximumFractionDigits = if (slider.dimension) 1 else 0 }
    }
    val valueLabel = format.format(value.toDouble())
    Column(Modifier.padding(top = 4.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(label, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            Text(
                if (slider.dimension) stringResource(R.string.settings_glass_dp_value, valueLabel) else valueLabel,
                modifier = Modifier.widthIn(min = 62.dp).padding(start = 8.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                textAlign = TextAlign.End,
            )
        }
        Slider(
            value = value,
            onValueChange = onValueChange,
            valueRange = slider.range,
            enabled = enabled,
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = label },
        )
    }
}

@Composable
private fun GlassSwitch(
    @StringRes label: Int,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = onCheckedChange)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(stringResource(label), modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Switch(checked = checked, enabled = enabled, onCheckedChange = null)
    }
}
