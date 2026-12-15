package com.earhaven.rebuild

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.dp

/** App-owned highlights approximate glass without blurring text or intercepting actions. */
internal data class HomeGlassStyle(val translucent: Boolean, val finish: GlassFinish)

internal val LocalHomeGlass = compositionLocalOf {
    HomeGlassStyle(translucent = false, finish = GlassFinish(1f, 0f, 0f))
}

private enum class HomeGlassStrength { Quiet, Selected, Primary }

@Composable
private fun Modifier.homeGlassChrome(strength: HomeGlassStrength): Modifier {
    val scheme = MaterialTheme.colorScheme
    val shape = MaterialTheme.shapes.extraLarge
    val glass = LocalHomeGlass.current
    val selected = strength != HomeGlassStrength.Quiet
    val tint = if (strength == HomeGlassStrength.Primary) .14f else if (selected) .10f else .025f
    val base = lerp(scheme.surface, scheme.primary, tint)
    if (!glass.translucent) {
        val solid = if (selected) scheme.secondaryContainer else scheme.surface
        return clip(shape)
            .background(solid)
            .border(1.dp, scheme.outline.copy(alpha = if (selected) .74f else .40f), shape)
    }
    val edge = glass.finish.edge.coerceIn(0f, 1f)
    val opacity = (.76f + glass.finish.opacity * .20f + if (selected) .04f else 0f).coerceAtMost(.98f)
    val top = lerp(base, Color.White, .045f + .05f * edge)
    return clip(shape)
        .background(Brush.verticalGradient(listOf(top.copy(alpha = opacity), base.copy(alpha = opacity))))
        .border(
            1.dp,
            Brush.linearGradient(listOf(
                Color.White.copy(alpha = .14f + edge * .34f),
                scheme.outline.copy(alpha = if (selected) .44f else .24f),
                scheme.primary.copy(alpha = .12f + edge * .22f),
            )),
            shape,
        )
}

@Composable
internal fun Modifier.homeGlassTab(selected: Boolean): Modifier =
    if (selected) homeGlassChrome(HomeGlassStrength.Selected) else clip(MaterialTheme.shapes.extraLarge)

@Composable
internal fun HomeGlassAction(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    enabled: Boolean = true,
    content: @Composable RowScope.() -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val strength = if (primary) HomeGlassStrength.Primary else HomeGlassStrength.Quiet
    val foreground = if (primary && !LocalHomeGlass.current.translucent) colors.onSecondaryContainer else colors.onSurface
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.heightIn(min = 48.dp).homeGlassChrome(strength),
        shape = MaterialTheme.shapes.extraLarge,
        colors = ButtonDefaults.buttonColors(containerColor = Color.Transparent, contentColor = foreground,
            disabledContainerColor = Color.Transparent),
        elevation = null,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 9.dp),
        content = content,
    )
}
