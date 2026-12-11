package com.lastwave.app.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.material3.ColorScheme
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class EarHavenThemeTest {

    @Test
    fun classicDarkSchemeKeepsTextAndControlsReadable() {
        assertReadable(Md3SchemeBuilder.buildEarHavenClassicDarkScheme(amoled = false))
    }

    @Test
    fun classicDarkSchemeKeepsAmoledSurfacesBlack() {
        val scheme = Md3SchemeBuilder.buildEarHavenClassicDarkScheme(amoled = true)

        assertThat(scheme.background).isEqualTo(Color.Black)
        assertThat(scheme.surface).isEqualTo(Color.Black)
        assertThat(scheme.surfaceContainerLowest).isEqualTo(Color.Black)
        assertThat(scheme.surfaceContainerLow).isEqualTo(Color.Black)
        assertReadable(scheme)
    }

    @Test
    fun classicLightSchemeKeepsTextAndControlsReadable() {
        assertReadable(Md3SchemeBuilder.buildEarHavenClassicLightScheme())
    }

    private fun assertReadable(scheme: ColorScheme) {
        val pairs = listOf(
            scheme.primary to scheme.onPrimary,
            scheme.primaryContainer to scheme.onPrimaryContainer,
            scheme.surface to scheme.onSurface,
            scheme.surfaceContainerHigh to scheme.onSurfaceVariant,
            scheme.inverseSurface to scheme.inverseOnSurface,
        )
        pairs.forEach { (background, foreground) ->
            assertThat(Md3SchemeBuilder.contrast(background, foreground)).isAtLeast(4.5)
        }
    }
}
