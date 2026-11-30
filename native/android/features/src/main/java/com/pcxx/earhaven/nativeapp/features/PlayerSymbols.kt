package com.pcxx.earhaven.nativeapp.features

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.unit.dp

internal enum class PlayerSymbol { Play, Pause, Queue, More, Import, Close, Back, Previous, Next, Home, Library, Search, SleepTimer }

@Composable
internal fun PlayerGlyph(symbol: PlayerSymbol, color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier.size(24.dp)) {
        val unit = size.minDimension / 24f
        fun line(x1: Float, y1: Float, x2: Float, y2: Float) {
            drawLine(color, Offset(x1 * unit, y1 * unit), Offset(x2 * unit, y2 * unit), 1.8f * unit, StrokeCap.Round)
        }
        fun triangle(left: Float, tip: Float) {
            drawPath(
                Path().apply {
                    moveTo(left * unit, 5f * unit)
                    lineTo(tip * unit, 12f * unit)
                    lineTo(left * unit, 19f * unit)
                    close()
                },
                color,
            )
        }
        when (symbol) {
            PlayerSymbol.Play -> triangle(7f, 19f)
            PlayerSymbol.Pause -> {
                drawRect(color, Offset(6f * unit, 5f * unit), androidx.compose.ui.geometry.Size(4f * unit, 14f * unit))
                drawRect(color, Offset(14f * unit, 5f * unit), androidx.compose.ui.geometry.Size(4f * unit, 14f * unit))
            }
            PlayerSymbol.Queue -> {
                for (y in listOf(6f, 12f, 18f)) {
                    line(4f, y, 5f, y)
                    line(9f, y, 21f, y)
                }
            }
            PlayerSymbol.More -> {
                for (x in listOf(5f, 12f, 19f)) {
                    drawCircle(color, radius = 1.45f * unit, center = Offset(x * unit, 12f * unit))
                }
            }
            PlayerSymbol.Import -> {
                line(12f, 3f, 12f, 15f)
                line(7f, 10f, 12f, 15f)
                line(17f, 10f, 12f, 15f)
                line(4f, 16f, 4f, 21f)
                line(4f, 21f, 20f, 21f)
                line(20f, 21f, 20f, 16f)
            }
            PlayerSymbol.Close -> {
                line(6f, 6f, 18f, 18f)
                line(6f, 18f, 18f, 6f)
            }
            PlayerSymbol.Back -> {
                line(6f, 9f, 12f, 15f)
                line(12f, 15f, 18f, 9f)
            }
            PlayerSymbol.Previous -> {
                line(5f, 5f, 5f, 19f)
                triangle(19f, 7f)
            }
            PlayerSymbol.Next -> {
                triangle(5f, 17f)
                line(19f, 5f, 19f, 19f)
            }
            PlayerSymbol.Home -> {
                line(3f, 11f, 12f, 4f)
                line(12f, 4f, 21f, 11f)
                line(6f, 10f, 6f, 20f)
                line(18f, 10f, 18f, 20f)
                line(6f, 20f, 18f, 20f)
                line(10f, 20f, 10f, 14f)
                line(10f, 14f, 14f, 14f)
                line(14f, 14f, 14f, 20f)
            }
            PlayerSymbol.Library -> {
                for (left in listOf(4f, 10f, 16f)) {
                    drawRoundRect(
                        color = color,
                        topLeft = Offset(left * unit, 5f * unit),
                        size = androidx.compose.ui.geometry.Size(5f * unit, 14f * unit),
                        cornerRadius = CornerRadius(1.4f * unit),
                        style = androidx.compose.ui.graphics.drawscope.Stroke(1.8f * unit),
                    )
                }
            }
            PlayerSymbol.Search -> {
                drawCircle(color = color, radius = 6f * unit, center = Offset(10f * unit, 10f * unit), style = androidx.compose.ui.graphics.drawscope.Stroke(1.8f * unit))
                line(14f, 14f, 20f, 20f)
            }
            PlayerSymbol.SleepTimer -> {
                drawCircle(color = color, radius = 8f * unit, style = androidx.compose.ui.graphics.drawscope.Stroke(1.8f * unit))
                line(12f, 7f, 12f, 12f)
                line(12f, 12f, 16f, 12f)
            }
        }
    }
}
