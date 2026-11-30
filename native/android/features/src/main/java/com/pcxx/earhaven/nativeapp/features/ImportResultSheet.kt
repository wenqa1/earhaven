package com.pcxx.earhaven.nativeapp.features

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.pcxx.earhaven.nativeapp.domain.ImportItem
import com.pcxx.earhaven.nativeapp.domain.ImportOutcome
import com.pcxx.earhaven.nativeapp.domain.ImportReport

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ImportResultSheet(
    report: ImportReport,
    actionsEnabled: Boolean,
    pickerError: String?,
    onRetry: () -> Unit,
    onRefreshLibrary: () -> Unit,
    onClose: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val windowSize = LocalWindowInfo.current.containerDpSize
    val listState = key(report.batchId) { rememberLazyListState() }
    ModalBottomSheet(
        onDismissRequest = onClose,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = colors.surface,
        dragHandle = null,
        contentWindowInsets = { WindowInsets.safeDrawing },
    ) {
        BoxWithConstraints(
            Modifier.fillMaxWidth()
                .heightIn(max = windowSize.height * 0.9f)
                .padding(horizontal = 16.dp, vertical = 4.dp),
        ) {
            val retryInList = maxHeight < 240.dp
            Column(Modifier.fillMaxWidth()) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        stringResource(R.string.import_result_title),
                        modifier = Modifier.weight(1f).semantics { heading() },
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                    SymbolButton(PlayerSymbol.Close, stringResource(R.string.import_result_close), onClose)
                }
                HorizontalDivider(color = colors.outlineVariant)
                LazyColumn(
                    Modifier.weight(1f, fill = false).fillMaxWidth(),
                    state = listState,
                    contentPadding = PaddingValues(vertical = 8.dp),
                ) {
                    item(key = "summary") {
                        Text(
                            stringResource(R.string.import_result_summary, report.imported, report.duplicates, report.failed),
                            modifier = Modifier.padding(bottom = 8.dp),
                            color = colors.onSurfaceVariant,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                    if (report.libraryRefreshFailed) {
                        item(key = "library-refresh-error") {
                            Column(Modifier.fillMaxWidth()) {
                                Text(
                                    stringResource(R.string.import_library_refresh_failed),
                                    color = colors.error,
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                                TextButton(
                                    onClick = onRefreshLibrary,
                                    enabled = actionsEnabled,
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) {
                                    Text(stringResource(R.string.import_library_refresh))
                                }
                            }
                        }
                    }
                    items(report.items) { item -> ImportResultRow(item) }
                    if (report.failed > 0 && retryInList) {
                        item(key = "retry-controls") { ImportRetryControls(actionsEnabled, pickerError, onRetry) }
                    }
                }
                if (report.failed > 0 && !retryInList) {
                    ImportRetryControls(actionsEnabled, pickerError, onRetry)
                }
            }
        }
    }
}

@Composable
private fun ImportRetryControls(enabled: Boolean, pickerError: String?, onRetry: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth()) {
        HorizontalDivider(color = colors.outlineVariant)
        if (pickerError != null) {
            Text(
                pickerError,
                modifier = Modifier.padding(top = 4.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite },
                color = colors.error,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        TextButton(
            onClick = onRetry,
            enabled = enabled,
            modifier = Modifier.align(Alignment.End).heightIn(min = 48.dp),
        ) {
            Text(stringResource(R.string.import_result_reselect))
        }
    }
}

@Composable
private fun ImportResultRow(item: ImportItem) {
    val colors = MaterialTheme.colorScheme
    val outcome = item.outcome
    val status = outcome.importOutcomeLabel()
    val statusColor = when {
        outcome.failed -> colors.error
        outcome == ImportOutcome.Duplicate -> colors.onSurfaceVariant
        else -> colors.primary
    }
    HorizontalDivider(color = colors.outlineVariant)
    Column(
        Modifier.fillMaxWidth().padding(vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(item.name, style = MaterialTheme.typography.bodyLarge)
        Text(stringResource(status), color = statusColor, style = MaterialTheme.typography.bodyMedium)
    }
}

internal fun ImportOutcome.importOutcomeLabel(): Int = when (this) {
    ImportOutcome.Imported -> R.string.import_item_imported
    ImportOutcome.Restored -> R.string.import_item_restored
    ImportOutcome.Duplicate -> R.string.import_item_duplicate
    ImportOutcome.PermissionDenied -> R.string.import_item_permission_denied
    ImportOutcome.ReadFailed -> R.string.import_item_read_failed
    ImportOutcome.EmptyFile -> R.string.import_item_empty_file
    ImportOutcome.InvalidAudio -> R.string.import_item_invalid_audio
    ImportOutcome.NoAudio -> R.string.import_item_no_audio
    ImportOutcome.TranscodeFailed -> R.string.import_item_transcode_failed
    ImportOutcome.SaveFailed -> R.string.import_item_save_failed
}
