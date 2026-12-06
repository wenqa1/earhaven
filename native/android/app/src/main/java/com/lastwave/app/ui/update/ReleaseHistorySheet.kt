package com.lastwave.app.ui.update

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.lastwave.app.R
import com.lastwave.app.data.update.AppRelease
import com.lastwave.app.data.update.AppUpdateManager
import com.lastwave.app.data.update.ReleaseAsset
import com.lastwave.app.data.update.UpdateDownload
import com.lastwave.app.ui.common.LiquidGlassBottomSheet
import kotlinx.coroutines.CancellationException

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ReleaseHistorySheet(
    manager: AppUpdateManager,
    currentVersion: String,
    download: UpdateDownload,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    var attempt by remember { mutableIntStateOf(0) }
    var releases by remember { mutableStateOf<Result<List<AppRelease>>?>(null) }
    LaunchedEffect(manager, attempt) {
        releases = try {
            Result.success(manager.loadReleaseHistory())
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Result.failure(error)
        }
    }

    LiquidGlassBottomSheet(onDismissRequest = onDismiss) { glass ->
        Row(
            Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.earhaven_releases_sub), style = MaterialTheme.typography.titleLarge)
                Text(
                    stringResource(R.string.earhaven_update_current, currentVersion),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            IconButton(onClick = onDismiss) {
                Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.common_close))
            }
        }
        val result = releases
        val entries = result?.getOrNull()
        if (entries.isNullOrEmpty()) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 32.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (result == null) CircularProgressIndicator()
                Text(
                    text = stringResource(
                        when {
                            result == null -> R.string.earhaven_releases_loading
                            result.isFailure -> R.string.earhaven_releases_error
                            else -> R.string.earhaven_releases_empty
                        },
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (result?.isFailure == true) {
                    TextButton(onClick = {
                        releases = null
                        attempt++
                    }) {
                        Text(stringResource(R.string.earhaven_releases_retry))
                    }
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxWidth().heightIn(max = 600.dp),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(entries, key = AppRelease::tag) { release ->
                    val asset = manager.installableAsset(release, currentVersion)
                    ReleaseCard(
                        release = release,
                        asset = asset,
                        showUnavailable = asset == null && !release.isPrerelease &&
                            manager.isNewerVersion(release.tag, currentVersion),
                        download = download,
                        glass = glass,
                        onDownload = { manager.startReleaseUpdate(context, release) },
                        onCancel = manager::cancelDownload,
                    )
                }
            }
        }
    }
}

@Composable
private fun ReleaseCard(
    release: AppRelease,
    asset: ReleaseAsset?,
    showUnavailable: Boolean,
    download: UpdateDownload,
    glass: Boolean,
    onDownload: () -> Unit,
    onCancel: () -> Unit,
) {
    val title = release.title.ifBlank { release.tag }
    val detail = listOfNotNull(
        release.tag.takeUnless { title.contains(it) },
        formatReleaseDate(release.publishedAt),
        if (release.isPrerelease) stringResource(R.string.earhaven_releases_prerelease) else null,
    ).joinToString(" • ")
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = if (glass) 0.72f else 1f),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            if (detail.isNotEmpty()) {
                Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            val noNotes = stringResource(R.string.earhaven_update_no_notes)
            val notes = remember(release.notes, noNotes) {
                releaseNotesText(release.notes.ifBlank { noNotes }, enableLinks = false)
            }
            Text(notes, style = MaterialTheme.typography.bodyMedium)
            if (asset != null) {
                val transfer = download.takeIf { it.asset == asset } ?: UpdateDownload()
                UpdateDownloadDetails(asset, transfer)
                UpdateActionButton(
                    download = transfer,
                    enabled = !download.isBusy || transfer.progress != null,
                    onStart = onDownload,
                    onCancel = onCancel,
                    idleLabel = stringResource(R.string.earhaven_releases_download_install),
                )
            } else if (showUnavailable) {
                Text(
                    stringResource(R.string.earhaven_releases_no_verified_apk),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
