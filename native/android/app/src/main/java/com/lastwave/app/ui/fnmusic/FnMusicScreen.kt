package com.lastwave.app.ui.fnmusic

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForwardIos
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.automirrored.outlined.QueueMusic
import androidx.compose.material.icons.filled.Logout
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.outlined.QueuePlayNext
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lastwave.app.R
import com.lastwave.app.data.fnmusic.FnMusicProblem
import com.lastwave.app.data.fnmusic.fnMusicUsesCleartext
import com.lastwave.app.ui.common.ExpressiveHeader
import com.lastwave.app.ui.common.GlassHeaderLayout
import com.lastwave.app.ui.common.PredictiveBackScreen
import com.lastwave.app.ui.common.adaptiveContentWidth
import com.lastwave.app.ui.common.safeHorizontalContentPadding
import com.lastwave.app.ui.player.LocalMiniPlayerScrollClearance
import com.lastwave.app.ui.player.MiniPlayerAwareSnackbarHost
import com.lastwave.app.ui.player.formatTime
import kotlinx.coroutines.flow.collectLatest

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FnMusicScreen(onBack: () -> Unit, viewModel: FnMusicViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val title = stringResource(R.string.fn_music_title)
    val unknownArtist = stringResource(R.string.earhaven_unknown_artist)
    val castMessage = stringResource(R.string.fn_music_cast_unsupported)
    val queueFailedMessage = stringResource(R.string.fn_music_queue_failed)
    val sessionExpiredMessage = stringResource(R.string.fn_music_session_expired)
    val retryLabel = stringResource(R.string.fn_music_retry)
    val snackbar = remember { SnackbarHostState() }
    val bottomInset = WindowInsets.navigationBars.union(WindowInsets.displayCutout)
        .asPaddingValues().calculateBottomPadding()
    val miniPlayerInset = LocalMiniPlayerScrollClearance.current
    var confirmSignOut by remember { mutableStateOf(false) }

    LaunchedEffect(viewModel, castMessage) {
        viewModel.castUnsupported.collectLatest { snackbar.showSnackbar(castMessage) }
    }

    LaunchedEffect(viewModel, queueFailedMessage, sessionExpiredMessage, retryLabel) {
        viewModel.queueFailure.collectLatest { failure ->
            val expired = failure.problem == FnMusicProblem.AUTH
            val result = snackbar.showSnackbar(
                message = if (expired) sessionExpiredMessage else queueFailedMessage,
                actionLabel = if (expired) null else retryLabel,
                withDismissAction = true,
                duration = SnackbarDuration.Long,
            )
            if (result == SnackbarResult.ActionPerformed) viewModel.retryQueue()
        }
    }

    val back: () -> Unit = {
        if (!viewModel.backToPlaylists()) onBack()
    }
    PredictiveBackScreen(onBack = back, enabled = !confirmSignOut) {
        GlassHeaderLayout(
            modifier = Modifier.fillMaxSize(),
            header = { modifier, backdrop ->
                ExpressiveHeader(
                    title = title,
                    subtitle = state.connection?.displayName?.takeIf { state.signedIn && it.isNotBlank() },
                    onBack = back,
                    modifier = modifier,
                    backdrop = backdrop,
                    titleStyle = MaterialTheme.typography.titleLarge,
                ) {
                    if (state.signedIn) {
                        IconButton(onClick = viewModel::refresh, enabled = !state.busy) {
                            Icon(Icons.Filled.Refresh, stringResource(R.string.fn_music_refresh))
                        }
                    }
                    if (state.connection != null) {
                        IconButton(onClick = { confirmSignOut = true }, enabled = !state.busy) {
                            Icon(Icons.Filled.Logout, stringResource(R.string.fn_music_sign_out))
                        }
                    }
                }
            },
        ) { topInset ->
            Box(
                modifier = Modifier.fillMaxSize()
                    .consumeWindowInsets(PaddingValues(bottom = bottomInset))
                    .imePadding()
                    .safeHorizontalContentPadding(),
                contentAlignment = Alignment.TopCenter,
            ) {
                key(state.connection?.id, state.authExpired, state.libraryView) {
                    LazyColumn(
                        modifier = Modifier.adaptiveContentWidth(maxWidth = 720.dp).fillMaxSize(),
                        contentPadding = PaddingValues(
                            start = 16.dp,
                            top = topInset + 16.dp,
                            end = 16.dp,
                            bottom = 20.dp + miniPlayerInset + bottomInset,
                        ),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        val failure = state.failure
                        if (!state.signedIn) {
                            if (state.operation != FnMusicOperation.RESTORE) {
                                item(key = "login") {
                                    FnMusicLoginForm(
                                        initialAddress = state.connection?.address.orEmpty(),
                                        authExpired = state.authExpired,
                                        busy = state.busy,
                                        blockedByStorage = failure?.problem == FnMusicProblem.STORAGE &&
                                            failure.operation == FnMusicOperation.RESTORE,
                                        failure = failure?.takeIf { it.operation == FnMusicOperation.SIGN_IN },
                                        onSignIn = viewModel::signIn,
                                    )
                                }
                            }
                            if (state.busy) {
                                item(key = "login_progress") { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                            }
                            if (failure != null && failure.operation != FnMusicOperation.SIGN_IN) {
                                item(key = "login_error") {
                                    FnMusicFailureNotice(failure.problem, onRetry = viewModel::retry)
                                    if (state.connection == null &&
                                        failure.problem == FnMusicProblem.STORAGE &&
                                        failure.operation != FnMusicOperation.SIGN_OUT
                                    ) {
                                        TextButton(onClick = { confirmSignOut = true }) {
                                            Text(stringResource(R.string.fn_music_clear_session))
                                        }
                                    }
                                }
                            }
                        } else {
                            item(key = "library") {
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    FilterChip(
                                        selected = state.libraryView == FnMusicLibraryView.AllTracks,
                                        onClick = viewModel::showAllTracks,
                                        enabled = !state.busy,
                                        label = { Text(stringResource(R.string.fn_music_all_tracks)) },
                                    )
                                    FilterChip(
                                        selected = state.libraryView != FnMusicLibraryView.AllTracks,
                                        onClick = viewModel::showPlaylists,
                                        enabled = !state.busy,
                                        label = { Text(stringResource(R.string.fn_music_playlists)) },
                                    )
                                }
                            }
                            if (state.busy && state.operation != FnMusicOperation.NEXT_PAGE) {
                                item(key = "library_progress") { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                            }
                            if (failure != null && failure.operation != FnMusicOperation.NEXT_PAGE) {
                                item(key = "library_error") {
                                    FnMusicFailureNotice(failure.problem, onRetry = viewModel::retry)
                                }
                            }
                            when (val libraryView = state.libraryView) {
                                FnMusicLibraryView.Playlists -> {
                                    val playlists = state.playlists.orEmpty()
                                    if (playlists.isEmpty() && !state.busy && failure == null) {
                                        item(key = "empty_playlists") { FnMusicEmptyText(R.string.fn_music_no_playlists) }
                                    }
                                    items(playlists, key = { "playlist-${it.id}" }) { playlist ->
                                        FnMusicListRow(
                                            title = playlist.name,
                                            subtitle = null,
                                            icon = Icons.AutoMirrored.Filled.QueueMusic,
                                            enabled = !state.busy,
                                            onClick = { viewModel.openPlaylist(playlist) },
                                            trailing = { Icon(Icons.AutoMirrored.Filled.ArrowForwardIos, null, Modifier.size(16.dp)) },
                                        )
                                    }
                                }
                                else -> {
                                    if (libraryView is FnMusicLibraryView.PlaylistTracks) {
                                        item(key = "playlist_name") {
                                            Text(
                                                libraryView.playlist.name,
                                                style = MaterialTheme.typography.headlineSmall,
                                                modifier = Modifier.padding(vertical = 6.dp).semantics { heading() },
                                            )
                                        }
                                    }
                                    if (state.tracks.isEmpty() && !state.busy && failure == null) {
                                        item(key = "empty_tracks") { FnMusicEmptyText(R.string.fn_music_no_tracks) }
                                    }
                                    itemsIndexed(state.tracks, key = { index, track -> "track-$index-${track.id}" }) { index, track ->
                                        val artist = track.artist.ifBlank { unknownArtist }
                                        var queueMenuOpen by remember(track.id) { mutableStateOf(false) }
                                        FnMusicListRow(
                                            title = track.title,
                                            subtitle = listOfNotNull(artist, track.album).joinToString(" · "),
                                            icon = Icons.Filled.MusicNote,
                                            enabled = !state.busy,
                                            onClick = { viewModel.play(index, track, title, unknownArtist) },
                                            trailing = {
                                                val duration = track.durationMs
                                                if (duration != null && duration > 0) {
                                                    Text(formatTime(duration), style = MaterialTheme.typography.labelMedium)
                                                } else {
                                                    Icon(Icons.Filled.PlayArrow, null)
                                                }
                                            },
                                            menu = {
                                                Box {
                                                    IconButton(
                                                        onClick = { queueMenuOpen = true },
                                                        enabled = !state.busy,
                                                    ) {
                                                        Icon(
                                                            Icons.Filled.MoreVert,
                                                            stringResource(R.string.fn_music_track_options),
                                                        )
                                                    }
                                                    DropdownMenu(
                                                        expanded = queueMenuOpen,
                                                        onDismissRequest = { queueMenuOpen = false },
                                                    ) {
                                                        DropdownMenuItem(
                                                            text = { Text(stringResource(R.string.local_play_next)) },
                                                            leadingIcon = {
                                                                Icon(Icons.Outlined.QueuePlayNext, contentDescription = null)
                                                            },
                                                            onClick = {
                                                                queueMenuOpen = false
                                                                viewModel.playNext(track, unknownArtist)
                                                            },
                                                        )
                                                        DropdownMenuItem(
                                                            text = { Text(stringResource(R.string.local_add_queue)) },
                                                            leadingIcon = {
                                                                Icon(Icons.AutoMirrored.Outlined.QueueMusic, contentDescription = null)
                                                            },
                                                            onClick = {
                                                                queueMenuOpen = false
                                                                viewModel.addToQueue(track, unknownArtist)
                                                            },
                                                        )
                                                    }
                                                }
                                            },
                                        )
                                    }
                                    if (state.nextPage != null) {
                                        item(key = "next_page") {
                                            when {
                                                state.operation == FnMusicOperation.NEXT_PAGE ->
                                                    LinearProgressIndicator(Modifier.fillMaxWidth())
                                                failure?.operation == FnMusicOperation.NEXT_PAGE ->
                                                    FnMusicFailureNotice(failure.problem, onRetry = viewModel::retry)
                                                else -> OutlinedButton(
                                                    onClick = viewModel::loadMore,
                                                    enabled = !state.busy,
                                                    modifier = Modifier.fillMaxWidth(),
                                                ) {
                                                    Text(stringResource(R.string.fn_music_load_more))
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                MiniPlayerAwareSnackbarHost(
                    hostState = snackbar,
                    modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = bottomInset),
                )
            }
        }
    }

    if (confirmSignOut) {
        val hasConnection = state.connection != null
        val action = stringResource(if (hasConnection) R.string.fn_music_sign_out else R.string.fn_music_clear_session)
        AlertDialog(
            onDismissRequest = { confirmSignOut = false },
            title = { Text(if (hasConnection) stringResource(R.string.fn_music_sign_out_title) else action) },
            text = { Text(stringResource(R.string.fn_music_sign_out_message)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmSignOut = false
                    viewModel.signOut()
                }) { Text(action) }
            },
            dismissButton = {
                TextButton(onClick = { confirmSignOut = false }) { Text(stringResource(R.string.common_cancel)) }
            },
        )
    }
}

@Composable
private fun FnMusicLoginForm(
    initialAddress: String,
    authExpired: Boolean,
    busy: Boolean,
    blockedByStorage: Boolean,
    failure: FnMusicFailure?,
    onSignIn: (String, String, String) -> Unit,
) {
    var address by remember(initialAddress) { mutableStateOf(initialAddress) }
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    val cleartextAddress = remember(address) { fnMusicUsesCleartext(address) }
    val focusManager = LocalFocusManager.current
    val enabled = !busy && !blockedByStorage

    fun submit() {
        if (!enabled || address.isBlank() || username.isBlank() || password.isEmpty()) return
        val enteredPassword = password
        password = ""
        focusManager.clearFocus()
        onSignIn(address, username, enteredPassword)
    }

    Surface(
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                stringResource(R.string.fn_music_connect_description),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (authExpired) {
                Text(stringResource(R.string.fn_music_session_expired), color = MaterialTheme.colorScheme.error)
            }
            if (failure != null) {
                Text(stringResource(failure.problem.messageRes()), color = MaterialTheme.colorScheme.error)
            }
            OutlinedTextField(
                value = address,
                onValueChange = { address = it },
                label = { Text(stringResource(R.string.fn_music_server_address)) },
                supportingText = if (cleartextAddress) {
                    { Text(stringResource(R.string.fn_music_http_hint)) }
                } else {
                    null
                },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
                enabled = enabled,
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = username,
                onValueChange = { username = it },
                label = { Text(stringResource(R.string.fn_music_username)) },
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Next),
                enabled = enabled,
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = password,
                onValueChange = { password = it },
                label = { Text(stringResource(R.string.fn_music_password)) },
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { submit() }),
                enabled = enabled,
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Button(
                onClick = ::submit,
                enabled = enabled && address.isNotBlank() && username.isNotBlank() && password.isNotEmpty(),
                modifier = Modifier.align(Alignment.End),
            ) {
                Text(stringResource(R.string.fn_music_sign_in))
            }
        }
    }
}

@Composable
private fun FnMusicListRow(
    title: String,
    subtitle: String?,
    icon: ImageVector,
    enabled: Boolean,
    onClick: () -> Unit,
    trailing: @Composable () -> Unit,
    menu: (@Composable () -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    val supportingContent: (@Composable () -> Unit)? = if (subtitle != null) {
        { Text(subtitle, maxLines = 2, overflow = TextOverflow.Ellipsis) }
    } else null
    ListItem(
        headlineContent = { Text(title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        supportingContent = supportingContent,
        leadingContent = {
            Surface(
                modifier = Modifier.size(42.dp),
                shape = RoundedCornerShape(12.dp),
                color = colors.secondaryContainer,
                contentColor = colors.onSecondaryContainer,
            ) {
                Box(contentAlignment = Alignment.Center) { Icon(icon, contentDescription = null) }
            }
        },
        trailingContent = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                trailing()
                menu?.invoke()
            }
        },
        colors = ListItemDefaults.colors(containerColor = colors.surfaceContainerLow),
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
    )
}

@Composable
private fun FnMusicEmptyText(textRes: Int) {
    Text(
        stringResource(textRes),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(vertical = 16.dp),
    )
}

@Composable
private fun FnMusicFailureNotice(problem: FnMusicProblem, onRetry: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = colors.errorContainer,
        contentColor = colors.onErrorContainer,
    ) {
        Column(Modifier.padding(start = 16.dp, top = 12.dp, end = 16.dp)) {
            Text(stringResource(problem.messageRes()), style = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = onRetry, modifier = Modifier.align(Alignment.End)) {
                Text(stringResource(R.string.fn_music_retry), color = colors.onErrorContainer)
            }
        }
    }
}

private fun FnMusicProblem.messageRes(): Int = when (this) {
    FnMusicProblem.ADDRESS -> R.string.fn_music_error_address
    FnMusicProblem.AUTH -> R.string.fn_music_error_auth
    FnMusicProblem.NETWORK -> R.string.fn_music_error_network
    FnMusicProblem.SERVER -> R.string.fn_music_error_server
    FnMusicProblem.STORAGE -> R.string.fn_music_error_storage
}
