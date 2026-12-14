package com.earhaven.rebuild

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RemoveCircleOutline
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

internal sealed interface LocalPlaylistDialog {
    data class Name(val id: LocalPlaylistId?) : LocalPlaylistDialog
    data class Add(val id: LocalPlaylistId) : LocalPlaylistDialog
}

internal fun LazyListScope.localPlaylistItems(
    model: ListeningModel,
    id: LocalPlaylistId?,
    open: (LocalPlaylistId) -> Unit,
    back: () -> Unit,
    dialog: (LocalPlaylistDialog) -> Unit,
    play: (LocalPlaylistId, LocalTrackId?) -> Unit,
) {
    val status = model.playlistNotice
    if (status != null) item("playlist-status") { Text(stringResource(status)) }
    val list = model.playlists.firstOrNull { it.id == id }
    if (list == null) {
        item("playlist-new") {
            Button(onClick = { dialog(LocalPlaylistDialog.Name(null)) }, enabled = status == null) {
                Text(stringResource(R.string.playlists_new))
            }
        }
        if (status == null && model.playlists.isEmpty()) item("playlist-empty") {
            Panel(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(stringResource(R.string.playlists_empty), style = MaterialTheme.typography.titleMedium)
                    Text(stringResource(R.string.playlists_empty_hint), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        items(model.playlists, key = { "playlist:" + it.id.value }) { row ->
            OutlinedButton(onClick = { open(row.id) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(row.name, style = MaterialTheme.typography.titleMedium)
                    Text(stringResource(R.string.playlists_count, row.trackIds.size), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        return
    }
    val members = model.playlistMembers(list.id)
    item("playlist-heading") {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            TextButton(onClick = back) { Text(stringResource(R.string.playlists_back)) }
            Text(list.name, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
            if (members.any { it.track != null }) {
                Button(onClick = { play(list.id, null) }) {
                    Icon(Icons.Default.PlayArrow, null)
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.play))
                }
            }
            OutlinedButton(enabled = status == null, onClick = { dialog(LocalPlaylistDialog.Add(list.id)) }) {
                Text(stringResource(R.string.playlists_add))
            }
            TextButton(enabled = status == null, onClick = { dialog(LocalPlaylistDialog.Name(list.id)) }) {
                Text(stringResource(R.string.playlists_rename))
            }
            val unavailable = members.count { it.track == null }
            if (unavailable > 0) Text(stringResource(R.string.playlists_unavailable_count, unavailable))
        }
    }
    if (members.isEmpty()) item("playlist-no-tracks") { Text(stringResource(R.string.playlists_empty_detail)) }
    items(members, key = { "member:" + it.trackId.value }) { member ->
        val track = member.track
        val title = if (track == null) stringResource(R.string.playlists_unavailable_track) else model.displayTitle(track)
        Panel(Modifier.fillMaxWidth()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                if (track == null) {
                    Text(title, Modifier.weight(1f).padding(10.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    TextButton(onClick = { play(list.id, track.id) }, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
                        Icon(Icons.Default.PlayArrow, stringResource(R.string.play))
                        Spacer(Modifier.width(6.dp))
                        Column(Modifier.weight(1f)) {
                            Text(title)
                            model.tagsFor(track)?.credits?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                        }
                    }
                }
                IconButton(enabled = status == null, onClick = {
                    model.removePlaylistTrack(list.id, member.trackId) { _, issue ->
                        if (issue != null) model.notice = playlistIssueString(issue)
                    }
                }) {
                    Icon(Icons.Default.RemoveCircleOutline, stringResource(R.string.playlists_remove_track, title, list.name))
                }
            }
        }
    }
}

@Composable
internal fun LocalPlaylistDialogs(
    model: ListeningModel,
    dialog: LocalPlaylistDialog?,
    close: () -> Unit,
    created: (LocalPlaylistId) -> Unit,
) {
    when (dialog) {
        is LocalPlaylistDialog.Name -> key(dialog.id?.value) {
            val row = model.playlists.firstOrNull { it.id == dialog.id }
            if (dialog.id == null || row != null) PlaylistNameDialog(model, row, close, created)
        }
        is LocalPlaylistDialog.Add -> key(dialog.id.value) { PlaylistAddDialog(model, dialog.id, close) }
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
}
