package com.lastwave.app.ui.webdav

import android.util.Log
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.VideoFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lastwave.app.BuildConfig
import com.lastwave.app.R
import com.lastwave.app.data.webdav.WebDavEntryKind
import com.lastwave.app.data.webdav.WebDavProblem
import com.lastwave.app.ui.common.ExpressiveHeader
import com.lastwave.app.ui.common.GlassHeaderLayout
import com.lastwave.app.ui.common.PredictiveBackScreen
import com.lastwave.app.ui.common.safeDrawingBottomPadding
import com.lastwave.app.ui.common.safeHorizontalContentPadding
import com.lastwave.app.ui.player.LocalMiniPlayerScrollClearance

private const val TAG = "WebDavScreen"

@Composable
internal fun WebDavScreen(
    onBack: () -> Unit,
    onConvertVideo: (String) -> Unit,
    onImportVideo: (String) -> Unit,
    viewModel: WebDavViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    if (BuildConfig.DEBUG) {
        LaunchedEffect(state.busy, state.interactionLocked) {
            Log.d(
                TAG,
                "rows enabled=${!state.interactionLocked} busy=${state.busy} locked=${state.interactionLocked}",
            )
        }
    }
    var confirmRemoval by remember { mutableStateOf(false) }
    var showActions by remember { mutableStateOf(false) }
    val playlist = state.playlist
    val playlistTitle = playlist?.name ?: stringResource(R.string.webdav_playlist_title)
    val directoryName = state.breadcrumbs.lastOrNull()?.name ?: playlistTitle.takeIf { playlist != null }
    val headerTitle = stringResource(R.string.webdav_header_title)
    val back = {
        if (state.breadcrumbs.isEmpty()) onBack() else viewModel.goUp()
    }
    PredictiveBackScreen(onBack = back, enabled = !state.editing && !state.renaming && !confirmRemoval) {
        GlassHeaderLayout(
            modifier = Modifier.fillMaxSize(),
            header = { modifier, backdrop ->
                ExpressiveHeader(
                    title = headerTitle,
                    onBack = back,
                    modifier = modifier,
                    backdrop = backdrop,
                    titleStyle = MaterialTheme.typography.titleLarge,
                ) {
                    if (playlist != null) {
                        IconButton(onClick = viewModel::refresh, enabled = !state.busy) {
                            Icon(Icons.Filled.Refresh, stringResource(R.string.webdav_refresh))
                        }
                    }
                    if (playlist != null && state.breadcrumbs.isEmpty()) {
                        IconButton(onClick = { showActions = true }, enabled = !state.busy) {
                            Icon(Icons.Filled.MoreVert, stringResource(R.string.webdav_playlist_actions))
                        }
                        DropdownMenu(expanded = showActions, onDismissRequest = { showActions = false }) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.webdav_rename_playlist)) },
                                onClick = {
                                    showActions = false
                                    viewModel.editPlaylistName()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.webdav_edit)) },
                                onClick = {
                                    showActions = false
                                    viewModel.edit()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.webdav_remove)) },
                                onClick = {
                                    showActions = false
                                    confirmRemoval = true
                                },
                            )
                        }
                    }
                }
            },
        ) { topInset ->
            Box(
                Modifier.fillMaxSize().safeHorizontalContentPadding(),
                contentAlignment = Alignment.TopCenter,
            ) {
                LazyColumn(
                    modifier = Modifier.widthIn(max = 720.dp).fillMaxWidth(),
                    contentPadding = PaddingValues(
                        top = topInset,
                        bottom = LocalMiniPlayerScrollClearance.current + safeDrawingBottomPadding() + 20.dp,
                    ),
                ) {
                    item {
                        AnimatedVisibility(state.busy) {
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                        }
                    }
                    if (directoryName != null) {
                        item {
                            Text(
                                directoryName,
                                style = MaterialTheme.typography.headlineSmall,
                                modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp)
                                    .semantics { heading() },
                            )
                        }
                    }
                    if (playlist == null && !state.busy) {
                        item {
                            Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                Icon(Icons.Filled.CloudSync, null, tint = MaterialTheme.colorScheme.primary)
                                Text(stringResource(R.string.webdav_connect_description))
                                Button(onClick = viewModel::edit) { Text(stringResource(R.string.webdav_connect)) }
                                if (state.problem == WebDavProblem.STORAGE) {
                                    TextButton(onClick = { confirmRemoval = true }) {
                                        Text(stringResource(R.string.webdav_remove))
                                    }
                                }
                            }
                        }
                    }
                    val folder = state.folder
                    if (folder?.entries?.any { it.kind == WebDavEntryKind.AUDIO } == true) {
                        item {
                            FilledTonalButton(
                                onClick = viewModel::playAll,
                                enabled = !state.busy,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                            ) {
                                Text(stringResource(R.string.feed_play_all))
                            }
                        }
                    }
                    val problem = state.problem
                    if (problem != null && !state.editing && !state.renaming) {
                        item {
                            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                                Text(stringResource(problem.messageRes()), color = MaterialTheme.colorScheme.error)
                                TextButton(onClick = viewModel::refresh, enabled = !state.busy) {
                                    Text(stringResource(R.string.webdav_retry))
                                }
                            }
                        }
                    }
                    val entries = state.folder?.entries.orEmpty()
                    if (state.folder != null && entries.isEmpty() && !state.busy && problem == null) {
                        item {
                            Text(stringResource(R.string.webdav_empty), Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    items(entries, key = { it.url.toString() }, contentType = { it.kind }) { entry ->
                        val canPlayAudio = entry.kind == WebDavEntryKind.VIDEO_WITH_AUDIO_PLAYBACK
                        var showVideoActions by remember(entry.url) { mutableStateOf(false) }
                        // Folder taps stay available during a background refresh (the tap
                        // supersedes it) but not while another folder load is running.
                        val rowEnabled = if (entry.kind == WebDavEntryKind.FOLDER) {
                            !state.interactionLocked
                        } else {
                            !state.busy
                        }
                        ListItem(
                            headlineContent = { Text(entry.name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                            supportingContent = if (entry.canConvertVideo) {
                                { Text(stringResource(R.string.webdav_video_import)) }
                            } else null,
                            leadingContent = {
                                Icon(when (entry.kind) {
                                    WebDavEntryKind.FOLDER -> Icons.Filled.FolderOpen
                                    WebDavEntryKind.AUDIO -> Icons.Filled.MusicNote
                                    WebDavEntryKind.VIDEO -> Icons.Filled.VideoFile
                                    WebDavEntryKind.VIDEO_WITH_AUDIO_PLAYBACK -> Icons.Filled.AudioFile
                                }, null)
                            },
                            trailingContent = if (entry.canConvertVideo) {
                                {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        if (canPlayAudio) {
                                            IconButton(onClick = { viewModel.open(entry) }, enabled = !state.busy) {
                                                Icon(Icons.Filled.PlayArrow, stringResource(R.string.webdav_play_file, entry.name))
                                            }
                                        }
                                        Box {
                                            IconButton(
                                                onClick = { showVideoActions = true },
                                                enabled = !state.busy,
                                            ) {
                                                Icon(
                                                    Icons.Filled.MoreVert,
                                                    stringResource(R.string.webdav_video_actions, entry.name),
                                                )
                                            }
                                            DropdownMenu(
                                                expanded = showVideoActions,
                                                onDismissRequest = { showVideoActions = false },
                                            ) {
                                                DropdownMenuItem(
                                                    text = { Text(stringResource(R.string.webdav_video_convert)) },
                                                    enabled = !state.busy,
                                                    onClick = {
                                                        showVideoActions = false
                                                        viewModel.videoReference(entry)?.let(onConvertVideo)
                                                    },
                                                )
                                                DropdownMenuItem(
                                                    text = { Text(stringResource(R.string.webdav_video_import)) },
                                                    enabled = !state.busy,
                                                    onClick = {
                                                        showVideoActions = false
                                                        viewModel.videoReference(entry)?.let(onImportVideo)
                                                    },
                                                )
                                            }
                                        }
                                    }
                                }
                            } else if (canPlayAudio) {
                                {
                                    IconButton(onClick = { viewModel.open(entry) }, enabled = !state.busy) {
                                        Icon(Icons.Filled.PlayArrow, stringResource(R.string.webdav_play_file, entry.name))
                                    }
                                }
                            } else null,
                            modifier = Modifier.clickable(enabled = rowEnabled, role = Role.Button) {
                                if (BuildConfig.DEBUG) {
                                    Log.d(
                                        TAG,
                                        "row.tap kind=${entry.kind} enabled=$rowEnabled " +
                                            "busy=${state.busy} locked=${state.interactionLocked}",
                                    )
                                }
                                if (entry.canConvertVideo) viewModel.videoReference(entry)?.let(onImportVideo)
                                else viewModel.open(entry)
                            },
                        )
                    }
                }
            }
        }
    }

    if (state.editing) {
        WebDavConnectionDialog(state, viewModel::cancelEdit, viewModel::connect)
    }
    if (state.renaming && playlist != null) {
        var name by remember(playlist.connectionId) { mutableStateOf(playlistTitle) }
        AlertDialog(
            onDismissRequest = { if (!state.busy) viewModel.cancelPlaylistRename() },
            title = { Text(stringResource(R.string.webdav_rename_playlist)) },
            text = {
                Column(
                    Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it.take(120) },
                        label = { Text(stringResource(R.string.webdav_playlist_name)) },
                        singleLine = true,
                        enabled = !state.busy,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    state.problem?.let { Text(stringResource(it.messageRes()), color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = {
                TextButton(onClick = { viewModel.renamePlaylist(name) }, enabled = !state.busy && name.isNotBlank()) {
                    Text(stringResource(R.string.common_save))
                }
            },
            dismissButton = {
                TextButton(onClick = viewModel::cancelPlaylistRename, enabled = !state.busy) {
                    Text(stringResource(R.string.common_cancel))
                }
            },
        )
    }
    if (confirmRemoval) {
        AlertDialog(
            onDismissRequest = { confirmRemoval = false },
            title = { Text(stringResource(R.string.webdav_remove)) },
            text = { Text(stringResource(R.string.webdav_remove_description)) },
            confirmButton = {
                TextButton(onClick = { confirmRemoval = false; viewModel.removeConnection() }) {
                    Text(stringResource(R.string.common_delete))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmRemoval = false }) { Text(stringResource(R.string.common_cancel)) }
            },
        )
    }
}

@Composable
private fun WebDavConnectionDialog(
    state: WebDavUiState,
    onDismiss: () -> Unit,
    onConnect: (String, String, String) -> Unit,
) {
    var address by remember { mutableStateOf(state.address) }
    var username by remember { mutableStateOf(state.username) }
    var password by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = { if (!state.busy) onDismiss() },
        title = { Text(stringResource(R.string.webdav_edit)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = address,
                    onValueChange = { address = it },
                    label = { Text(stringResource(R.string.webdav_address)) },
                    supportingText = { Text(stringResource(R.string.webdav_fnos_folder_hint)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    singleLine = true,
                    enabled = !state.busy,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = username,
                    onValueChange = { username = it },
                    label = { Text(stringResource(R.string.webdav_username)) },
                    singleLine = true,
                    enabled = !state.busy,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text(stringResource(R.string.webdav_password)) },
                    supportingText = if (state.address.isNotBlank()) {
                        { Text(stringResource(R.string.webdav_password_hint)) }
                    } else null,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    enabled = !state.busy,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                state.problem?.let { Text(stringResource(it.messageRes()), color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            Button(onClick = { onConnect(address, username, password) }, enabled = !state.busy && address.isNotBlank()) {
                Text(stringResource(R.string.webdav_test_and_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !state.busy) { Text(stringResource(R.string.common_cancel)) }
        },
    )
}

internal fun WebDavProblem.messageRes(): Int = when (this) {
    WebDavProblem.ADDRESS -> R.string.webdav_bad_address
    WebDavProblem.HTTPS -> R.string.webdav_https_required
    WebDavProblem.AUTH -> R.string.webdav_auth_error
    WebDavProblem.FOLDER -> R.string.webdav_folder_error
    WebDavProblem.DIRECTORY_TOO_LARGE -> R.string.webdav_directory_too_large
    WebDavProblem.CONNECTION -> R.string.webdav_connection_error
    WebDavProblem.TLS -> R.string.webdav_tls_error
    WebDavProblem.STORAGE -> R.string.webdav_storage_error
    WebDavProblem.PLAYBACK -> R.string.webdav_playback_error
    WebDavProblem.CAST -> R.string.webdav_cast_error
    WebDavProblem.VIDEO_DOWNLOAD -> R.string.webdav_video_download_failed
    WebDavProblem.VIDEO_STORAGE -> R.string.webdav_video_storage_failed
}
