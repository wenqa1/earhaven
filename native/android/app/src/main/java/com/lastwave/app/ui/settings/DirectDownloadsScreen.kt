package com.lastwave.app.ui.settings

import android.content.ClipData
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.LifecycleStartEffect
import com.lastwave.app.R
import com.lastwave.app.data.download.DirectDownloadStatus
import com.lastwave.app.data.download.DirectDownloadTask
import com.lastwave.app.data.download.DirectMediaKind
import com.lastwave.app.ui.common.ExpressiveHeader
import com.lastwave.app.ui.common.GlassHeaderLayout
import com.lastwave.app.ui.common.PredictiveBackScreen
import com.lastwave.app.ui.common.adaptiveContentWidth
import com.lastwave.app.ui.player.LocalMiniPlayerScrollClearance

@Composable
internal fun DirectDownloadsScreen(
    onBack: () -> Unit,
    onConvertVideo: (Uri) -> Unit,
    onImportVideo: (String) -> Unit,
    viewModel: DirectDownloadsViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    LifecycleStartEffect(viewModel) {
        viewModel.observe()
        onStopOrDispose { viewModel.stopObserving() }
    }
    val context = LocalContext.current
    val keyboard = LocalSoftwareKeyboardController.current
    var url by rememberSaveable { mutableStateOf("") }
    var filename by rememberSaveable { mutableStateOf("") }
    var savingId by rememberSaveable { mutableStateOf<String?>(null) }
    var deletingId by rememberSaveable { mutableStateOf<String?>(null) }
    val savePicker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { uri ->
        val id = savingId
        savingId = null
        if (uri != null && id != null) viewModel.save(id, uri)
    }
    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            when (event) {
                DirectDownloadEvent.Enqueued -> { url = ""; filename = ""; keyboard?.hide() }
                is DirectDownloadEvent.Convert -> onConvertVideo(event.uri)
                is DirectDownloadEvent.ImportVideo -> onImportVideo(event.id)
                is DirectDownloadEvent.Save -> {
                    savingId = event.id
                    try { savePicker.launch(event.filename) } catch (_: Exception) {
                        savingId = null
                        viewModel.feedback(R.string.direct_download_action_failed)
                    }
                }
                is DirectDownloadEvent.Open -> try {
                    context.startActivity(Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(event.uri, event.mime)
                        clipData = ClipData.newRawUri("", event.uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    })
                } catch (_: Exception) { viewModel.feedback(R.string.direct_download_open_failed) }
            }
        }
    }
    PredictiveBackScreen(onBack = onBack) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            GlassHeaderLayout(
                modifier = Modifier.fillMaxSize().adaptiveContentWidth(maxWidth = 860.dp).imePadding(),
                header = { modifier, backdrop ->
                    ExpressiveHeader(stringResource(R.string.direct_download_title), modifier = modifier,
                        onBack = onBack, backdrop = backdrop)
                },
            ) { topInset ->
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = topInset + 14.dp,
                        bottom = LocalMiniPlayerScrollClearance.current + 28.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    item(key = "form") {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text(stringResource(R.string.direct_download_intro), style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                            OutlinedTextField(
                                value = url, onValueChange = { url = it }, modifier = Modifier.fillMaxWidth(),
                                label = { Text(stringResource(R.string.direct_download_url)) }, singleLine = true,
                                enabled = !state.submitting, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                                shape = RoundedCornerShape(16.dp),
                            )
                            OutlinedTextField(
                                value = filename, onValueChange = { filename = it.take(120) }, modifier = Modifier.fillMaxWidth(),
                                label = { Text(stringResource(R.string.direct_download_name)) }, singleLine = true,
                                enabled = !state.submitting, shape = RoundedCornerShape(16.dp),
                            )
                            Button(onClick = { viewModel.enqueue(url, filename) }, enabled = url.isNotBlank() && !state.submitting,
                                modifier = Modifier.fillMaxWidth()) {
                                if (state.submitting) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                                else Icon(Icons.Filled.Download, null, Modifier.padding(end = 8.dp).size(20.dp))
                                Text(stringResource(if (state.submitting) R.string.direct_download_working else R.string.direct_download_start))
                            }
                            val feedback = state.error ?: state.message
                            if (feedback != null) Text(stringResource(feedback), modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                                color = if (state.error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
                        }
                    }
                    item(key = "tasks") { Text(stringResource(R.string.direct_download_tasks), style = MaterialTheme.typography.titleMedium) }
                    if (state.loadFailed) item(key = "load_error") {
                        Column {
                            Text(stringResource(R.string.direct_download_load_failed), color = MaterialTheme.colorScheme.error)
                            TextButton(onClick = viewModel::observe) { Text(stringResource(R.string.direct_download_retry)) }
                        }
                    } else if (state.tasks.isEmpty()) item(key = "empty") {
                        Text(stringResource(R.string.direct_download_empty), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    items(state.tasks, key = { it.id }) { task ->
                        DirectDownloadCard(task, busy = state.busyId != null,
                            working = state.busyId == task.id, retryBlocked = state.retryBlockedId == task.id,
                            onCancel = { viewModel.cancel(task.id) },
                            onRetry = { viewModel.retry(task.id) }, onImport = { viewModel.importAudio(task.id) },
                            onPlay = { viewModel.importAudio(task.id, play = true) }, onOpen = { viewModel.open(task.id) },
                            onConvertVideo = { viewModel.convert(task.id) },
                            onImportVideo = { viewModel.openVideoImport(task.id) }, onSave = { viewModel.prepareSave(task.id) },
                            onDelete = { deletingId = task.id })
                    }
                }
            }
        }
    }
    if (deletingId != null) AlertDialog(
        onDismissRequest = { deletingId = null },
        title = { Text(stringResource(R.string.direct_download_delete)) },
        text = { Text(stringResource(R.string.direct_download_delete_message)) },
        confirmButton = { TextButton(onClick = { deletingId?.let(viewModel::remove); deletingId = null }) {
            Text(stringResource(R.string.direct_download_delete))
        } },
        dismissButton = { TextButton(onClick = { deletingId = null }) { Text(stringResource(android.R.string.cancel)) } },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DirectDownloadCard(
    task: DirectDownloadTask, busy: Boolean, working: Boolean, retryBlocked: Boolean,
    onCancel: () -> Unit, onRetry: () -> Unit, onImport: () -> Unit, onPlay: () -> Unit,
    onOpen: () -> Unit, onConvertVideo: () -> Unit, onImportVideo: () -> Unit, onSave: () -> Unit,
    onDelete: () -> Unit,
) {
    Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(if (task.media?.kind == DirectMediaKind.VIDEO) Icons.Filled.Videocam else Icons.Filled.MusicNote,
                    contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(24.dp))
                Column(Modifier.weight(1f)) {
                    Text(task.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(task.host, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (working) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
            }
            val label = when (task.status) {
                DirectDownloadStatus.QUEUED -> R.string.direct_download_queued
                DirectDownloadStatus.RUNNING -> R.string.direct_download_running
                DirectDownloadStatus.WAITING -> R.string.direct_download_waiting
                DirectDownloadStatus.COMPLETE -> if (task.imported) R.string.direct_download_imported else R.string.direct_download_complete
                DirectDownloadStatus.FAILED -> R.string.direct_download_failed
                DirectDownloadStatus.CANCELLED -> R.string.direct_download_cancelled
            }
            val context = LocalContext.current
            val size = android.text.format.Formatter.formatShortFileSize(context, task.bytes)
            val total = if (task.totalBytes > 0) " / ${android.text.format.Formatter.formatShortFileSize(context, task.totalBytes)}" else ""
            Text("${stringResource(label)} · $size$total",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (task.active) {
                if (task.totalBytes > 0) LinearProgressIndicator(
                    progress = { (task.bytes.toDouble() / task.totalBytes).toFloat().coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                else LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            task.error?.let { Text(stringResource(it), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            if (retryBlocked) {
                Text(
                    stringResource(R.string.direct_download_retry_already_active),
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                when (task.status) {
                    DirectDownloadStatus.QUEUED, DirectDownloadStatus.RUNNING, DirectDownloadStatus.WAITING ->
                        TextButton(onClick = onCancel, enabled = !busy) { Text(stringResource(R.string.direct_download_cancel)) }
                    DirectDownloadStatus.FAILED, DirectDownloadStatus.CANCELLED -> {
                        FilledTonalButton(onClick = onRetry, enabled = !busy) { Text(stringResource(R.string.direct_download_retry)) }
                    }
                    DirectDownloadStatus.COMPLETE -> {
                        if (task.media?.kind == DirectMediaKind.AUDIO) {
                            FilledTonalButton(onClick = onPlay, enabled = !busy) { Text(stringResource(R.string.direct_download_play)) }
                            if (!task.imported) TextButton(onClick = onImport, enabled = !busy) { Text(stringResource(R.string.direct_download_import)) }
                        } else {
                            if (task.media?.canImportVideo == true) {
                                FilledTonalButton(onClick = onImportVideo, enabled = !busy) {
                                    Text(stringResource(if (task.imported) R.string.local_video_reimport else R.string.direct_download_import))
                                }
                            }
                            if (task.media?.canConvertToMp3 == true) {
                                TextButton(onClick = onConvertVideo, enabled = !busy) {
                                    Text(stringResource(R.string.direct_download_convert))
                                }
                            }
                            TextButton(onClick = onOpen, enabled = !busy) { Text(stringResource(R.string.direct_download_open)) }
                        }
                        TextButton(onClick = onSave, enabled = !busy) { Text(stringResource(R.string.direct_download_save)) }
                    }
                }
                if (!task.active) TextButton(onClick = onDelete, enabled = !busy) { Text(stringResource(R.string.direct_download_delete)) }
            }
        }
    }
}
