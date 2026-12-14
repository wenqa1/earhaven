package com.earhaven.rebuild

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun LocalLyricsDialog(model: ListeningModel, track: Track, actualPositionMs: Long, close: () -> Unit) {
    val scope = rememberCoroutineScope()
    var pickedTarget by rememberSaveable { mutableStateOf<String?>(null) }
    var pickedEpoch by rememberSaveable { mutableStateOf<Long?>(null) }
    var document by remember(track.id) { mutableStateOf<LocalLyrics?>(null) }
    var pending by remember(track.id) { mutableStateOf(true) }
    var issue by remember(track.id) { mutableStateOf<Int?>(null) }
    var confirmation by remember(track.id) { mutableStateOf<Boolean?>(null) }
    var revision by remember { mutableIntStateOf(0) }
    val currentTrack by rememberUpdatedState(track.id)
    val chooser = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val target = pickedTarget?.let { LocalTrackId.parse(it) }
        val epoch = pickedEpoch
        pickedTarget = null
        pickedEpoch = null
        if (uri != null && target != null && epoch != null) {
            // Repository uses the ID captured when opening the chooser. UI results are also key-bound.
            scope.launch {
                if (currentTrack == target) pending = true
                val error = model.attachLyrics(target, uri, epoch)
                if (currentTrack == target) {
                    issue = error
                    if (error == null) revision++
                    else pending = false
                }
            }
        }
    }
    fun choose() {
        pickedTarget = track.id.value
        pickedEpoch = model.beginLyricsSelection()
        chooser.launch(arrayOf("text/plain", "text/*", "application/octet-stream"))
    }
    LaunchedEffect(track.id, revision) {
        pending = true
        try { document = model.readLyrics(track.id) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { issue = R.string.local_lyrics_failed }
        finally { pending = false }
    }

    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(R.string.local_lyrics_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                issue?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
                when (val result = document) {
                    null -> Text(stringResource(if (pending) R.string.loading else R.string.local_lyrics_empty))
                    is LocalLyrics.Plain -> {
                        Text(stringResource(R.string.local_lyrics_plain), style = MaterialTheme.typography.labelLarge)
                        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 300.dp)) {
                            itemsIndexed(result.lines) { _, line -> Text(if (line.isBlank()) " " else line) }
                        }
                    }
                    is LocalLyrics.Timed -> {
                        Text(stringResource(R.string.local_lyrics_synced), style = MaterialTheme.typography.labelLarge)
                        val active = activeLyricRange(result.cues, actualPositionMs)
                        val list = rememberLazyListState()
                        val currentDescription = stringResource(R.string.local_lyrics_current)
                        TextButton(
                            onClick = { active?.first?.let { scope.launch { list.scrollToItem(it) } } },
                            enabled = active != null, modifier = Modifier.heightIn(min = 48.dp),
                        ) { Text(stringResource(R.string.local_lyrics_follow)) }
                        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 285.dp), state = list, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            itemsIndexed(result.cues) { index, line ->
                                val isCurrent = active?.contains(index) == true
                                Text(if (line.text.isBlank()) " " else if (isCurrent) "›  ${line.text}" else line.text,
                                    modifier = Modifier.semantics { if (isCurrent) stateDescription = currentDescription },
                                    fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Normal,
                                    color = if (isCurrent) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
                if (!track.retained) Text(stringResource(R.string.local_lyrics_temporary))
                else if (!pending) {
                    if (document == null) Text(stringResource(R.string.local_lyrics_hint))
                    TextButton(onClick = { if (document != null) confirmation = true else choose() }, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(if (document == null) R.string.local_lyrics_add else R.string.local_lyrics_replace))
                    }
                    if (document != null) {
                        TextButton(onClick = { confirmation = false }, modifier = Modifier.heightIn(min = 48.dp)) {
                            Text(stringResource(R.string.local_lyrics_remove))
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = close) { Text(stringResource(R.string.local_lyrics_close)) } },
    )
    confirmation?.let { replace ->
        AlertDialog(
            onDismissRequest = { confirmation = null },
            title = { Text(stringResource(if (replace) R.string.local_lyrics_replace else R.string.local_lyrics_remove)) },
            text = { Text(stringResource(if (replace) R.string.local_lyrics_confirm_replace else R.string.local_lyrics_remove_note)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmation = null
                    if (replace) choose()
                    else {
                        val target = track.id
                        scope.launch {
                            val error = model.removeLyrics(target)
                            if (currentTrack == target) {
                                issue = error
                                if (error == null) revision++
                            }
                        }
                    }
                }) { Text(stringResource(if (replace) R.string.local_lyrics_replace else R.string.local_lyrics_remove)) }
            },
            dismissButton = { TextButton(onClick = { confirmation = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}
