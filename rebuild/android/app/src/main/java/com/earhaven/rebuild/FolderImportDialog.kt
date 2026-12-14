package com.earhaven.rebuild

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

@Composable
internal fun FolderImportDialogs(model: ListeningModel) {
    if (model.folderScanning) {
        AlertDialog(onDismissRequest = model::dismissFolderReview,
            title = { Text(stringResource(R.string.folder_scanning)) },
            text = { LinearProgressIndicator() },
            confirmButton = { TextButton(onClick = model::dismissFolderReview) { Text(stringResource(R.string.cancel)) } })
    } else model.folderReview?.let { review ->
        val (already, capacity) = model.folderCounts(review)
        val known = model.isKnownFolder(review)
        val found = review.preview.audio.size
        val available = review.preview.ending != FolderPreview.Ending.Unavailable
        val canAdd = available && found > already && capacity > 0
        AlertDialog(
            onDismissRequest = model::dismissFolderReview,
            title = { Text(stringResource(R.string.folder_review)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.folder_scope))
                    Text(stringResource(R.string.folder_found, found))
                    if (already > 0) Text(stringResource(R.string.folder_existing, already))
                    if (found > already) Text(stringResource(R.string.folder_capacity, capacity))
                    when (review.preview.ending) {
                        FolderPreview.Ending.Unavailable -> Text(stringResource(R.string.folder_unavailable))
                        FolderPreview.Ending.Limited -> Text(stringResource(R.string.folder_limited))
                        FolderPreview.Ending.Complete -> if (found == 0) Text(stringResource(R.string.folder_empty))
                    }
                    if (model.folderCommitting) LinearProgressIndicator()
                }
            },
            confirmButton = {
                TextButton(onClick = model::confirmFolderReview,
                    enabled = !model.folderCommitting && (canAdd || (known && available)),
                    modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(if (canAdd) R.string.folder_import else R.string.folder_reconnect))
                }
            },
            dismissButton = {
                TextButton(onClick = model::dismissFolderReview, enabled = !model.folderCommitting) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }
}
