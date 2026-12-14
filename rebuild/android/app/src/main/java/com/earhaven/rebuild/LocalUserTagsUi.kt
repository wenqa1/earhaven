package com.earhaven.rebuild

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import java.util.UUID

@Composable
internal fun LocalUserTagsDialog(model: ListeningModel, track: Track, close: () -> Unit) {
    val snapshot = model.userTagSnapshot
    val focus = LocalFocusManager.current
    val available = model.tracks.any { it.id == track.id && it.retained }
    val title = model.displayTitle(track)
    var draft by remember(track.id) { mutableStateOf("") }
    var rename by remember(track.id) { mutableStateOf<LocalUserTagId?>(null) }
    var busy by remember(track.id) { mutableStateOf(false) }
    var error by remember(track.id) { mutableStateOf<Int?>(null) }
    val readOnly = !available || model.userTagsUnavailable
    LaunchedEffect(track.id) { model.loadUserTags() }

    fun perform(operation: LocalTagEdit, clearDraft: Boolean) {
        if (busy || readOnly) return
        busy = true
        error = null
        model.editUserTags(operation) { result ->
            busy = false
            when (result) {
                is UserTagStoreResult.Accepted -> if (clearDraft) { draft = ""; rename = null }
                is UserTagStoreResult.Rejected -> error = message(result.issue)
                UserTagStoreResult.Unavailable -> error = R.string.user_tags_storage
            }
        }
    }

    AlertDialog(
        onDismissRequest = { if (!busy) close() },
        title = { Text(stringResource(R.string.user_tags_title)) },
        text = {
            Column(Modifier.fillMaxWidth().heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
                if (!available) Text(stringResource(R.string.user_tags_not_retained))
                if (model.userTagsLoading) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                if (model.userTagsUnavailable) Text(stringResource(R.string.user_tags_storage))
                if (snapshot != null) {
                    val membership = snapshot.tracks[track.id]?.tagIds.orEmpty()
                    if (snapshot.tags.isEmpty()) Text(stringResource(R.string.user_tags_empty))
                    for (tag in snapshot.tags) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Row(
                                Modifier.weight(1f).heightIn(min = 48.dp).toggleable(
                                    value = tag.id in membership, enabled = !busy && !readOnly, role = Role.Checkbox,
                                    onValueChange = { checked ->
                                        perform(LocalTagEdit.SetMembership(tag.id, listOf(track.id), checked), false)
                                    },
                                ), verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Checkbox(checked = tag.id in membership, onCheckedChange = null)
                                Text(tag.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                            TextButton(enabled = !busy && !readOnly, onClick = {
                                rename = tag.id
                                draft = tag.name
                                error = null
                            }) { Text(stringResource(R.string.user_tags_rename)) }
                        }
                    }
                    if (!readOnly) {
                        HorizontalDivider()
                        OutlinedTextField(
                            value = draft,
                            onValueChange = { draft = it.take(321); error = null },
                            label = { Text(stringResource(R.string.user_tags_name)) },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
                            enabled = !busy,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        val editing = rename
                        Button(enabled = !busy && draft.isNotBlank(), onClick = {
                            val action = if (editing == null) LocalTagEdit.Create(LocalUserTagId(UUID.randomUUID()), draft)
                            else LocalTagEdit.Rename(editing, draft)
                            perform(action, true)
                        }) { Text(stringResource(if (editing == null) R.string.user_tags_create else R.string.user_tags_save)) }
                        if (editing != null) {
                            TextButton(enabled = !busy, onClick = { rename = null; draft = ""; error = null }) {
                                Text(stringResource(R.string.cancel))
                            }
                        }
                    }
                }
                error?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(enabled = !busy, onClick = close) { Text(stringResource(R.string.playlists_done)) }
        },
    )
}

@StringRes
private fun message(issue: LocalTagIssue): Int = when (issue) {
    LocalTagIssue.InvalidName -> R.string.user_tags_invalid_name
    LocalTagIssue.DuplicateName -> R.string.user_tags_duplicate
    LocalTagIssue.TrackNotRetained -> R.string.user_tags_not_retained
    LocalTagIssue.Capacity -> R.string.user_tags_capacity
    else -> R.string.user_tags_retry
}
