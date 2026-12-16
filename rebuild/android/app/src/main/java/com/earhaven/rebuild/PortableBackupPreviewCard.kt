package com.earhaven.rebuild

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ContentResolver
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible

private sealed interface BackupPreviewSheet {
    data object Loading : BackupPreviewSheet
    data class Review(val review: PortableBackupReview) : BackupPreviewSheet
    data object PickerUnavailable : BackupPreviewSheet
}

@Composable
internal fun PortableBackupPreviewCard() {
    val resolver = LocalContext.current.contentResolver
    val scope = rememberCoroutineScope()
    // Neither picker state, URI nor result survives leaving Settings or recreation.
    var picking by remember { mutableStateOf(false) }
    var sheet by remember { mutableStateOf<BackupPreviewSheet?>(null) }
    var reading by remember { mutableStateOf<Job?>(null) }
    val dismiss = {
        reading?.cancel()
        reading = null
        sheet = null
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (!picking) return@rememberLauncherForActivityResult
        picking = false
        if (result.resultCode != Activity.RESULT_OK) return@rememberLauncherForActivityResult
        val uri = result.data?.data
        if (uri == null || uri.scheme != ContentResolver.SCHEME_CONTENT) {
            sheet = BackupPreviewSheet.Review(PortableBackupReview.Unavailable.Read)
            return@rememberLauncherForActivityResult
        }
        sheet = BackupPreviewSheet.Loading
        reading = scope.launch {
            val request = currentCoroutineContext()
            val review = runInterruptible(Dispatchers.IO) {
                readPortableBackupReview(open = { resolver.openInputStream(uri) }, checkActive = { request.ensureActive() })
            }
            request.ensureActive()
            sheet = BackupPreviewSheet.Review(review)
        }
    }

    Panel(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(stringResource(R.string.backup_preview_scope), color = MaterialTheme.colorScheme.onSurfaceVariant)
            FilledTonalButton(
                modifier = Modifier.heightIn(min = 48.dp),
                enabled = !picking && sheet == null,
                onClick = {
                    picking = true
                    try {
                        picker.launch(Intent(Intent.ACTION_GET_CONTENT).apply {
                            addCategory(Intent.CATEGORY_OPENABLE)
                            // Some providers label legacy JSON as plain text or binary. Validate the bytes, not the MIME.
                            type = "*/*"
                            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/json", "text/plain", "application/octet-stream"))
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        })
                    } catch (_: ActivityNotFoundException) {
                        picking = false
                        sheet = BackupPreviewSheet.PickerUnavailable
                    } catch (_: SecurityException) {
                        picking = false
                        sheet = BackupPreviewSheet.PickerUnavailable
                    }
                },
            ) { Text(stringResource(R.string.backup_preview_choose)) }
        }
    }

    sheet?.let { active ->
        AlertDialog(
            onDismissRequest = dismiss,
            title = {
                Text(stringResource(R.string.backup_preview_title), Modifier.semantics { heading() })
            },
            text = {
                Column(
                    Modifier.verticalScroll(rememberScrollState()).semantics { liveRegion = LiveRegionMode.Polite },
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    when (active) {
                        BackupPreviewSheet.Loading -> {
                            Text(stringResource(R.string.backup_preview_reading))
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                        }
                        BackupPreviewSheet.PickerUnavailable -> Text(stringResource(R.string.backup_preview_unavailable_picker))
                        is BackupPreviewSheet.Review -> BackupReviewContent(active.review)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = dismiss, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(if (active == BackupPreviewSheet.Loading) R.string.cancel else R.string.backup_preview_close))
                }
            },
        )
    }
}

@Composable
private fun BackupReviewContent(review: PortableBackupReview) {
    when (review) {
        is PortableBackupReview.Summary -> {
            Text(stringResource(when (review.format) {
                PortableMatchFormat.FULL_V10 -> R.string.backup_preview_v10
                PortableMatchFormat.FULL_V11 -> R.string.backup_preview_v11
                PortableMatchFormat.PLAYLIST_MIRROR_V4 -> R.string.backup_preview_mirror
            }), style = MaterialTheme.typography.titleSmall)
            Text(stringResource(R.string.backup_preview_custom, review.customPlaylists))
            if (review.skippedPlaylists > 0) {
                Text(stringResource(R.string.backup_preview_skipped, review.skippedPlaylists))
            }
            if (review.offlineSectionSupplied) {
                val playlists = review.offlinePlaylists
                val favorites = review.favoriteTracks
                Text(if (playlists == null) stringResource(R.string.backup_preview_offline_not_supplied)
                    else stringResource(R.string.backup_preview_offline, playlists))
                Text(if (favorites == null) stringResource(R.string.backup_preview_favorites_not_supplied)
                    else stringResource(R.string.backup_preview_favorites, favorites))
            } else {
                Text(stringResource(R.string.backup_preview_no_offline))
            }
            Text(stringResource(R.string.backup_preview_unchanged), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        is PortableBackupReview.Unavailable -> Text(stringResource(when (review) {
            PortableBackupReview.Unavailable.Read -> R.string.backup_preview_read_error
            PortableBackupReview.Unavailable.Unsupported -> R.string.backup_preview_unsupported
            PortableBackupReview.Unavailable.Invalid -> R.string.backup_preview_invalid
            PortableBackupReview.Unavailable.Limit -> R.string.backup_preview_limit
        }))
    }
}
