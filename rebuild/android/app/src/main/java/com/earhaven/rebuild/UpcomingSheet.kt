package com.earhaven.rebuild

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** Keep the entry in the player even at the end of a single-track queue. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun QueueEntry(model: ListeningModel, current: Track) {
    var open by rememberSaveable { mutableStateOf(false) }
    val title = stringResource(R.string.queue_title)
    val next = model.next
    Row(
        modifier = Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium)
            .clickable(role = Role.Button) { open = true }
            .heightIn(min = 58.dp).padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.AutoMirrored.Filled.QueueMusic, null, tint = PlayerAmber, modifier = Modifier.size(23.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, color = PlayerIvory, style = MaterialTheme.typography.labelLarge)
            if (next != null) {
                Text(
                    stringResource(R.string.queue_next_title, model.displayTitle(next)),
                    color = PlayerMuted, style = MaterialTheme.typography.bodySmall,
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Icon(Icons.Default.KeyboardArrowUp, null, tint = PlayerMuted, modifier = Modifier.size(22.dp))
    }
    if (!open) return

    val sheetInk = MaterialTheme.colorScheme.onSurface
    ModalBottomSheet(
        onDismissRequest = { open = false },
        // Keep even a fully expanded sheet below the dark player header's status strip.
        modifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top)),
        properties = ModalBottomSheetProperties(
            isAppearanceLightStatusBars = false,
            // Preserve Material's content-based navigation icons over the sheet itself.
            isAppearanceLightNavigationBars = sheetInk != Color.Transparent && sheetInk.luminance() <= .5f,
        ),
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surface,
        contentColor = sheetInk,
    ) {
        Row(
            Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                title, Modifier.weight(1f).semantics { heading() },
                style = MaterialTheme.typography.headlineSmall, fontFamily = FontFamily.Serif,
                fontWeight = FontWeight.SemiBold,
            )
            IconButton(onClick = { open = false }) {
                Icon(Icons.Default.Close, stringResource(R.string.queue_close))
            }
        }
        // The data is live, not a copy made when the sheet opened. Each action targets
        // the track identity rather than a position that may change during playback.
        val upcoming = model.upcoming
        // Only cached names, including the current track when detecting collisions.
        val titles = QueueTitles((upcoming + current).associate { it.id to model.displayTitle(it) })
        LazyColumn(
            modifier = Modifier.fillMaxWidth().heightIn(max = 560.dp),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item("current") { CurrentQueueTrack(current, titles) }
            itemsIndexed(upcoming, key = { _, track -> track.id.value }) { index, track ->
                QueueRow(
                    track = track, titles = titles,
                    canMoveUp = index > 0, canMoveDown = index < upcoming.lastIndex,
                    move = { direction -> model.moveUpcoming(track, direction) },
                    remove = { model.removeUpcoming(track) },
                )
                if (index < upcoming.lastIndex) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.onSurface.copy(alpha = .14f))
                }
            }
            item("summary") {
                Text(
                    stringResource(if (upcoming.isEmpty()) R.string.queue_empty else R.string.queue_hint),
                    Modifier.padding(horizontal = 4.dp, vertical = 8.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
    }
}

@Composable
private fun CurrentQueueTrack(track: Track, titles: QueueTitles) {
    val colors = MaterialTheme.colorScheme
    val glass = LocalHomeGlass.current
    val shape = MaterialTheme.shapes.large
    // Keep both text colours on the opaque sheet. Only the rim takes the glass finish.
    val rim = if (glass.translucent) {
        Modifier.border(1.dp, Brush.linearGradient(listOf(
            colors.primary.copy(alpha = .24f + .40f * glass.finish.edge),
            colors.onSurface.copy(alpha = .08f + .10f * glass.finish.opacity),
            colors.primary.copy(alpha = .12f + .20f * glass.finish.edge),
        )), shape)
    } else Modifier.border(1.dp, colors.onSurface.copy(alpha = .20f), shape)
    BoxWithConstraints(Modifier.fillMaxWidth().background(colors.surface, shape).then(rim)) {
        val showSleeve = maxWidth >= 340.dp && LocalDensity.current.fontScale <= 1.25f
        Row(
            Modifier.fillMaxWidth().padding(14.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (showSleeve) {
                LibrarySleeve(
                    if (track.isLocalVideo) Icons.Default.Movie else Icons.Default.MusicNote,
                    seed = track.id.hashCode(), selected = true,
                )
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    stringResource(R.string.queue_current), color = colors.primary,
                    style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold,
                )
                QueueTitle(track, titles, current = true)
            }
        }
    }
}

@Composable
private fun QueueTitle(
    track: Track, titles: QueueTitles, modifier: Modifier = Modifier, current: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    val largeText = LocalDensity.current.fontScale > 1.25f
    Column(modifier, verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(
            titles.title(track.id),
            color = colors.onSurface,
            style = if (current) MaterialTheme.typography.titleLarge else MaterialTheme.typography.bodyLarge,
            fontFamily = if (current) FontFamily.Serif else null,
            fontWeight = if (current) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = if (largeText) Int.MAX_VALUE else 3, overflow = TextOverflow.Ellipsis,
        )
        titles.detail(track.id, track.title)?.let { filename ->
            Text(
                filename, color = colors.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
                maxLines = if (largeText) Int.MAX_VALUE else 1, overflow = TextOverflow.MiddleEllipsis,
            )
        }
    }
}

@Composable
private fun QueueRow(
    track: Track, titles: QueueTitles, canMoveUp: Boolean, canMoveDown: Boolean,
    move: (Int) -> Unit, remove: () -> Unit,
) {
    val label: @Composable (Modifier) -> Unit = { modifier ->
        Column(modifier.padding(horizontal = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (!canMoveUp) {
                Text(
                    stringResource(R.string.next), color = MaterialTheme.colorScheme.primary,
                    style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold,
                )
            }
            QueueTitle(track, titles)
        }
    }
    // Keep the original filename in action labels; never target a track by its display name.
    val actions: @Composable () -> Unit = {
        Row {
            IconButton(enabled = canMoveUp, onClick = { move(-1) }) {
                Icon(Icons.Default.KeyboardArrowUp, stringResource(R.string.queue_move_up, track.title))
            }
            IconButton(enabled = canMoveDown, onClick = { move(1) }) {
                Icon(Icons.Default.KeyboardArrowDown, stringResource(R.string.queue_move_down, track.title))
            }
            IconButton(onClick = remove) {
                Icon(Icons.Default.RemoveCircleOutline, stringResource(R.string.queue_remove, track.title))
            }
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        if (maxWidth < 360.dp || LocalDensity.current.fontScale > 1.25f) {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End) {
                label(Modifier.fillMaxWidth())
                actions()
            }
        } else {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                label(Modifier.weight(1f))
                actions()
            }
        }
    }
}
