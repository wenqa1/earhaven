package com.earhaven.rebuild

import android.app.UiModeManager
import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

private const val MOONLIT_KEY = "active-theme"

internal class MoonlitCovePreference(private val prefs: SharedPreferences) {
    var applied by mutableStateOf(MoonlitCove.isApplied(prefs.all[MOONLIT_KEY]))
        private set

    fun select(enabled: Boolean) {
        if (enabled == applied) return
        prefs.edit().apply {
            if (enabled) putString(MOONLIT_KEY, MOONLIT_COVE_ID) else remove(MOONLIT_KEY)
        }.apply()
        applied = enabled
    }
}

@Composable
internal fun rememberMoonlitCovePreference(): MoonlitCovePreference {
    val app = LocalContext.current.applicationContext
    return remember(app) { MoonlitCovePreference(app.getSharedPreferences("built-in-theme-v1", Context.MODE_PRIVATE)) }
}

@Composable
internal fun moonlitSystemHighContrast(): Boolean =
    if (Build.VERSION.SDK_INT >= 34) platformHighContrast() else false

@android.annotation.TargetApi(34)
@Composable
private fun platformHighContrast(): Boolean {
    val app = LocalContext.current.applicationContext
    val manager = remember(app) { app.getSystemService(UiModeManager::class.java) } ?: return false
    var high by remember(manager) { mutableStateOf(manager.contrast >= .5f) }
    DisposableEffect(manager, app) {
        val listener = UiModeManager.ContrastChangeListener { high = it >= .5f }
        manager.addContrastChangeListener(app.mainExecutor, listener)
        high = manager.contrast >= .5f
        onDispose { manager.removeContrastChangeListener(listener) }
    }
    return high
}

private fun rgb24(rgb: Int): Color = Color(0xFF000000L or rgb.toLong())

/** Preserve semantic text/button pairs. Do not recolour playback artwork or override glass controls. */
internal fun ColorScheme.withMoonlitCove(tokens: MoonlitColors): ColorScheme {
    val bg = rgb24(tokens.background)
    val fg = rgb24(tokens.foreground)
    val action = rgb24(tokens.accent)
    val onAction = rgb24(tokens.onAccent)
    return copy(
        background = bg, onBackground = fg, surface = bg, onSurface = fg,
        surfaceTint = action, surfaceVariant = bg, onSurfaceVariant = fg,
        surfaceContainerLowest = bg, surfaceContainerLow = bg, surfaceContainer = bg,
        surfaceContainerHigh = bg, surfaceContainerHighest = bg,
        primary = action, onPrimary = onAction, primaryContainer = action, onPrimaryContainer = onAction,
        secondary = action, onSecondary = onAction, secondaryContainer = action, onSecondaryContainer = onAction,
        outline = action, outlineVariant = action,
        inverseSurface = fg, inverseOnSurface = bg, inversePrimary = bg,
    )
}

@Composable
internal fun MoonlitCoveCard(applied: Boolean, preview: () -> Unit) {
    OutlinedCard(onClick = preview, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(stringResource(R.string.moonlit_cove_name), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.moonlit_cove_summary), style = MaterialTheme.typography.bodyMedium)
            Text(stringResource(R.string.extension_gallery_built_in), style = MaterialTheme.typography.labelMedium)
            Text(stringResource(if (applied) R.string.extension_gallery_applied else R.string.extension_gallery_not_applied),
                style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            Text(stringResource(R.string.moonlit_cove_preview), style = MaterialTheme.typography.labelLarge)
        }
    }
}

@Composable
internal fun MoonlitCovePreview(
    appliedAtOpen: Boolean, current: Boolean, modifier: Modifier = Modifier, close: () -> Unit,
    confirm: (Boolean) -> Unit,
) {
    val deviceDark = isSystemInDarkTheme()
    val deviceHigh = moonlitSystemHighContrast()
    var dark by remember { mutableStateOf(deviceDark) }
    var high by remember { mutableStateOf(deviceHigh) }
    val sample = MoonlitCove.colors(dark, high)
    Column(
        modifier.verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        TextButton(onClick = close, modifier = Modifier.heightIn(min = 48.dp)) {
            Text(stringResource(R.string.extension_gallery_back))
        }
        Text(stringResource(R.string.moonlit_cove_name), Modifier.semantics { heading() },
            style = MaterialTheme.typography.headlineSmall)
        Text(stringResource(R.string.moonlit_cove_preview_hint))
        Column(Modifier.fillMaxWidth().selectableGroup()) {
            for (choice in listOf(false, true)) {
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(
                        selected = dark == choice, role = Role.RadioButton, onClick = { dark = choice },
                    ),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = dark == choice, onClick = null)
                    Text(stringResource(if (choice) R.string.moonlit_cove_dark else R.string.moonlit_cove_light),
                        Modifier.weight(1f).padding(vertical = 6.dp))
                }
            }
        }
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(high, role = Role.Switch, onValueChange = { high = it }),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Switch(checked = high, onCheckedChange = null)
            Text(stringResource(R.string.moonlit_cove_high), Modifier.weight(1f).padding(vertical = 6.dp))
        }
        Surface(
            color = rgb24(sample.background), contentColor = rgb24(sample.foreground),
            border = androidx.compose.foundation.BorderStroke(1.dp, rgb24(sample.accent)),
            shape = MaterialTheme.shapes.large, modifier = Modifier.fillMaxWidth(),
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.moonlit_cove_sample), style = MaterialTheme.typography.titleMedium)
                Surface(color = rgb24(sample.accent), contentColor = rgb24(sample.onAccent),
                    shape = MaterialTheme.shapes.medium) {
                    Text(stringResource(R.string.moonlit_cove_accent), Modifier.padding(horizontal = 12.dp, vertical = 8.dp))
                }
            }
        }
        if (appliedAtOpen != current) {
            Text(stringResource(R.string.moonlit_cove_selection_changed), color = MaterialTheme.colorScheme.error)
        } else {
            Button(onClick = { confirm(!current) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Text(stringResource(if (current) R.string.moonlit_cove_restore else R.string.moonlit_cove_apply))
            }
        }
    }
}
