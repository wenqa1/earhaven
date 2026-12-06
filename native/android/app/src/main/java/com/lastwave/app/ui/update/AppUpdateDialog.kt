package com.lastwave.app.ui.update

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.lastwave.app.R
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lastwave.app.data.update.AppUpdateManager
import com.lastwave.app.data.update.ReleaseAsset
import com.lastwave.app.data.update.UpdateDownload
import com.lastwave.app.data.update.UpdateInfo
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import javax.inject.Inject

@HiltViewModel
class AppUpdateDialogViewModel @Inject constructor(
    val manager: AppUpdateManager,
) : ViewModel() {
    val info = manager.updateInfo
}

@Composable
fun AppUpdateDialogHost(viewModel: AppUpdateDialogViewModel = hiltViewModel()) {
    val info by viewModel.info.collectAsStateWithLifecycle()
    val manager = viewModel.manager
    val showReleaseHistory by manager.releaseHistoryVisible.collectAsStateWithLifecycle()
    val download by manager.updateDownload.collectAsStateWithLifecycle()
    if (showReleaseHistory) {
        ReleaseHistorySheet(manager, info.currentVersion, download, manager::hideReleaseHistory)
        return
    }

    val asset = info.downloadAsset ?: return
    if (!info.showDialog || !info.isUpdateAvailable) return
    val context = LocalContext.current
    AppUpdateDialog(
        info = info,
        asset = asset,
        download = download.takeIf { it.asset == asset } ?: UpdateDownload(),
        canStartDownload = !download.isBusy || (download.asset == asset && download.progress != null),
        onUpdate = { manager.startUpdate(context, asset) },
        onCancelDownload = manager::cancelDownload,
        onViewHistory = manager::showReleaseHistory,
        onClose = { skipThisVersion ->
            if (download.asset == asset) manager.cancelDownload()
            if (skipThisVersion) manager.dismissUpdate(info.latestVersion)
            manager.hideDialog()
        },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AppUpdateDialog(
    info: UpdateInfo,
    asset: ReleaseAsset,
    download: UpdateDownload,
    canStartDownload: Boolean,
    onUpdate: () -> Unit,
    onCancelDownload: () -> Unit,
    onViewHistory: () -> Unit,
    onClose: (skipThisVersion: Boolean) -> Unit,
) {
    var skipThisVersion by rememberSaveable { mutableStateOf(false) }
    Dialog(
        onDismissRequest = { onClose(skipThisVersion) },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                // Phone width, or a comfortable dialog width on tablets.
                .widthIn(max = 560.dp),
        ) {
            Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.SystemUpdate, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(12.dp))
                    Column {
                        Text(stringResource(R.string.earhaven_update_arrived), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                        val latest = stringResource(R.string.earhaven_update_latest, info.latestVersion)
                        val current = info.currentVersion.takeIf(String::isNotBlank)?.let {
                            stringResource(R.string.earhaven_update_current, it)
                        }
                        Text(
                            listOfNotNull(latest, current, formatReleaseDate(info.publishedAt)).joinToString(" • "),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                if (info.releaseTitle.isNotBlank() && !info.releaseTitle.contains(info.latestVersion)) {
                    Text(info.releaseTitle, style = MaterialTheme.typography.titleSmall)
                }

                val fallbackNotes = stringResource(R.string.earhaven_update_no_notes)
                val notes = remember(info.releaseNotes, fallbackNotes) {
                    releaseNotesText(info.releaseNotes.ifBlank { fallbackNotes }, enableLinks = false)
                }
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        notes,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier
                            .heightIn(max = 340.dp)
                            .verticalScroll(rememberScrollState())
                            .padding(16.dp),
                    )
                }

                UpdateDownloadDetails(asset, download)

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = skipThisVersion, onCheckedChange = { skipThisVersion = it })
                    Text(stringResource(R.string.earhaven_update_skip_version), style = MaterialTheme.typography.bodyMedium)
                }

                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.End),
                ) {
                    TextButton(onClick = onViewHistory) { Text(stringResource(R.string.earhaven_releases_view_history)) }
                    TextButton(onClick = { onClose(skipThisVersion) }) { Text(stringResource(R.string.earhaven_update_later)) }
                    UpdateActionButton(
                        download = download,
                        enabled = canStartDownload,
                        onStart = onUpdate,
                        onCancel = onCancelDownload,
                        idleLabel = stringResource(R.string.earhaven_update_now),
                    )
                }
            }
        }
    }
}

@Composable
internal fun UpdateDownloadDetails(asset: ReleaseAsset, download: UpdateDownload) {
    Text(
        if (asset.sizeBytes > 0) "${asset.name}  •  ${formatBytes(asset.sizeBytes)}" else asset.name,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    download.progress?.let { progress ->
        LinearProgressIndicator(progress = { progress / 100f }, modifier = Modifier.fillMaxWidth())
    }
    download.error?.let { error ->
        Text(error, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
    }
}

@Composable
internal fun UpdateActionButton(
    download: UpdateDownload,
    enabled: Boolean,
    onStart: () -> Unit,
    onCancel: () -> Unit,
    idleLabel: String,
) {
    val progress = download.progress
    Button(
        onClick = if (progress != null) onCancel else onStart,
        enabled = enabled && !download.isInstalling,
    ) {
        Text(
            when {
                progress != null -> stringResource(R.string.earhaven_update_cancel_download, progress)
                download.isInstalling -> stringResource(R.string.earhaven_update_installing)
                download.readyToInstall -> stringResource(R.string.earhaven_update_install)
                else -> idleLabel
            },
        )
    }
}

private fun formatBytes(bytes: Long): String = when {
    bytes >= 1024L * 1024L -> "%.1f MB".format(bytes / (1024.0 * 1024.0))
    bytes >= 1024L -> "%.0f KB".format(bytes / 1024.0)
    else -> "$bytes B"
}

@Composable
internal fun formatReleaseDate(isoInstant: String): String? {
    val locale = LocalLocale.current.platformLocale
    return remember(isoInstant, locale) {
        runCatching {
            Instant.parse(isoInstant)
                .atZone(ZoneId.systemDefault())
                .format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale))
        }.getOrNull()
    }
}
