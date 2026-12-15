package com.earhaven.rebuild

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ViewQuilt
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

import kotlinx.coroutines.CancellationException

private const val PREF_KEY = "preset"

internal class PlayerLayoutPreference(private val preferences: SharedPreferences) {
    var selection by mutableStateOf(PlayerLayoutSelection(PlayerLayoutPreset.fromStored(preferences.all[PREF_KEY])))
        private set
    val visible: PlayerLayoutPreset get() = selection.visible

    fun preview(preset: PlayerLayoutPreset) { selection = selection.preview(preset) }
    fun cancel() { selection = selection.cancel() }
    fun apply() {
        if (selection.draft == null) return
        selection = selection.apply()
        preferences.edit().putString(PREF_KEY, selection.saved.stored).apply()
    }
}

@Composable
internal fun rememberPlayerLayoutPreference(): PlayerLayoutPreference {
    val app = LocalContext.current.applicationContext
    return remember(app) { PlayerLayoutPreference(app.getSharedPreferences("player-layout-v1", Context.MODE_PRIVATE)) }
}

private val PlayerLayoutPreset.title: Int
    get() = when (this) {
        PlayerLayoutPreset.Immersive -> R.string.player_layout_immersive
        PlayerLayoutPreset.Compact -> R.string.player_layout_compact
        PlayerLayoutPreset.LyricsFirst -> R.string.player_layout_lyrics
    }

private val PlayerLayoutPreset.summary: Int
    get() = when (this) {
        PlayerLayoutPreset.Immersive -> R.string.player_layout_immersive_hint
        PlayerLayoutPreset.Compact -> R.string.player_layout_compact_hint
        PlayerLayoutPreset.LyricsFirst -> R.string.player_layout_lyrics_hint
    }

@Composable
internal fun PlayerLayoutPicker(layout: PlayerLayoutPreference, close: () -> Unit) {
    var picked by remember { mutableStateOf(layout.visible) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(R.string.player_layout_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()).selectableGroup(),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                for (preset in PlayerLayoutPreset.entries) {
                    val selected = picked == preset
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 54.dp).selectable(
                            selected, role = Role.RadioButton, onClick = { picked = preset },
                        ).padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = selected, onClick = null)
                        Column(Modifier.weight(1f).padding(start = 10.dp)) {
                            Text(stringResource(preset.title), style = MaterialTheme.typography.titleSmall)
                            Text(stringResource(preset.summary), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                TextButton(onClick = {
                    layout.preview(PlayerLayoutPreset.Default)
                    close()
                }, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.player_layout_restore))
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { layout.preview(picked); close() }, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.player_layout_preview))
            }
        },
        dismissButton = {
            TextButton(onClick = close, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PlayerLayoutPreviewBanner(layout: PlayerLayoutPreference) {
    val draft = layout.selection.draft ?: return
    Surface(color = Color(0xFF172435), contentColor = PlayerIvory, modifier = Modifier.fillMaxWidth()) {
        FlowRow(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.Center,
        ) {
            Text(stringResource(R.string.player_layout_previewing, stringResource(draft.title)),
                style = MaterialTheme.typography.titleSmall)
            TextButton(onClick = layout::cancel, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.cancel), color = Color.White)
            }
            TextButton(onClick = layout::apply, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.player_layout_apply), color = PlayerAmber)
            }
        }
    }
}

@Composable
internal fun PlayerLayoutIcon(click: () -> Unit) {
    IconButton(onClick = click, modifier = Modifier.size(48.dp)) {
        Icon(Icons.AutoMirrored.Filled.ViewQuilt, stringResource(R.string.player_layout_title), tint = Color.White)
    }
}

private val CinemaMatte = Brush.verticalGradient(
    0f to PlayerInk, .28f to Color(0xFF152131), .70f to Color(0xFF111B28), 1f to PlayerInk,
)

/**
 * Shared video chrome. The picture has one stable call site and parent across presets.
 * Moving details or controls does not detach/recreate the AndroidView or its decoder.
 */
@Composable
internal fun PlayerVideoLayout(
    layout: PlayerLayoutPreference,
    header: @Composable () -> Unit,
    lyrics: @Composable () -> Unit,
    controls: @Composable () -> Unit,
    picture: @Composable BoxScope.() -> Unit,
) {
    val preset = layout.visible
    Column(
        Modifier.fillMaxSize().safeDrawingPadding(), horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.widthIn(max = 1_120.dp).fillMaxWidth()) { header() }
        PlayerLayoutPreviewBanner(layout)
        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.TopCenter) {
            val pictureHeight = videoLayoutHeight(preset, maxHeight.value).dp
            Column(Modifier.widthIn(max = 1_120.dp).fillMaxWidth().verticalScroll(rememberScrollState())) {
                if (preset == PlayerLayoutPreset.LyricsFirst) {
                    Box(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp)) { lyrics() }
                }
                if (preset == PlayerLayoutPreset.Compact) controls()
                Box(
                    Modifier.fillMaxWidth().height(pictureHeight).background(CinemaMatte),
                    contentAlignment = Alignment.Center,
                    content = picture,
                )
                if (preset != PlayerLayoutPreset.Compact) controls()
            }
        }
    }
}

private data class LyricPeek(val document: LocalLyrics?, val emptyMessage: Int)

@Composable
internal fun PlayerLyricsSpotlight(
    model: ListeningModel, track: Track?, positionMs: Long, revision: Int,
    open: (() -> Unit)? = null, modifier: Modifier = Modifier,
) {
    val peek by key(track?.id, revision) {
        produceState<LyricPeek?>(initialValue = null) {
            value = if (track == null) LyricPeek(null, R.string.player_layout_temporary_lyrics)
            else {
                try { LyricPeek(model.readLyrics(track.id), R.string.local_lyrics_empty) }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { LyricPeek(null, R.string.local_lyrics_failed) }
            }
        }
    }
    val document = peek?.document
    val lines = if (document is LocalLyrics.Timed) playerLyricExcerpt(document, positionMs)
        else remember(document) { playerLyricExcerpt(document, positionMs) }
    Column(modifier.fillMaxWidth().padding(vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(Modifier.width(32.dp).height(2.dp).background(PlayerAmber))
        Text(
            stringResource(R.string.local_lyrics_title), Modifier.semantics { heading() },
            color = PlayerMuted, style = MaterialTheme.typography.labelLarge,
        )
        if (lines.isEmpty()) {
            Text(stringResource(
                if (document != null) R.string.player_layout_waiting_lyrics
                else peek?.emptyMessage ?: R.string.loading
            ), color = PlayerIvory, style = MaterialTheme.typography.titleMedium)
        }
        lines.forEachIndexed { index, line ->
            Text(line, style = if (index == 0) MaterialTheme.typography.headlineMedium
                else MaterialTheme.typography.bodyLarge,
                fontFamily = if (index == 0) FontFamily.Serif else FontFamily.Default,
                fontWeight = if (index == 0) FontWeight.SemiBold else FontWeight.Normal,
                color = if (index == 0) PlayerIvory else PlayerMuted,
                maxLines = 3, overflow = TextOverflow.Ellipsis)
        }
        if (open != null) {
            TextButton(
                onClick = open, modifier = Modifier.heightIn(min = 48.dp),
                contentPadding = PaddingValues(vertical = 8.dp),
            ) {
                Text(stringResource(R.string.player_layout_open_lyrics), color = PlayerAmber)
            }
        }
    }
}
