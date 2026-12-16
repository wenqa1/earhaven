package com.earhaven.rebuild

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RemoveCircleOutline
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

internal sealed interface LocalPlaylistDialog {
    data class Name(val id: LocalPlaylistId?) : LocalPlaylistDialog
    data class Add(val id: LocalPlaylistId) : LocalPlaylistDialog
    data class Delete(val id: LocalPlaylistId, val confirmedName: String) : LocalPlaylistDialog
}

internal fun LazyListScope.localPlaylistItems(
    model: ListeningModel,
    id: LocalPlaylistId?,
    sorting: Boolean,
    open: (LocalPlaylistId) -> Unit,
    back: () -> Unit,
    sort: (Boolean) -> Unit,
    dialog: (LocalPlaylistDialog) -> Unit,
    play: (LocalPlaylistId, LocalTrackId?) -> Unit,
) {
    val status = model.playlistNotice
    if (status != null) item("playlist-status") { Text(stringResource(status)) }
    val list = model.playlists.firstOrNull { it.id == id }
    if (list == null) {
        val empty = status == null && model.playlists.isEmpty()
        if (empty) {
            item("playlist-empty") {
                val largeText = LocalDensity.current.fontScale >= 1.5f
                LibraryBlank(
                    Icons.AutoMirrored.Filled.QueueMusic, stringResource(R.string.playlists_empty),
                    stringResource(R.string.playlists_empty_hint), actionFirst = largeText,
                ) {
                    // At regular type, retain the old 20dp gap after the explanation.
                    NewPlaylistButton(
                        enabled = status == null,
                        modifier = Modifier.padding(top = if (largeText) 0.dp else 10.dp),
                        open = { dialog(LocalPlaylistDialog.Name(null)) },
                    )
                }
            }
        } else {
            item("playlist-new") {
                NewPlaylistButton(enabled = status == null, open = { dialog(LocalPlaylistDialog.Name(null)) })
            }
        }
        items(model.playlists, key = { "playlist:" + it.id.value }) { row ->
            Column(Modifier.fillMaxWidth()) {
                Row(
                    Modifier.fillMaxWidth().clickable(role = Role.Button) { open(row.id) }
                        .heightIn(min = 64.dp).padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    LibrarySleeve(Icons.AutoMirrored.Filled.QueueMusic, seed = row.id.hashCode())
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(row.name, style = MaterialTheme.typography.titleMedium)
                        Text(
                            stringResource(R.string.playlists_count, row.trackIds.size),
                            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Icon(
                        Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                HorizontalDivider(Modifier.padding(start = 60.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .55f))
            }
        }
        return
    }
    val members = model.playlistMembers(list.id)
    item("playlist-heading") {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(
                onClick = back, modifier = Modifier.heightIn(min = 48.dp),
                contentPadding = PaddingValues(horizontal = 0.dp, vertical = 6.dp),
            ) { Text(stringResource(R.string.playlists_back)) }
            Text(
                list.name, Modifier.semantics { heading() },
                style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold,
            )
            if (sorting) {
                Button(onClick = { sort(false) }, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.playlists_done))
                }
                Text(stringResource(R.string.playlists_reorder_hint))
            } else {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (members.any { it.track != null }) {
                        Button(onClick = { play(list.id, null) }, modifier = Modifier.heightIn(min = 48.dp)) {
                            Icon(Icons.Default.PlayArrow, null)
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.play))
                        }
                    }
                    OutlinedButton(
                        enabled = status == null, onClick = { dialog(LocalPlaylistDialog.Add(list.id)) },
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) { Text(stringResource(R.string.playlists_add)) }
                    Row {
                        IconButton(
                            enabled = status == null, onClick = { dialog(LocalPlaylistDialog.Name(list.id)) },
                            modifier = Modifier.size(48.dp),
                        ) { Icon(Icons.Default.Edit, stringResource(R.string.playlists_rename)) }
                        IconButton(
                            enabled = status == null && members.size > 1, onClick = { sort(true) },
                            modifier = Modifier.size(48.dp),
                        ) { Icon(Icons.Default.SwapVert, stringResource(R.string.playlists_reorder)) }
                        IconButton(
                            enabled = status == null, onClick = { dialog(LocalPlaylistDialog.Delete(list.id, list.name)) },
                            modifier = Modifier.size(48.dp),
                            colors = IconButtonDefaults.iconButtonColors(contentColor = MaterialTheme.colorScheme.error),
                        ) { Icon(Icons.Default.DeleteOutline, stringResource(R.string.playlists_delete)) }
                    }
                }
            }
            val unavailable = members.count { it.track == null }
            if (unavailable > 0) Text(stringResource(R.string.playlists_unavailable_count, unavailable))
        }
    }
    if (members.isEmpty()) item("playlist-no-tracks") { Text(stringResource(R.string.playlists_empty_detail)) }
    items(members, key = { "member:" + it.trackId.value }) { member ->
        val track = member.track
        val title = if (track == null) stringResource(R.string.playlists_unavailable_track) else model.displayTitle(track)
        Column(Modifier.fillMaxWidth()) {
            Row(Modifier.fillMaxWidth().heightIn(min = 64.dp), verticalAlignment = Alignment.CenterVertically) {
                if (sorting) {
                    Text(title, Modifier.weight(1f).padding(10.dp))
                    val index = list.trackIds.indexOf(member.trackId)
                    for (direction in listOf(-1, 1)) {
                        val expected = list.trackIds.getOrNull(index + direction).takeIf { index >= 0 }
                        IconButton(enabled = status == null && expected != null, modifier = Modifier.size(48.dp), onClick = {
                            expected?.let {
                                model.movePlaylistMember(list.id, member.trackId, it, direction) { _, issue ->
                                    if (issue != null) model.notice = playlistIssueString(issue)
                                }
                            }
                        }) {
                            Icon(
                                if (direction < 0) Icons.Default.ArrowUpward else Icons.Default.ArrowDownward,
                                stringResource(if (direction < 0) R.string.playlists_move_up else R.string.playlists_move_down, title),
                            )
                        }
                    }
                    return@Row
                }
                if (track == null) {
                    Text(title, Modifier.weight(1f).padding(10.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    Row(
                        Modifier.weight(1f).clickable(role = Role.Button) { play(list.id, track.id) }
                            .heightIn(min = 64.dp).padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        LibrarySleeve(Icons.Default.PlayArrow, stringResource(R.string.play), seed = track.id.hashCode())
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(title, style = MaterialTheme.typography.titleMedium)
                            model.tagsFor(track)?.credits?.let {
                                Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
                IconButton(enabled = status == null, modifier = Modifier.size(48.dp), onClick = {
                    model.removePlaylistTrack(list.id, member.trackId) { _, issue ->
                        if (issue != null) model.notice = playlistIssueString(issue)
                    }
                }) {
                    Icon(Icons.Default.RemoveCircleOutline, stringResource(R.string.playlists_remove_track, title, list.name))
                }
            }
            HorizontalDivider(
                Modifier.padding(start = if (sorting || track == null) 0.dp else 60.dp),
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .55f),
            )
        }
    }
}

@Composable
private fun NewPlaylistButton(enabled: Boolean, modifier: Modifier = Modifier, open: () -> Unit) {
    Button(onClick = open, enabled = enabled, modifier = modifier.heightIn(min = 48.dp)) {
        Icon(Icons.Default.Add, contentDescription = null)
        Spacer(Modifier.width(6.dp))
        Text(stringResource(R.string.playlists_new))
    }
}

@Composable
internal fun LocalPlaylistDialogs(
    model: ListeningModel,
    dialog: LocalPlaylistDialog?,
    close: () -> Unit,
    created: (LocalPlaylistId) -> Unit,
    deleted: (LocalPlaylistId) -> Unit,
) {
    when (dialog) {
        is LocalPlaylistDialog.Name -> key(dialog.id?.value) {
            val row = model.playlists.firstOrNull { it.id == dialog.id }
            if (dialog.id == null || row != null) PlaylistNameDialog(model, row, close, created)
        }
        is LocalPlaylistDialog.Add -> key(dialog.id.value) { PlaylistAddDialog(model, dialog.id, close) }
        is LocalPlaylistDialog.Delete -> {
            var saving by remember(dialog.id) { mutableStateOf(false) }
            var issue by remember(dialog.id) { mutableStateOf<LocalPlaylistIssue?>(null) }
            AlertDialog(
                onDismissRequest = { if (!saving) close() },
                title = { Text(stringResource(R.string.playlists_delete_title)) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.playlists_delete_message, dialog.confirmedName))
                        issue?.let { Text(stringResource(playlistIssueString(it)), color = MaterialTheme.colorScheme.error) }
                    }
                },
                confirmButton = {
                    TextButton(enabled = !saving && model.playlistNotice == null, onClick = {
                        saving = true
                        model.deletePlaylist(dialog.id, dialog.confirmedName) { id, error ->
                            saving = false
                            issue = error
                            if (id != null) { deleted(id); close() }
                        }
                    }) { Text(stringResource(R.string.playlists_delete), color = MaterialTheme.colorScheme.error) }
                },
                dismissButton = {
                    TextButton(onClick = close, enabled = !saving) { Text(stringResource(R.string.cancel)) }
                },
            )
        }
        null -> Unit
    }
}

@Composable
private fun PlaylistNameDialog(
    model: ListeningModel, row: LocalPlaylist?, close: () -> Unit, created: (LocalPlaylistId) -> Unit,
) {
    var name by rememberSaveable { mutableStateOf(row?.name.orEmpty()) }
    var saving by remember { mutableStateOf(false) }
    var issue by remember { mutableStateOf<LocalPlaylistIssue?>(null) }
    AlertDialog(
        onDismissRequest = { if (!saving) close() },
        title = { Text(stringResource(if (row == null) R.string.playlists_new else R.string.playlists_rename)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(value = name, onValueChange = { name = it.take(321); issue = null },
                    singleLine = true, enabled = !saving, isError = issue != null,
                    label = { Text(stringResource(R.string.playlists_name)) })
                issue?.let { Text(stringResource(playlistIssueString(it)), color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(enabled = !saving && name.isNotBlank() && model.playlistNotice == null, onClick = {
                saving = true
                val result: (LocalPlaylistId?, LocalPlaylistIssue?) -> Unit = { id, error ->
                    saving = false
                    issue = error
                    if (id != null) { created(id); close() }
                }
                if (row == null) model.createPlaylist(name, result) else model.renamePlaylist(row.id, name, result)
            }) { Text(stringResource(if (row == null) R.string.playlists_create else R.string.playlists_save)) }
        },
        dismissButton = { TextButton(onClick = close, enabled = !saving) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun PlaylistAddDialog(model: ListeningModel, id: LocalPlaylistId, close: () -> Unit) {
    val list = model.playlists.firstOrNull { it.id == id } ?: return
    val retained = model.tracks.filter { it.retained }
    val existing = list.trackIds.toSet()
    var saving by remember { mutableStateOf(false) }
    var issue by remember { mutableStateOf<LocalPlaylistIssue?>(null) }
    AlertDialog(
        onDismissRequest = { if (!saving) close() },
        title = { Text(stringResource(R.string.playlists_add)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (retained.isEmpty()) Text(stringResource(R.string.playlists_add_first))
                else if (retained.all { it.id in existing }) Text(stringResource(R.string.playlists_all_added))
                if (model.tracks.any { !it.retained }) Text(stringResource(R.string.playlists_session_only))
                issue?.let { Text(stringResource(playlistIssueString(it)), color = MaterialTheme.colorScheme.error) }
                if (retained.isNotEmpty()) LazyColumn(Modifier.fillMaxWidth().heightIn(max = 250.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(retained, key = { it.id.value }) { track ->
                        val added = track.id in existing
                        OutlinedButton(enabled = !added && !saving && model.playlistNotice == null,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), onClick = {
                                saving = true
                                issue = null
                                model.addPlaylistTrack(id, track.id) { _, error -> saving = false; issue = error }
                            }) {
                            Column(Modifier.fillMaxWidth()) {
                                Text(model.displayTitle(track))
                                if (added) Text(stringResource(R.string.playlists_added), style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = close, enabled = !saving) { Text(stringResource(R.string.playlists_done)) } },
    )
}

private fun playlistIssueString(issue: LocalPlaylistIssue): Int = when (issue) {
    LocalPlaylistIssue.InvalidName -> R.string.playlists_invalid_name
    LocalPlaylistIssue.DuplicateName -> R.string.playlists_duplicate_name
    LocalPlaylistIssue.Limit -> R.string.playlists_limit
    LocalPlaylistIssue.MissingPlaylist -> R.string.playlists_cannot_open
    LocalPlaylistIssue.TrackNotSaved -> R.string.playlists_session_only
    LocalPlaylistIssue.AlreadyMember -> R.string.playlists_added
    LocalPlaylistIssue.Storage -> R.string.playlists_cannot_save
    LocalPlaylistIssue.Changed -> R.string.playlists_changed
}
