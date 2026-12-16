package com.earhaven.rebuild

import android.os.Build
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat

internal enum class Palette(val label: Int, val seed: Color, val haze: Color, val sun: Color) {
    Pine(R.string.pine_mist, Color(0xFF54765F), Color(0xFFB6CBB9), Color(0xFFFFDDAC)),
    Tide(R.string.deep_tide, Color(0xFF356D8C), Color(0xFFACCBD8), Color(0xFFFFDFCE)),
    Amber(R.string.amber_room, Color(0xFFA56B3D), Color(0xFFE3BE97), Color(0xFFFFEBBB)),
    Iris(R.string.dusk_iris, Color(0xFF795F9D), Color(0xFFC7B5DF), Color(0xFFFFD2C5)),
    Graphite(R.string.palette_graphite, Color(0xFF59616B), Color(0xFFBBC2CC), Color(0xFFEEDCC6)),
    Coral(R.string.palette_coral, Color(0xFFAA514B), Color(0xFFEAB7AA), Color(0xFFFFE1AD)),
}

internal enum class ThemeStyle { Mist, RecordRoom, Minimal }

internal data class GlassTuning(
    val enabled: Boolean = true,
    val frost: Float = .6f,
    val highlight: Float = .45f,
)

internal data class GlassFinish(val opacity: Float, val blurDp: Float, val edge: Float)

internal fun GlassTuning.finish(style: ThemeStyle): GlassFinish {
    if (!enabled) return GlassFinish(1f, 0f, 0f)
    val density = if (frost.isFinite()) frost.coerceIn(0f, 1f) else .6f
    val light = if (highlight.isFinite()) highlight.coerceIn(0f, 1f) else .45f
    return when (style) {
        ThemeStyle.Mist -> GlassFinish(.42f + .46f * density, 22f * density, light)
        ThemeStyle.RecordRoom -> GlassFinish(.58f + .34f * density, 14f * density, light)
        ThemeStyle.Minimal -> GlassFinish(.77f + .19f * density, 0f, light * .6f)
    }
}

private val LocalStyle = compositionLocalOf { ThemeStyle.Mist }
private val LocalFinish = compositionLocalOf { GlassTuning().finish(ThemeStyle.Mist) }

@Composable
internal fun ListeningTheme(
    palette: Palette,
    style: ThemeStyle,
    glass: GlassTuning,
    moonlitCove: Boolean = false,
    editorial: Boolean = false,
    workshop: Boolean = false,
    content: @Composable () -> Unit,
) {
    val dark = isSystemInDarkTheme()
    val finish = glass.finish(style)
    val ink = lerp(palette.seed, Color.Black, .69f)
    val paper = lerp(palette.haze, Color.White, .87f)
    val base = if (dark) ink else paper
    val background = when (style) {
        ThemeStyle.Mist -> base
        ThemeStyle.RecordRoom -> lerp(base, if (dark) Color(0xFF241D1A) else Color(0xFFF5EADC), .62f)
        ThemeStyle.Minimal -> lerp(base, if (dark) Color(0xFF171819) else Color(0xFFF8F8F6), .84f)
    }
    val foreground = if (dark) paper else ink
    val surface = if (dark) lerp(background, palette.seed, .20f) else Color.White
    val primary = if (dark) lerp(palette.haze, Color.White, .27f) else lerp(palette.seed, ink, .32f)
    val accent = if (dark) lerp(background, palette.seed, .46f) else lerp(palette.haze, Color.White, .53f)
    val scheme = (if (dark) darkColorScheme() else lightColorScheme()).copy(
        background = background, onBackground = foreground,
        surface = surface, onSurface = foreground,
        surfaceTint = primary, surfaceVariant = accent,
        surfaceContainerHigh = surface, surfaceContainerHighest = accent,
        onSurfaceVariant = lerp(foreground, primary, .66f),
        primary = primary, onPrimary = if (dark) ink else Color.White,
        primaryContainer = accent, onPrimaryContainer = foreground,
        secondary = primary, onSecondary = if (dark) ink else Color.White,
        secondaryContainer = accent, onSecondaryContainer = foreground,
        outline = lerp(foreground, surface, .39f),
        outlineVariant = lerp(foreground, surface, .77f),
    )
    val radius = when (style) {
        ThemeStyle.Mist -> 28
        ThemeStyle.RecordRoom -> 16
        ThemeStyle.Minimal -> 8
    }
    val shapes = Shapes(
        medium = RoundedCornerShape((radius / 2).dp),
        large = RoundedCornerShape((radius * .72f).dp),
        extraLarge = RoundedCornerShape(radius.dp),
    )
    val wash = when (style) {
        ThemeStyle.Mist -> listOf(
            lerp(background, palette.haze, if (dark) .14f else .48f), background,
            lerp(background, palette.sun, if (dark) .06f else .28f),
        )
        ThemeStyle.RecordRoom -> listOf(
            lerp(background, palette.sun, if (dark) .05f else .30f), background,
            lerp(background, palette.seed, if (dark) .20f else .10f),
        )
        ThemeStyle.Minimal -> listOf(background, background)
    }
    val highContrast = moonlitSystemHighContrast()
    val moonlit = if (moonlitCove) MoonlitCove.colors(dark, highContrast) else null
    val appliedScheme = when {
        moonlit != null -> scheme.withMoonlitCove(moonlit)
        editorial || workshop -> listeningRoomColors(palette, style, highContrast)
        else -> scheme
    }
    if ((editorial || workshop) && moonlit == null) ListeningRoomBars()
    MaterialTheme(colorScheme = appliedScheme, shapes = shapes) {
        CompositionLocalProvider(
            LocalStyle provides style,
            LocalFinish provides if (workshop && highContrast) GlassFinish(1f, 0f, 0f) else finish,
            LocalHomeGlass provides HomeGlassStyle(glass.enabled && !highContrast && style != ThemeStyle.Minimal, finish),
            LocalContentColor provides appliedScheme.onSurface,
        ) {
            val canvas = appliedScheme.background
            val backdrop = when {
                workshop && moonlit == null && !highContrast -> workshopLight(canvas, palette, style)
                !editorial && !workshop && moonlit == null -> Brush.linearGradient(wash)
                else -> null
            }
            Box(Modifier.fillMaxSize().then(
                if (backdrop == null) Modifier.background(canvas) else Modifier.background(backdrop),
            )) {
                if (!editorial && !workshop && moonlit == null) AmbientLight(palette, style, dark, finish.blurDp)
                content()
            }
        }
    }
}

private fun workshopLight(canvas: Color, palette: Palette, style: ThemeStyle): Brush {
    val light = when (style) {
        ThemeStyle.Mist -> lerp(canvas, palette.seed, .32f)
        ThemeStyle.RecordRoom -> lerp(lerp(canvas, palette.haze, .13f), palette.seed, .19f)
        ThemeStyle.Minimal -> lerp(canvas, palette.seed, .17f)
    }
    return Brush.verticalGradient(0f to light, .66f to lerp(canvas, light, .44f), 1f to canvas)
}

// The built-in theme can still override these semantic colour pairs.
private fun listeningRoomColors(
    palette: Palette, style: ThemeStyle, highContrast: Boolean,
): androidx.compose.material3.ColorScheme {
    val ink = Color(0xFF0B111C)
    val background = when {
        highContrast -> Color.Black
        style == ThemeStyle.RecordRoom -> Color(0xFF191616)
        style == ThemeStyle.Minimal -> Color(0xFF101215)
        palette != Palette.Pine -> lerp(ink, palette.seed, .08f)
        else -> ink
    }
    val accent = when (palette) {
        Palette.Pine -> Color(0xFFFFD49A)
        Palette.Tide -> Color(0xFFA5DBEE)
        Palette.Amber -> Color(0xFFFFBF78)
        Palette.Iris -> Color(0xFFDABDF7)
        Palette.Graphite -> Color(0xFFD3DCE5)
        Palette.Coral -> Color(0xFFFFB5A8)
    }
    val ivory = if (highContrast) Color.White else Color(0xFFF7ECDD)
    val surface = if (highContrast) Color.Black else Color(0xFF172231)
    val panel = Color(0xFF2A3442)
    return darkColorScheme(
        background = background, onBackground = ivory,
        surface = surface, onSurface = ivory, surfaceTint = accent,
        surfaceVariant = panel, onSurfaceVariant = if (highContrast) ivory else Color(0xFFC0C6CE),
        surfaceContainerLowest = background, surfaceContainerLow = surface, surfaceContainer = surface,
        surfaceContainerHigh = surface, surfaceContainerHighest = panel,
        primary = accent, onPrimary = ink, primaryContainer = panel, onPrimaryContainer = ivory,
        secondary = accent, onSecondary = ink, secondaryContainer = panel, onSecondaryContainer = ivory,
        outline = if (highContrast) ivory else Color(0xFF9AA6B7), outlineVariant = Color(0xFF465464),
        inverseSurface = ivory, inverseOnSurface = ink, inversePrimary = ink,
    )
}

@Composable
private fun ListeningRoomBars() {
    val window = LocalActivity.current?.window
    val view = LocalView.current
    DisposableEffect(window, view) {
        val bars = window?.let { WindowCompat.getInsetsController(it, view) }
        val status = bars?.isAppearanceLightStatusBars ?: false
        val nav = bars?.isAppearanceLightNavigationBars ?: false
        bars?.isAppearanceLightStatusBars = false
        bars?.isAppearanceLightNavigationBars = false
        onDispose {
            bars?.isAppearanceLightStatusBars = status
            bars?.isAppearanceLightNavigationBars = nav
        }
    }
}

// Only small, noninteractive background lights are blurred. Text, covers and controls stay sharp.
// On Android 10–11 the same lights use a soft radial falloff with no RenderEffect.
@Composable
private fun BoxScope.AmbientLight(palette: Palette, style: ThemeStyle, dark: Boolean, blurDp: Float) {
    if (style == ThemeStyle.Minimal) return
    val light = if (Build.VERSION.SDK_INT >= 31 && blurDp > 0f) {
        Modifier.blur(blurDp.dp, BlurredEdgeTreatment.Unbounded)
    } else Modifier
    Canvas(Modifier.align(Alignment.TopEnd).size(220.dp).then(light)) {
        if (size.minDimension <= 0f) return@Canvas
        val sun = palette.sun.copy(alpha = if (dark) .13f else .56f)
        val fade = Brush.radialGradient(listOf(sun, sun.copy(alpha = 0f)), center, size.minDimension * .5f)
        drawCircle(fade)
    }
    if (style == ThemeStyle.Mist) {
        Canvas(Modifier.align(Alignment.BottomStart).size(196.dp).then(light)) {
            if (size.minDimension <= 0f) return@Canvas
            val tint = palette.seed.copy(alpha = if (dark) .25f else .21f)
            drawCircle(Brush.radialGradient(listOf(tint, tint.copy(alpha = 0f)), center, size.minDimension * .5f))
        }
    } else {
        Canvas(Modifier.matchParentSize()) {
            val origin = Offset(size.width * 1.04f, size.height * .27f)
            repeat(18) { index ->
                drawCircle(
                    palette.seed.copy(alpha = if (dark) .23f else .10f),
                    radius = size.minDimension * (.32f + .025f * index),
                    center = origin,
                    style = Stroke(width = 1.dp.toPx()),
                )
            }
        }
    }
}

@Composable
internal fun Panel(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val finish = LocalFinish.current
    val line = colors.onSurface.copy(alpha = .085f)
    val gleam = Color.White.copy(alpha = finish.edge * if (isSystemInDarkTheme()) .65f else .96f)
    val rim = if (finish.edge == 0f) BorderStroke(1.dp, line) else BorderStroke(
        (1f + finish.edge * .65f).dp,
        Brush.linearGradient(listOf(gleam, line, gleam.copy(alpha = gleam.alpha * .54f))),
    )
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.extraLarge,
        color = colors.surface.copy(alpha = finish.opacity),
        contentColor = colors.onSurface,
        border = rim,
        content = content,
    )
}

/**
 * A settings specimen, not a control. The pane uses the same finish as the UI
 * so adjusting frost or edge changes the glass, not just the slider readouts.
 */
@Composable
internal fun GlassFinishSample(modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val shade = lerp(colors.background, colors.primary, .08f)
    val light = lerp(colors.surface, colors.primary, .84f)
    val water = lerp(colors.surface, colors.primary, .31f)
    Box(
        modifier.fillMaxWidth().height(64.dp).clip(MaterialTheme.shapes.large)
            .background(shade).clearAndSetSemantics {},
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.matchParentSize()) {
            if (size.minDimension <= 0f) return@Canvas
            val w = size.width
            val h = size.height
            val ribbon = Path().apply {
                moveTo(0f, .82f * h)
                cubicTo(.20f * w, .97f * h, .23f * w, .08f * h, .48f * w, .42f * h)
                cubicTo(.67f * w, .73f * h, .79f * w, .52f * h, w, .16f * h)
                lineTo(w, h)
                lineTo(0f, h)
                close()
            }
            drawPath(ribbon, Brush.linearGradient(listOf(water, light, water)))
        }
        Panel(Modifier.fillMaxWidth(.68f).height(38.dp)) {}
    }
}

@Composable
internal fun Landscape(palette: Palette, modifier: Modifier) {
    StylePreview(LocalStyle.current, palette, modifier)
}

@Composable
internal fun StylePreview(style: ThemeStyle, palette: Palette, modifier: Modifier) {
    val shape = when (style) {
        ThemeStyle.Mist -> RoundedCornerShape(percent = 10)
        ThemeStyle.RecordRoom -> CircleShape
        ThemeStyle.Minimal -> RoundedCornerShape(percent = 2)
    }
    Canvas(modifier.clip(shape)) {
        if (size.minDimension <= 0f) return@Canvas
        when (style) {
            ThemeStyle.Mist -> inlet(palette)
            ThemeStyle.RecordRoom -> record(palette)
            ThemeStyle.Minimal -> horizon(palette)
        }
    }
}

private fun DrawScope.record(palette: Palette) {
    val radius = size.minDimension * .5f
    val vinyl = lerp(palette.seed, Color.Black, .72f)
    val gleam = lerp(vinyl, palette.haze, .32f)
    drawCircle(Brush.sweepGradient(listOf(vinyl, gleam, vinyl, vinyl, gleam, vinyl, vinyl), center))
    repeat(34) { i ->
        drawCircle(
            palette.haze.copy(alpha = if (i % 7 == 0) .29f else .115f),
            radius = radius * (.39f + i * .017f),
            style = Stroke(width = radius * .004f),
        )
    }
    drawCircle(palette.sun, radius * .35f)
    drawCircle(palette.seed, radius * .29f, style = Stroke(width = radius * .009f))
    drawCircle(palette.seed, radius * .115f)
    drawCircle(vinyl, radius * .046f)
}

private fun DrawScope.horizon(palette: Palette) {
    val w = size.width
    val h = size.height
    val paper = lerp(palette.haze, Color.White, .42f)
    drawRect(paper)
    drawCircle(palette.sun, size.minDimension * .245f, Offset(.62f * w, .42f * h))
    val bluff = Path().apply {
        moveTo(0f, h * .43f)
        lineTo(w * .72f, h * .66f)
        lineTo(0f, h * .66f)
        close()
    }
    drawPath(bluff, palette.seed)
    drawRect(lerp(palette.seed, Color.Black, .46f), topLeft = Offset(0f, .67f * h))
    drawLine(palette.sun, Offset(.47f * w, .705f * h), Offset(.77f * w, .705f * h), .01f * h)
}

// Original vector cover: dusk above an inlet, with three ridgelines and a tapering reflection.
private fun DrawScope.inlet(palette: Palette) {
    val w = size.width
    val h = size.height
    val deep = lerp(palette.seed, Color.Black, .52f)
    val horizon = lerp(palette.sun, Color.White, .48f)
    drawRect(Brush.verticalGradient(listOf(palette.haze, horizon, palette.seed), endY = h * 1.18f))
    val center = Offset(w * .645f, h * .355f)
    drawCircle(Brush.radialGradient(listOf(palette.sun, Color.Transparent), center, w * .36f),
        radius = w * .36f, center = center)
    drawCircle(lerp(palette.sun, Color.White, .64f), w * .105f, center)

    fun ridge(y: Float, high: Float, low: Float, tint: Color) {
        val path = Path().apply {
            moveTo(0f, h * y)
            cubicTo(w * .21f, h * high, w * .37f, h * low, w * .53f, h * (y + .035f))
            cubicTo(w * .69f, h * high, w * .82f, h * (low - .12f), w, h * (y - .085f))
            lineTo(w, h)
            lineTo(0f, h)
            close()
        }
        drawPath(path, tint)
    }
    ridge(.47f, .24f, .62f, lerp(palette.seed, horizon, .54f))
    ridge(.54f, .44f, .75f, lerp(palette.seed, horizon, .28f))
    ridge(.62f, .46f, .82f, palette.seed)
    drawRect(
        brush = Brush.verticalGradient(listOf(palette.haze, deep), startY = h * .69f, endY = h * 1.2f),
        topLeft = Offset(0f, h * .69f),
    )
    repeat(12) { i ->
        val y = h * (.705f + i * .018f)
        val dx = w * (.017f + ((i * 7) % 5) * .008f)
        val x = center.x + w * ((i % 3) - 1) * .012f
        drawLine(horizon.copy(alpha = .68f - i * .045f), Offset(x - dx, y), Offset(x + dx, y),
            strokeWidth = h * .004f)
    }
    val bank = Path().apply {
        moveTo(0f, h * .57f)
        quadraticTo(w * .12f, h * .75f, w * .54f, h * .82f)
        quadraticTo(w * .20f, h * .85f, 0f, h * .98f)
        close()
    }
    drawPath(bank, deep)
    repeat(8) { i ->
        val x = w * (.02f + .036f * i)
        val base = h * (.68f + .013f * i)
        val height = h * (.23f - .019f * i + .015f * (i % 3))
        val pine = Path().apply {
            moveTo(x, base - height)
            lineTo(x + .21f * height, base)
            lineTo(x - .21f * height, base)
            close()
        }
        drawPath(pine, deep)
    }
}
