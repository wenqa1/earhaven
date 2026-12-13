package com.earhaven.rebuild

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.earhaven.rebuild.audio.AudioState
import java.util.Locale

private enum class Section(val title: Int, val icon: ImageVector) {
    Listen(R.string.listen, Icons.Default.Headphones),
    Library(R.string.library, Icons.Default.LibraryMusic),
    Settings(R.string.settings, Icons.Default.Tune),
}

@Composable
internal fun EarHaven(model: ListeningModel, pick: () -> Unit) {
    var section by rememberSaveable { mutableStateOf(Section.Listen) }
    var removal by remember { mutableStateOf<Track?>(null) }
    val state by model.audio.state.collectAsStateWithLifecycle()
    val selected = model.selected
    val snack = remember { SnackbarHostState() }
    val notice = model.notice?.let { stringResource(it) }
    val listState = rememberLazyListState()
    LaunchedEffect(notice) {
        if (notice != null) {
            snack.showSnackbar(notice)
            model.notice = null
        }
    }
    BackHandler(enabled = section != Section.Listen) { section = Section.Listen }
    fun start(track: Track) {
        model.play(track)
        section = Section.Listen
    }
    val toggle = {
        if (state.error && selected != null) model.play(selected) else model.audio.togglePlayback()
    }

    ListeningTheme(model.palette, model.glass) {
        Scaffold(
            containerColor = Color.Transparent,
            contentWindowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
            snackbarHost = { SnackbarHost(snack) },
            bottomBar = {
                Column(
                    Modifier.fillMaxWidth().windowInsetsPadding(
                        WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal),
                    ).padding(horizontal = 16.dp, vertical = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Panel(Modifier.widthIn(max = 600.dp).fillMaxWidth()) {
                        Column {
                            if (selected != null && section != Section.Listen) {
                                Row(
                                    Modifier.fillMaxWidth().clickable { section = Section.Listen }
                                        .padding(start = 18.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    Icon(Icons.Default.GraphicEq, null, tint = MaterialTheme.colorScheme.primary)
                                    Text(selected.title, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    IconButton(onClick = toggle) { PlaybackIcon(state) }
                                }
                                HorizontalDivider(color = MaterialTheme.colorScheme.primary.copy(alpha = .12f))
                            }
                            Row(Modifier.fillMaxWidth().selectableGroup().padding(6.dp)) {
                                Section.entries.forEach { tab ->
                                    val active = section == tab
                                    val color = if (active) MaterialTheme.colorScheme.primary
                                        else MaterialTheme.colorScheme.onSurfaceVariant
                                    Column(
                                        modifier = Modifier.weight(1f).clip(MaterialTheme.shapes.extraLarge)
                                            .background(if (active) color.copy(alpha = .12f) else Color.Transparent)
                                            .selectable(active, role = Role.Tab, onClick = { section = tab })
                                            .heightIn(min = 58.dp).padding(vertical = 7.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
                                    ) {
                                        Icon(tab.icon, null, tint = color, modifier = Modifier.size(22.dp))
                                        Text(stringResource(tab.title), color = color, style = MaterialTheme.typography.labelMedium)
                                    }
                                }
                            }
                        }
                    }
                }
            },
        ) { bars ->
            Box(Modifier.fillMaxSize().padding(bars), contentAlignment = Alignment.TopCenter) {
                val tracks = model.tracks
                val feed = if (section == Section.Listen) tracks.take(3) else tracks
                val scroll = if (section == Section.Library) listState else key(section, selected?.uri) {
                    rememberLazyListState()
                }
                LazyColumn(
                    state = scroll,
                    contentPadding = PaddingValues(horizontal = 20.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.widthIn(max = 640.dp).fillMaxSize(),
                ) {
                    item("header") {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("EARHAVEN", style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold, letterSpacing = 2.sp,
                                    color = MaterialTheme.colorScheme.primary)
                                Text(stringResource(section.title), modifier = Modifier.semantics { heading() },
                                    style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold)
                            }
                            if (section != Section.Settings) {
                                FilledTonalIconButton(onClick = pick, modifier = Modifier.size(48.dp)) {
                                    Icon(Icons.Default.Add, stringResource(R.string.add_more))
                                }
                            }
                        }
                    }
                    if (section == Section.Settings) {
                        item("settings") { Preferences(model) }
                    } else {
                        if (section == Section.Listen) {
                            item("player") {
                                NowPlaying(model, state, toggle, pick)
                            }
                        }
                        if (section == Section.Library && tracks.isEmpty()) {
                            item("empty") { EmptyLibrary(pick) }
                        }
                        if (tracks.isNotEmpty()) {
                            item("summary") {
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = when {
                                            section == Section.Listen -> stringResource(R.string.up_next)
                                            tracks.size == 1 -> stringResource(R.string.one_track)
                                            else -> stringResource(R.string.count, tracks.size)
                                        },
                                        modifier = Modifier.weight(1f).semantics { heading() },
                                        style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
                                    )
                                    if (section == Section.Listen) {
                                        TextButton(onClick = { section = Section.Library }) {
                                            Text(stringResource(R.string.all_tracks))
                                        }
                                    }
                                }
                            }
                        }
                        items(feed, key = { it.uri.toString() }) { track ->
                            TrackRow(
                                track, track == selected, state.isPlaying,
                                play = { if (track == selected) toggle() else start(track) },
                                remove = if (section == Section.Library) ({ removal = track }) else null,
                            )
                        }
                        if (section == Section.Library && tracks.isNotEmpty()) {
                            item("info") { Hint(stringResource(R.string.local_hint)) }
                        }
                    }
                }
            }
        }

        removal?.let { track ->
            AlertDialog(
                onDismissRequest = { removal = null },
                title = { Text(stringResource(R.string.remove_title)) },
                text = { Text(stringResource(R.string.remove_hint)) },
                confirmButton = {
                    TextButton(onClick = { model.remove(track); removal = null }) {
                        Text(stringResource(R.string.remove_confirm))
                    }
                },
                dismissButton = {
                    TextButton(onClick = { removal = null }) { Text(stringResource(R.string.cancel)) }
                },
            )
        }
    }
}

@Composable
private fun Hint(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun EmptyLibrary(pick: () -> Unit) {
    Panel(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(Icons.Default.LibraryMusic, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(32.dp))
            Text(stringResource(R.string.empty_library), style = MaterialTheme.typography.titleLarge)
            Hint(stringResource(R.string.local_hint))
            Button(onClick = pick) { Text(stringResource(R.string.add_file)) }
        }
    }
}

@Composable
private fun TrackRow(track: Track, selected: Boolean, playing: Boolean, play: () -> Unit, remove: (() -> Unit)?) {
    Panel(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier.weight(1f).clickable(onClick = play, role = Role.Button)
                    .heightIn(min = 72.dp).padding(horizontal = 12.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                val active = playing && selected
                Icon(
                    if (active) Icons.Default.Pause else Icons.Default.PlayArrow,
                    stringResource(if (active) R.string.pause else R.string.play),
                    tint = MaterialTheme.colorScheme.primary,
                )
                Column {
                    Text(track.title, fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Hint(stringResource(if (track.retained) R.string.local_audio else R.string.temporary))
                }
            }
            if (remove != null) {
                IconButton(onClick = remove) {
                    Icon(Icons.Default.RemoveCircleOutline, stringResource(R.string.remove))
                }
            }
        }
    }
}

@Composable
private fun PlaybackIcon(state: AudioState) {
    when {
        state.error -> Icon(Icons.Default.Refresh, stringResource(R.string.retry))
        state.isPlaying -> Icon(Icons.Default.Pause, stringResource(R.string.pause))
        else -> Icon(Icons.Default.PlayArrow, stringResource(R.string.play))
    }
}

@Composable
private fun NowPlaying(model: ListeningModel, state: AudioState, toggle: () -> Unit, pick: () -> Unit) {
    val track = model.selected
    Panel(Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Landscape(model.palette, Modifier.widthIn(max = 258.dp).fillMaxWidth().aspectRatio(1f))
            Text(
                track?.title ?: stringResource(R.string.empty_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
            if (track == null) {
                Hint(stringResource(R.string.open_hint))
                Button(onClick = pick, modifier = Modifier.heightIn(min = 50.dp)) {
                    Icon(Icons.Default.Add, null)
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.add_file))
                }
            } else {
                if (state.error) {
                    Text(stringResource(R.string.error_read), color = MaterialTheme.colorScheme.error)
                } else {
                    Hint(stringResource(when {
                        state.isPlaying -> R.string.current
                        state.durationMs == 0L -> R.string.loading
                        state.positionMs == 0L -> R.string.ready
                        else -> R.string.paused
                    }))
                    SeekBar(track, state, model.audio::seekTo)
                }
                val index = model.tracks.indexOf(track)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(20.dp),
                ) {
                    IconButton(enabled = index > 0, onClick = {
                        model.tracks.getOrNull(index - 1)?.let(model::play)
                    }) { Icon(Icons.Default.SkipPrevious, stringResource(R.string.previous)) }
                    FilledIconButton(onClick = toggle, modifier = Modifier.size(64.dp)) { PlaybackIcon(state) }
                    IconButton(enabled = index >= 0 && index < model.tracks.lastIndex, onClick = {
                        model.tracks.getOrNull(index + 1)?.let(model::play)
                    }) { Icon(Icons.Default.SkipNext, stringResource(R.string.next)) }
                }
            }
        }
    }
}

@Composable
private fun SeekBar(track: Track, state: AudioState, seek: (Long) -> Unit) {
    val duration = state.durationMs
    var drag by remember(track.uri, duration) { mutableStateOf<Float?>(null) }
    val value = drag ?: if (duration > 0) state.positionMs.toFloat() / duration else 0f
    val description = stringResource(R.string.seek)
    Column {
        Slider(
            value = value.coerceIn(0f, 1f),
            enabled = duration > 0,
            onValueChange = { drag = it },
            onValueChangeFinished = {
                drag?.let { seek((it * duration).toLong()) }
                drag = null
            },
            modifier = Modifier.semantics { contentDescription = description },
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Hint(timeLabel((value * duration).toLong()))
            Hint(timeLabel(duration))
        }
    }
}

internal fun timeLabel(ms: Long): String {
    val seconds = ms.coerceAtLeast(0) / 1000
    return if (seconds >= 3600) {
        String.format(Locale.ROOT, "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60)
    } else {
        String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60)
    }
}

@Composable
private fun Preferences(model: ListeningModel) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(R.string.palette), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Panel(Modifier.fillMaxWidth()) {
            Column(Modifier.selectableGroup().padding(8.dp)) {
                Palette.entries.forEach { option ->
                    Choice(stringResource(option.label), option == model.palette, { model.choose(option) }) {
                        Box(Modifier.size(30.dp).clip(CircleShape).background(option.seed))
                    }
                }
            }
        }
        Panel(Modifier.fillMaxWidth()) {
            Row(
                Modifier.fillMaxWidth().toggleable(model.glass, role = Role.Switch, onValueChange = model::setTranslucent)
                    .padding(horizontal = 18.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.glass), fontWeight = FontWeight.Medium)
                    Hint(stringResource(R.string.glass_hint))
                }
                Switch(checked = model.glass, onCheckedChange = null)
            }
        }
        Text(stringResource(R.string.language), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Panel(Modifier.fillMaxWidth()) {
            Column(Modifier.selectableGroup().padding(8.dp)) {
                Language.entries.forEach { option ->
                    Choice(stringResource(option.label), option == model.language, { model.choose(option) })
                }
            }
        }
        Hint(stringResource(R.string.playback_hint))
    }
}

@Composable
private fun Choice(title: String, active: Boolean, choose: () -> Unit, leading: @Composable () -> Unit = {}) {
    Row(
        Modifier.fillMaxWidth().clip(MaterialTheme.shapes.large)
            .selectable(active, role = Role.RadioButton, onClick = choose)
            .heightIn(min = 56.dp).padding(horizontal = 12.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        leading()
        Text(title, Modifier.weight(1f), fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal)
        RadioButton(selected = active, onClick = null)
    }
}
