package com.lastwave.app.ui.videoimport

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.lastwave.app.R
import com.lastwave.app.data.videoimport.VideoAudioSource
import com.lastwave.app.data.videoimport.VideoCoverFrame
import com.lastwave.app.ui.common.PredictiveBackScreen
import com.lastwave.app.ui.player.LocalMiniPlayerScrollClearance
import com.lastwave.app.ui.settings.formatDuration

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun VideoAudioImportScreen(onBack: () -> Unit, initialUri: android.net.Uri? = null,
    viewModel: VideoAudioImportViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    LaunchedEffect(initialUri) { initialUri?.let(viewModel::loadInitialVideoOnce) }
    val videoPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(viewModel::loadVideo)
    }
    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        uri?.let(viewModel::loadPhoto)
    }
    val exportPicker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("audio/mpeg")) { uri ->
        uri?.let(viewModel::export)
    }
    val pickVideo = { videoPicker.launch(arrayOf("video/*")) }
    val canGoBack = !state.step.busy || state.step == ImportStep.READING
    val back = {
        if (state.step == ImportStep.CONVERTING) viewModel.cancel()
        else if (canGoBack) onBack()
    }
    PredictiveBackScreen(onBack = back) {
        Scaffold(topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.video_audio_title)) },
                navigationIcon = {
                    IconButton(onClick = back, enabled = canGoBack || state.step == ImportStep.CONVERTING) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.storage_back))
                    }
                },
            )
        }) { insets ->
            Box(Modifier.fillMaxSize().padding(insets), contentAlignment = Alignment.TopCenter) {
                Column(
                    Modifier.widthIn(max = 620.dp).fillMaxWidth().verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp)
                        .padding(top = 12.dp, bottom = LocalMiniPlayerScrollClearance.current + 24.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    val feedback = state.error ?: state.message
                    if (feedback != null) {
                        Text(
                            stringResource(feedback),
                            color = if (state.error == null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    }
                    val video = state.video
                    val result = state.result
                    when {
                        result != null -> {
                            Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = RoundedCornerShape(20.dp)) {
                                Row(Modifier.fillMaxWidth().padding(14.dp),
                                    horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Surface(Modifier.size(64.dp), shape = RoundedCornerShape(12.dp),
                                        color = MaterialTheme.colorScheme.secondaryContainer) {
                                        if (result.artworkUrl != null) {
                                            AsyncImage(model = result.artworkUrl, contentDescription = null, contentScale = ContentScale.Crop)
                                        } else Box(contentAlignment = Alignment.Center) { Icon(Icons.Filled.MusicNote, null) }
                                    }
                                    Column(Modifier.weight(1f)) {
                                        Text(result.name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                        val resultLabel = if (video == null) R.string.video_audio_reused else R.string.video_audio_saved
                                        Text(stringResource(resultLabel), color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                            }
                            Button(onClick = { viewModel.play(); onBack() }, modifier = Modifier.fillMaxWidth(), enabled = !state.step.busy) {
                                Text(stringResource(R.string.video_audio_play))
                            }
                            FilledTonalButton(
                                onClick = { exportPicker.launch(exportName(result.name)) },
                                modifier = Modifier.fillMaxWidth(), enabled = !state.step.busy,
                            ) { Text(stringResource(R.string.video_audio_export)) }
                            TextButton(onClick = pickVideo, enabled = !state.step.busy) {
                                Text(stringResource(R.string.video_audio_select_another))
                            }
                            if (state.step == ImportStep.EXPORTING) Progress(R.string.video_audio_exporting)
                        }
                        video == null -> {
                            Text(stringResource(R.string.video_audio_intro), color = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (state.step == ImportStep.READING) Progress(R.string.video_audio_reading)
                            else Button(onClick = pickVideo, modifier = Modifier.fillMaxWidth()) {
                                Text(stringResource(R.string.video_audio_select))
                            }
                        }
                        else -> {
                            Text(video.title, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            if (video.durationMs > 0) Text(formatDuration(video.durationMs), color = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (state.step == ImportStep.CONVERTING || state.step == ImportStep.CANCELLING || state.step == ImportStep.SAVING) {
                                ConversionProgress(state, viewModel::cancel)
                            } else {
                                CoverOptions(
                                    video = video, cover = state.cover, enabled = state.step == ImportStep.READY,
                                    onFrame = viewModel::selectFrame, onFrameAt = viewModel::loadFrame,
                                    onAutomatic = viewModel::selectSuggestedCover,
                                    onPhoto = { photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                                )
                                if (state.step == ImportStep.LOADING_COVER) Progress(R.string.video_audio_reading_cover)
                                Button(onClick = viewModel::convert, enabled = !state.step.busy, modifier = Modifier.fillMaxWidth()) {
                                    Text(stringResource(R.string.video_audio_convert))
                                }
                                TextButton(onClick = pickVideo, enabled = !state.step.busy) {
                                    Text(stringResource(R.string.video_audio_select_another))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CoverOptions(
    video: VideoAudioSource,
    cover: CoverSelection?,
    enabled: Boolean,
    onFrame: (VideoCoverFrame) -> Unit,
    onFrameAt: (Long) -> Unit,
    onAutomatic: () -> Unit,
    onPhoto: () -> Unit,
) {
    val label = when {
        cover == null -> stringResource(R.string.video_audio_no_cover)
        cover.automatic -> stringResource(R.string.video_audio_auto_cover)
        cover.timeMs != null -> stringResource(R.string.video_audio_frame, formatDuration(cover.timeMs))
        else -> stringResource(R.string.video_audio_photo_cover)
    }
    Text(label, style = MaterialTheme.typography.titleMedium)
    if (cover != null) Surface(
        Modifier.fillMaxWidth().aspectRatio(16f / 9f), shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Image(cover.bitmap.asImageBitmap(), null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
    }
    if (video.frames.size > 1) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            video.frames.forEach { frame ->
                val selected = cover?.bitmap === frame.bitmap
                Surface(
                    Modifier.weight(1f).aspectRatio(16f / 9f)
                        .selectable(selected, enabled, Role.RadioButton) { onFrame(frame) },
                    shape = RoundedCornerShape(10.dp),
                    border = if (selected) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null,
                ) {
                    Image(frame.bitmap.asImageBitmap(), stringResource(R.string.video_audio_frame, formatDuration(frame.timeMs)),
                        modifier = Modifier.fillMaxSize().padding(2.dp), contentScale = ContentScale.Crop)
                }
            }
        }
    }
    if (video.durationMs > 1L) {
        val frameCd = stringResource(R.string.video_audio_choose_frame)
        var time by remember(video.uri, cover?.timeMs) { mutableFloatStateOf((cover?.timeMs ?: video.durationMs / 2).toFloat()) }
        Text(stringResource(R.string.video_audio_choose_frame_at, formatDuration(time.toLong())))
        Slider(
            value = time,
            onValueChange = { time = it },
            valueRange = 0f..(video.durationMs - 1L).toFloat(),
            enabled = enabled,
            onValueChangeFinished = { onFrameAt(time.toLong()) },
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = frameCd },
        )
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilledTonalButton(onClick = onPhoto, enabled = enabled, modifier = Modifier.weight(1f)) {
            Text(stringResource(R.string.video_audio_choose_photo))
        }
        if (video.suggestedFrame != null) TextButton(onClick = onAutomatic, enabled = enabled, modifier = Modifier.weight(1f)) {
            Text(stringResource(R.string.video_audio_auto_cover))
        }
    }
}

@Composable
private fun ConversionProgress(state: VideoAudioImportState, onCancel: () -> Unit) {
    when (state.step) {
        ImportStep.SAVING -> Progress(R.string.video_audio_saving)
        ImportStep.CANCELLING -> Progress(R.string.video_audio_cancelling)
        else -> {
            if ((state.video?.durationMs ?: 0L) > 0) {
                Text(stringResource(R.string.video_audio_progress, state.progress))
                LinearProgressIndicator(progress = { state.progress / 100f }, modifier = Modifier.fillMaxWidth())
            } else Progress(R.string.video_audio_converting)
            TextButton(onClick = onCancel) { Text(stringResource(R.string.common_cancel)) }
        }
    }
}

@Composable
private fun Progress(label: Int) {
    Text(stringResource(label))
    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
}

private fun exportName(title: String): String = title.map { if (it in "\\/:*?\"<>|") '_' else it }
    .joinToString("").trim(' ', '.').ifBlank { "EarHaven" } + ".mp3"
