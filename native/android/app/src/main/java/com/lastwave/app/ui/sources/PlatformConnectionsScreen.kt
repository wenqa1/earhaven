package com.lastwave.app.ui.sources

import android.content.ContentResolver
import android.content.Intent
import android.provider.DocumentsContract
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.FolderShared
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.lastwave.app.R
import com.lastwave.app.data.accounts.MusicAccountProvider
import com.lastwave.app.ui.common.ExpressiveGroup
import com.lastwave.app.ui.common.ExpressiveHeader
import com.lastwave.app.ui.common.GlassHeaderLayout
import com.lastwave.app.ui.common.GroupIconBadge
import com.lastwave.app.ui.common.GroupPosition
import com.lastwave.app.ui.common.adaptiveContentWidth
import com.lastwave.app.ui.common.groupShape
import com.lastwave.app.ui.common.safeDrawingBottomPadding
import com.lastwave.app.ui.common.safeHorizontalContentPadding
import com.lastwave.app.ui.player.LocalMiniPlayerScrollClearance
import com.lastwave.app.ui.player.QualityGlyphs
import com.lastwave.app.ui.playlist.LocalMusicHubViewModel
import com.lastwave.app.ui.theme.headerLiquidGlass
import com.lastwave.app.ui.theme.isLiquidGlassBackdropSupported
import com.lastwave.app.ui.theme.liquidGlassSource
import com.lastwave.app.ui.theme.rememberLayerBackdrop

@Composable
internal fun PlatformConnectionsEntry(onClick: () -> Unit) {
    PlatformConnectionRow(
        PlatformConnection(
            R.string.platform_connections_title,
            R.string.platform_connections_summary,
            Icons.Filled.CloudSync,
            onClick,
        ),
        GroupPosition.SINGLE,
    )
}

@Composable
internal fun PlatformConnectionsScreen(
    onBack: () -> Unit,
    onOpenWebDav: () -> Unit,
    onOpenSpotify: () -> Unit,
    onOpenYouTube: () -> Unit,
    onOpenFnMusic: () -> Unit,
    viewModel: LocalMusicHubViewModel = hiltViewModel(),
) {
    var accountProvider by rememberSaveable { mutableStateOf<MusicAccountProvider?>(null) }
    var showSmbPickerInfo by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    val smbFolderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            val hasReadGrant = uri.scheme == ContentResolver.SCHEME_CONTENT &&
                DocumentsContract.isTreeUri(uri) &&
                runCatching {
                    context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }.isSuccess
            if (hasReadGrant) viewModel.addFolder(uri)
            val message = if (hasReadGrant && uri in viewModel.folders.value) {
                R.string.platform_connections_smb_added
            } else {
                R.string.platform_connections_smb_not_added
            }
            Toast.makeText(context, message, Toast.LENGTH_LONG).show()
        }
    }
    val providers = listOf(
        PlatformConnection(R.string.platform_account_netease, R.string.platform_connections_account_playlists, Icons.Filled.MusicNote) {
            accountProvider = MusicAccountProvider.NETEASE
        },
        PlatformConnection(R.string.platform_account_qq, R.string.platform_connections_account_playlists, Icons.Filled.LibraryMusic) {
            accountProvider = MusicAccountProvider.QQ
        },
        PlatformConnection(R.string.webdav_header_title, R.string.platform_connections_webdav, Icons.Filled.Cloud, onOpenWebDav),
        PlatformConnection(R.string.platform_connections_smb, R.string.platform_connections_smb_picker, Icons.Filled.FolderShared) {
            showSmbPickerInfo = true
        },
        PlatformConnection(R.string.platform_connections_spotify_title, R.string.platform_connections_spotify, QualityGlyphs.Spotify, onOpenSpotify),
        PlatformConnection(R.string.platform_connections_youtube, R.string.platform_connections_youtube_sub, Icons.Filled.PlayCircle, onOpenYouTube),
        PlatformConnection(R.string.platform_connections_fn_music, R.string.fn_music_settings_description, Icons.Filled.Storage, onOpenFnMusic),
    )
    GlassHeaderLayout(
        modifier = Modifier.fillMaxSize(),
        header = { headerModifier, backdrop ->
            ExpressiveHeader(
                title = stringResource(R.string.platform_connections_title),
                modifier = headerModifier,
                backdrop = backdrop,
                onBack = onBack,
                titleMaxLines = 2,
                titleStyle = MaterialTheme.typography.titleMedium,
                floating = true,
            )
        },
    ) { topInset ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().safeHorizontalContentPadding(),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = 16.dp + topInset,
                bottom = 24.dp + safeDrawingBottomPadding() + LocalMiniPlayerScrollClearance.current,
            ),
        ) {
            item {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                    val shape = RoundedCornerShape(28.dp)
                    val colors = MaterialTheme.colorScheme
                    val backdrop = if (isLiquidGlassBackdropSupported()) rememberLayerBackdrop() else null
                    Box(Modifier.adaptiveContentWidth(maxWidth = 760.dp).fillMaxWidth()) {
                        if (backdrop != null) {
                            Box(Modifier.matchParentSize().clip(shape).liquidGlassSource(backdrop).background(
                                Brush.linearGradient(listOf(colors.primaryContainer, colors.surface, colors.tertiaryContainer)),
                            ))
                        }
                        ExpressiveGroup(
                            rowCount = providers.size,
                            modifier = Modifier.fillMaxWidth().then(
                                if (backdrop != null) Modifier.headerLiquidGlass(backdrop, shape) else Modifier,
                            ),
                        ) { index, position ->
                            PlatformConnectionRow(providers[index], position, glass = backdrop != null)
                        }
                    }
                }
            }
        }
    }

    accountProvider?.let { provider ->
        MusicAccountSheet(provider = provider, onDismiss = { accountProvider = null })
    }
    if (showSmbPickerInfo) {
        AlertDialog(
            onDismissRequest = { showSmbPickerInfo = false },
            title = { Text(stringResource(R.string.platform_connections_smb)) },
            text = { Text(stringResource(R.string.platform_connections_smb_picker_info)) },
            confirmButton = {
                TextButton(onClick = {
                    showSmbPickerInfo = false
                    runCatching { smbFolderPicker.launch(null) }.onFailure {
                        Toast.makeText(context, R.string.toast_no_picker, Toast.LENGTH_LONG).show()
                    }
                }) {
                    Text(stringResource(R.string.local_choose_folder))
                }
            },
            dismissButton = {
                TextButton(onClick = { showSmbPickerInfo = false }) {
                    Text(stringResource(R.string.common_cancel))
                }
            },
        )
    }
}

private class PlatformConnection(
    @StringRes val titleRes: Int,
    @StringRes val subtitleRes: Int,
    val icon: ImageVector,
    val onClick: (() -> Unit)? = null,
)

@Composable
private fun PlatformConnectionRow(provider: PlatformConnection, position: GroupPosition, glass: Boolean = false) {
    val action = provider.onClick
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = groupShape(position),
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = if (glass) 0.18f else 1f),
    ) {
        ListItem(
            modifier = if (action == null) {
                Modifier.semantics(mergeDescendants = true) {}
            } else {
                Modifier.clickable(role = Role.Button, onClick = action)
            },
            headlineContent = { Text(stringResource(provider.titleRes)) },
            supportingContent = { Text(stringResource(provider.subtitleRes)) },
            leadingContent = {
                GroupIconBadge(
                    provider.icon,
                    container = if (action == null) MaterialTheme.colorScheme.surfaceContainerHighest
                        else MaterialTheme.colorScheme.secondaryContainer,
                    tint = if (action == null) MaterialTheme.colorScheme.onSurfaceVariant
                        else MaterialTheme.colorScheme.onSecondaryContainer,
                )
            },
            trailingContent = if (action == null) null else ({
                Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = null)
            }),
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        )
    }
}
