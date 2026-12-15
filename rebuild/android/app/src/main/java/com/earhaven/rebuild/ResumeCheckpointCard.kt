package com.earhaven.rebuild

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.util.Locale

@Composable
internal fun ResumeCheckpointCard(model: ListeningModel) {
    val saved = model.checkpointOffer
    val staged = model.stagedCheckpoint
    var confirming by remember { mutableStateOf(false) }
    Panel(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.resume_heading), Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleMedium)
            if (saved != null) {
                model.checkpointName(saved)?.let { Text(it, maxLines = 3, overflow = TextOverflow.Ellipsis) }
                val seconds = saved.positionMs / 1_000
                val cue = String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60)
                Text(stringResource(R.string.resume_position, cue), style = MaterialTheme.typography.bodySmall)
                Text(stringResource(R.string.resume_count, staged?.orderedIds?.size ?: saved.orderedIds.size),
                    style = MaterialTheme.typography.bodySmall)
                if (staged == null) {
                    Text(stringResource(R.string.resume_paused))
                    HomeGlassAction(onClick = model::stageCheckpoint, primary = true, enabled = !model.checkingCheckpoint,
                        modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(if (model.checkingCheckpoint) R.string.loading else R.string.resume_restore))
                    }
                } else {
                    val missing = saved.orderedIds.size - staged.orderedIds.size
                    Text(stringResource(R.string.resume_ready))
                    if (missing > 0) Text(stringResource(R.string.resume_missing, missing))
                    HomeGlassAction(onClick = { model.playStagedCheckpoint() }, primary = true, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(if (missing > 0) R.string.resume_available else R.string.play))
                    }
                }
                TextButton(onClick = { confirming = true }, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.resume_discard))
                }
            }
            model.checkpointIssue?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
    if (confirming) {
        AlertDialog(onDismissRequest = { confirming = false },
            title = { Text(stringResource(R.string.resume_discard)) },
            text = { Text(stringResource(R.string.resume_discard_note)) },
            confirmButton = {
                TextButton(onClick = { confirming = false; model.discardCheckpointOffer() }) {
                    Text(stringResource(R.string.resume_discard))
                }
            },
            dismissButton = { TextButton(onClick = { confirming = false }) { Text(stringResource(R.string.cancel)) } })
    }
}
