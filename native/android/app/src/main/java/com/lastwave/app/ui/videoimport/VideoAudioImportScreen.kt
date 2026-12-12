package com.lastwave.app.ui.videoimport

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.VideoFile
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import com.lastwave.app.data.webdav.WEBDAV_SCHEME
import com.lastwave.app.ui.common.ExpressiveHeader
import com.lastwave.app.ui.common.GlassHeaderLayout
import com.lastwave.app.ui.common.PredictiveBackScreen
import com.lastwave.app.ui.common.safeDrawingBottomPadding
import com.lastwave.app.ui.common.safeHorizontalContentPadding
import com.lastwave.app.ui.player.LocalMiniPlayerScrollClearance
import com.lastwave.app.ui.player.LocalOpenNowPlaying
import com.lastwave.app.ui.player.MiniPlayerAwareSnackbarHost
import com.lastwave.app.ui.settings.formatDuration
import kotlinx.coroutines.launch

@Composable
internal fun VideoAudioImportScreen(
    onBack: () -> Unit,
    initialUri: android.net.Uri? = null,
    taskRequested: Boolean = false,
    onTaskRequestHandled: () -> Unit = {},
    viewModel: VideoAudioImportViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val context = androidx.compose.ui.platform.LocalContext.current
    val resources = androidx.compose.ui.platform.LocalResources.current
    val openNowPlaying = LocalOpenNowPlaying.current
    val playOriginal: (android.net.Uri) -> Unit = { uri ->
        scope.launch {
            val outcome = viewModel.playOriginal(uri)
            if (outcome == OriginalVideoPlayback.STARTED) openNowPlaying()
            outcome.error?.let { snackbarHostState.showSnackbar(resources.getString(it), withDismissAction = true) }
        }
    }
    val originalPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(playOriginal)
    }
    state.exportFeedback?.let { feedback ->
        val message = stringResource(feedback.message)
        val notice = feedback.trackName?.let { "$it\n$message" } ?: message
        LaunchedEffect(feedback) {
            snackbarHostState.showSnackbar(notice, withDismissAction = true, duration = SnackbarDuration.Long)
            viewModel.dismissExportFeedback(feedback)
        }
    }
    LaunchedEffect(initialUri) { initialUri?.let(viewModel::loadInitialVideoOnce) }
    LaunchedEffect(taskRequested) {
        if (taskRequested) {
            viewModel.showBackgroundTask()
            onTaskRequestHandled()
        }
    }
    val videoPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(viewModel::loadVideo)
    }
    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        uri?.let(viewModel::loadPhoto)
    }
    val exportPicker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("audio/mpeg")) { uri ->
        viewModel.export(uri)
    }
    val pickVideo = { videoPicker.launch(arrayOf("video/*")) }
    val pickOriginal = { originalPicker.launch(arrayOf("video/*")) }
    val webDavVideo = initialUri?.takeIf { it.scheme == WEBDAV_SCHEME }
    val canGoBack = !state.step.exporting
    val back = { if (canGoBack && !viewModel.returnToDraft()) onBack() }
    PredictiveBackScreen(onBack = back) {
        GlassHeaderLayout(
            modifier = Modifier.fillMaxSize(),
            header = { modifier, backdrop ->
                ExpressiveHeader(
                    title = stringResource(if (webDavVideo == null) R.string.local_video_title else R.string.video_audio_title),
                    modifier = modifier,
                    onBack = back,
                    backdrop = backdrop,
                    backEnabled = canGoBack,
                    titleMaxLines = 2,
                    titleStyle = MaterialTheme.typography.titleMedium,
                    floating = true,
                )
            },
        ) { topInset ->
            Box(Modifier.fillMaxSize().safeHorizontalContentPadding(), contentAlignment = Alignment.TopCenter) {
                Column(
                    Modifier
                        .widthIn(max = 620.dp)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp)
                        .padding(
                            top = topInset + 16.dp,
                            bottom = LocalMiniPlayerScrollClearance.current + safeDrawingBottomPadding() + 24.dp,
                        ),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    val feedback = state.error ?: state.message
                    if (feedback != null) {
                        if (state.video == null && state.result == null && !state.step.busy) {
                            state.taskTitle?.let { Text(it, style = MaterialTheme.typography.titleLarge) }
                        }
                        Text(
                            stringResource(feedback),
                            color = if (state.error == null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    }
                    val video = state.video
                    val result = state.result
                    when {
                        state.step == ImportStep.PREPARING || state.step == ImportStep.CONVERTING ||
                            state.step == ImportStep.CANCELLING || state.step == ImportStep.SAVING ||
                            state.step == ImportStep.INTERRUPTED || state.step == ImportStep.CLEANUP_FAILED -> {
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(24.dp),
                                color = MaterialTheme.colorScheme.surfaceContainer,
                            ) {
                                Column(
                                    modifier = Modifier.padding(20.dp),
                                    verticalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    val title = state.taskTitle ?: video?.title
                                    val duration = state.taskDurationMs.takeIf { it > 0 } ?: video?.durationMs
                                    if (title != null) Text(title, style = MaterialTheme.typography.titleLarge)
                                    if (duration != null && duration > 0) {
                                        Text(formatDuration(duration), color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    ConversionProgress(
                                        state, viewModel::cancel, viewModel::resumeConversion, viewModel::retryCleanup,
                                    )
                                }
                            }
                        }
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
                                        val resultLabel = if (video == null && state.taskTitle == null) {
                                            R.string.video_audio_reused
                                        } else R.string.video_audio_saved
                                        Text(stringResource(resultLabel), color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                            }
                            Button(onClick = { viewModel.play(); back() }, modifier = Modifier.fillMaxWidth(), enabled = !state.step.busy) {
                                Text(stringResource(R.string.video_audio_play))
                            }
                            FilledTonalButton(
                                onClick = {
                                    if (viewModel.prepareExport(result)) {
                                        try {
                                            exportPicker.launch(exportName(result.name))
                                        } catch (_: android.content.ActivityNotFoundException) {
                                            viewModel.export(null, pickerFailed = true)
                                        }
                                    }
                                },
                                modifier = Modifier.fillMaxWidth(), enabled = !state.step.busy,
                            ) { Text(stringResource(R.string.video_audio_export)) }
                            if (webDavVideo == null) {
                                FilledTonalButton(
                                    onClick = {
                                        val uri = state.originalVideoUri
                                        if (uri == null) pickOriginal() else playOriginal(uri)
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                    enabled = !state.step.busy,
                                ) { Text(stringResource(R.string.local_video_play_original)) }
                            }
                            TextButton(onClick = if (webDavVideo == null) pickVideo else back, enabled = !state.step.busy) {
                                Text(stringResource(
                                    if (webDavVideo == null) R.string.video_audio_select_another else R.string.webdav_back_to_folder,
                                ))
                            }
                            if (state.step == ImportStep.EXPORTING) Progress(R.string.video_audio_exporting)
                        }
                        state.step.exporting -> Progress(R.string.video_audio_exporting)
                        video == null -> {
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(24.dp),
                                color = MaterialTheme.colorScheme.surfaceContainer,
                            ) {
                                Column(
                                    modifier = Modifier.padding(20.dp),
                                    verticalArrangement = Arrangement.spacedBy(14.dp),
                                ) {
                                    Icon(Icons.Filled.VideoFile, null, Modifier.size(32.dp), tint = MaterialTheme.colorScheme.primary)
                                    when {
                                        state.step == ImportStep.DOWNLOADING -> {
                                            val percent = state.downloadProgress
                                            if (percent == null) Progress(R.string.webdav_video_downloading)
                                            else {
                                                Text(stringResource(R.string.webdav_video_download_progress, percent))
                                                LinearProgressIndicator(progress = { percent / 100f }, modifier = Modifier.fillMaxWidth())
                                            }
                                            TextButton(onClick = back) { Text(stringResource(R.string.common_cancel)) }
                                        }
                                        state.step == ImportStep.READING -> Progress(R.string.video_audio_reading)
                                        webDavVideo != null -> Button(
                                            onClick = { viewModel.loadVideo(webDavVideo) },
                                            modifier = Modifier.fillMaxWidth(),
                                        ) {
                                            Text(stringResource(
                                                if (state.error == null) R.string.webdav_video_download else R.string.webdav_video_retry,
                                            ))
                                        }
                                        else -> {
                                            Text(
                                                stringResource(R.string.local_video_import_intro),
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                style = MaterialTheme.typography.bodyLarge,
                                            )
                                            Button(onClick = pickOriginal, modifier = Modifier.fillMaxWidth()) {
                                                Text(stringResource(R.string.local_video_play_original))
                                            }
                                            FilledTonalButton(onClick = pickVideo, modifier = Modifier.fillMaxWidth()) {
                                                Text(stringResource(R.string.local_video_choose_for_conversion))
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        else -> {
                            Text(video.title, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            if (video.durationMs > 0) Text(formatDuration(video.durationMs), color = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (webDavVideo == null) {
                                Button(
                                    onClick = { playOriginal(video.uri) },
                                    modifier = Modifier.fillMaxWidth(),
                                    enabled = !state.step.busy,
                                ) { Text(stringResource(R.string.local_video_play_original)) }
                            }
                            if (state.step == ImportStep.READING) Progress(R.string.video_audio_reading)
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
                            TextButton(onClick = if (webDavVideo == null) pickVideo else back, enabled = !state.step.busy) {
                                Text(stringResource(
                                    if (webDavVideo == null) R.string.video_audio_select_another else R.string.webdav_back_to_folder,
                                ))
                            }
                        }
                    }
                }
                MiniPlayerAwareSnackbarHost(
                    hostState = snackbarHostState,
                    modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = safeDrawingBottomPadding()),
                )
            }
        }
    }
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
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
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilledTonalButton(onClick = onPhoto, enabled = enabled) {
            Text(stringResource(R.string.video_audio_choose_photo))
        }
        if (video.suggestedFrame != null) TextButton(onClick = onAutomatic, enabled = enabled) {
            Text(stringResource(R.string.video_audio_auto_cover))
        }
    }
}

@Composable
private fun ConversionProgress(
    state: VideoAudioImportState,
    onCancel: () -> Unit,
    onResume: () -> Unit,
    onRetryCleanup: () -> Unit,
) {
    when (state.step) {
        ImportStep.PREPARING -> {
            Progress(R.string.video_audio_preparing)
            TextButton(onClick = onCancel) { Text(stringResource(R.string.common_cancel)) }
        }
        ImportStep.SAVING -> Progress(R.string.video_audio_saving)
        ImportStep.CANCELLING -> Progress(R.string.video_audio_cancelling)
        ImportStep.CLEANUP_FAILED -> {
            Button(onClick = onRetryCleanup, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.video_audio_retry_cleanup))
            }
        }
        ImportStep.INTERRUPTED -> {
            Text(stringResource(R.string.video_audio_interrupted), color = MaterialTheme.colorScheme.onSurfaceVariant)
            Button(onClick = onResume, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.video_audio_resume))
            }
            TextButton(onClick = onCancel) { Text(stringResource(R.string.common_cancel)) }
        }
        ImportStep.CONVERTING -> {
            if (state.taskDurationMs > 0L) {
                Text(stringResource(R.string.video_audio_progress, state.progress))
                LinearProgressIndicator(progress = { state.progress / 100f }, modifier = Modifier.fillMaxWidth())
            } else Progress(R.string.video_audio_converting)
            TextButton(onClick = onCancel) { Text(stringResource(R.string.common_cancel)) }
        }
        else -> Unit
    }
}

@Composable
private fun Progress(label: Int) {
    Text(stringResource(label))
    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
}

private fun exportName(title: String): String = title.map { if (it in "\\/:*?\"<>|") '_' else it }
    .joinToString("").trim(' ', '.').ifBlank { "EarHaven" } + ".mp3"
