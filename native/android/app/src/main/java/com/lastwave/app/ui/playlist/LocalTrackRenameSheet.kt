package com.lastwave.app.ui.playlist

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.lastwave.app.R
import com.lastwave.app.data.generate.GeneratedTrack
import com.lastwave.app.ui.common.LiquidGlassBottomSheet

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LocalTrackRenameSheet(
    track: GeneratedTrack,
    onDismiss: () -> Unit,
    onSave: suspend (String, String) -> Unit,
) {
    var title by rememberSaveable(track.url) { mutableStateOf(track.name) }
    val edit = rememberLocalLibraryEditState()
    LiquidGlassBottomSheet(onDismissRequest = { if (!edit.saving) onDismiss() }) {
        Column(
            Modifier.widthIn(max = 560.dp).fillMaxWidth().align(Alignment.CenterHorizontally)
                .verticalScroll(rememberScrollState()).padding(start = 22.dp, end = 22.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(R.string.local_track_rename), style = MaterialTheme.typography.titleLarge)
            OutlinedTextField(
                value = title,
                onValueChange = { title = it.take(180) },
                label = { Text(stringResource(R.string.local_track_display_name)) },
                supportingText = { Text(stringResource(R.string.local_track_rename_details)) },
                enabled = !edit.saving,
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.align(Alignment.End)) {
                TextButton(onClick = onDismiss, enabled = !edit.saving) { Text(stringResource(R.string.common_cancel)) }
                Button(
                    onClick = { edit.launch(onSaved = onDismiss) { onSave(track.url, title.trim()) } },
                    enabled = !edit.saving && title.trim().isNotEmpty() && title.trim() != track.name && title.none { it.isISOControl() },
                ) { Text(stringResource(R.string.common_save)) }
            }
        }
    }
}
