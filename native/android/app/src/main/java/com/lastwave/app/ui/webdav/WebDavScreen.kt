package com.lastwave.app.ui.webdav

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lastwave.app.R
import com.lastwave.app.data.webdav.WebDavProblem
import com.lastwave.app.ui.common.PredictiveBackScreen
import com.lastwave.app.ui.player.LocalMiniPlayerScrollClearance

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun WebDavScreen(onBack: () -> Unit, viewModel: WebDavViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var confirmRemoval by remember { mutableStateOf(false) }
    val back = {
        if (state.breadcrumbs.isEmpty()) onBack() else viewModel.goUp()
    }
    PredictiveBackScreen(onBack = back, enabled = !state.editing && !confirmRemoval) {
        Scaffold(topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.webdav_title)) },
                navigationIcon = {
                    IconButton(onClick = back, enabled = !state.busy || state.breadcrumbs.isEmpty()) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.storage_back))
                    }
                },
            )
        }) { inset ->
            Column(Modifier.fillMaxSize().padding(inset), horizontalAlignment = Alignment.CenterHorizontally) {
                LazyColumn(
                    modifier = Modifier.widthIn(max = 720.dp).fillMaxWidth(),
                    contentPadding = PaddingValues(bottom = LocalMiniPlayerScrollClearance.current + 20.dp),
                ) {
                    item {
                        AnimatedVisibility(state.busy) {
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                        }
                    }
                    if (state.address.isBlank() && state.folder == null && !state.busy) {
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
                    } else if (state.address.isNotBlank()) {
                        item {
                            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                                Text(
                                    state.breadcrumbs.lastOrNull()?.name ?: stringResource(R.string.webdav_root),
                                    style = MaterialTheme.typography.titleLarge,
                                )
                                if (state.breadcrumbs.isEmpty()) {
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                        FilledTonalButton(onClick = viewModel::edit, enabled = !state.busy) {
                                            Text(stringResource(R.string.webdav_edit))
                                        }
                                        TextButton(onClick = { confirmRemoval = true }, enabled = !state.busy) {
                                            Text(stringResource(R.string.webdav_remove))
                                        }
                                    }
                                }
                            }
                        }
                    }
                    val problem = state.problem
                    if (problem != null && !state.editing) {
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
                    items(entries, key = { it.url.toString() }, contentType = { it.isFolder }) { entry ->
                        ListItem(
                            headlineContent = { Text(entry.name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                            leadingContent = {
                                Icon(if (entry.isFolder) Icons.Filled.FolderOpen else Icons.Filled.MusicNote, null)
                            },
                            modifier = Modifier.clickable(enabled = !state.busy) { viewModel.open(entry) },
                        )
                    }
                }
            }
        }
    }

    if (state.editing) {
        WebDavConnectionDialog(state, viewModel::cancelEdit, viewModel::connect)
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

private fun WebDavProblem.messageRes(): Int = when (this) {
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
}
