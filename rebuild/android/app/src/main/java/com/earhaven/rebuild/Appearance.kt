package com.earhaven.rebuild

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.dp

internal enum class Palette(val label: Int, val seed: Color, val haze: Color, val sun: Color) {
    Pine(R.string.pine_mist, Color(0xFF54765F), Color(0xFFB6CBB9), Color(0xFFFFDDAC)),
    Tide(R.string.deep_tide, Color(0xFF356D8C), Color(0xFFACCBD8), Color(0xFFFFDFCE)),
    Amber(R.string.amber_room, Color(0xFFA56B3D), Color(0xFFE3BE97), Color(0xFFFFEBBB)),
    Iris(R.string.dusk_iris, Color(0xFF795F9D), Color(0xFFC7B5DF), Color(0xFFFFD2C5)),
}

private val LocalGlass = staticCompositionLocalOf { true }

@Composable
internal fun ListeningTheme(palette: Palette, glass: Boolean, content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val ink = lerp(palette.seed, Color.Black, .70f)
    val paper = lerp(palette.haze, Color.White, .86f)
    val scheme = if (dark) {
        darkColorScheme(
            background = ink, onBackground = paper,
            surface = lerp(ink, palette.seed, .22f), onSurface = paper,
            primary = palette.haze, onPrimary = ink,
            onSurfaceVariant = lerp(palette.haze, Color.White, .22f),
            secondaryContainer = lerp(ink, palette.seed, .52f),
            onSecondaryContainer = paper,
        )
    } else {
        lightColorScheme(
            background = paper, onBackground = ink,
            surface = Color.White, onSurface = ink,
            primary = lerp(palette.seed, ink, .19f), onPrimary = Color.White,
            onSurfaceVariant = lerp(ink, palette.seed, .50f),
            secondaryContainer = lerp(palette.haze, Color.White, .46f),
            onSecondaryContainer = ink,
        )
    }
    val top = lerp(scheme.background, palette.haze, if (dark) .12f else .46f)
    val bottom = lerp(scheme.background, palette.sun, if (dark) .04f else .20f)
    MaterialTheme(colorScheme = scheme) {
        CompositionLocalProvider(LocalGlass provides glass) {
            Box(
                Modifier.fillMaxSize().background(
                    Brush.linearGradient(listOf(top, scheme.background, bottom)),
                ),
            ) { content() }
        }
    }
}

@Composable
internal fun Panel(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(26.dp),
        color = colors.surface.copy(alpha = if (LocalGlass.current) .68f else 1f),
        contentColor = colors.onSurface,
        border = BorderStroke(1.dp, Color.White.copy(alpha = if (isSystemInDarkTheme()) .13f else .77f)),
        content = content,
    )
}

// Original vector cover: dusk above an inlet, with three ridgelines and a tapering reflection.
@Composable
internal fun Landscape(palette: Palette, modifier: Modifier) {
    Canvas(modifier.clip(RoundedCornerShape(24.dp))) {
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
}
