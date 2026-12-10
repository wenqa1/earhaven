package com.lastwave.app.ui.videoimport

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.VideoFile
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.lastwave.app.R
import com.lastwave.app.data.videoimport.VideoAudioSource
import com.lastwave.app.data.videoimport.VideoCoverFrame
import com.lastwave.app.ui.common.ExpressiveHeader
import com.lastwave.app.ui.common.GlassHeaderLayout
import com.lastwave.app.ui.common.PredictiveBackScreen
import com.lastwave.app.ui.common.safeDrawingBottomPadding
import com.lastwave.app.ui.common.safeHorizontalContentPadding
import com.lastwave.app.ui.player.LocalMiniPlayerScrollClearance
import com.lastwave.app.ui.player.LocalOpenNowPlaying
import com.lastwave.app.ui.player.hapticClick
import com.lastwave.app.ui.settings.formatDuration
import com.lastwave.app.ui.theme.LiquidGlassContainer
import com.lastwave.app.ui.theme.LocalLiquidGlass
import com.lastwave.app.ui.theme.isLiquidGlassBackdropSupported
import com.lastwave.app.ui.theme.liquidGlass
import com.lastwave.app.ui.theme.liquidGlassSource
import com.lastwave.app.ui.theme.rememberLayerBackdrop

@Composable
internal fun LocalVideoImportScreen(
    onBack: () -> Unit,
    viewModel: LocalVideoImportViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val editing = state.editing
    val canLeave = !state.saving
    val openNowPlaying = LocalOpenNowPlaying.current
    val close: () -> Unit = {
        onBack()
        if (viewModel.shouldReopenPlayerAfterEdit()) openNowPlaying()
    }
    val back = { if (canLeave) close() }
    val videoPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.load(uri)
    }
    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) viewModel.selectImage(uri)
    }
    val pickVideo = { videoPicker.launch(arrayOf("video/*")) }
    val pickPhoto = {
        photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
    }
    LaunchedEffect(state.result) {
        if (editing && state.result != null) close()
    }

    PredictiveBackScreen(onBack = back) {
        val title = stringResource(if (editing) R.string.local_video_edit_cover else R.string.local_video_import_title)
        GlassHeaderLayout(
            modifier = Modifier.fillMaxSize().semantics { paneTitle = title },
            header = { modifier, backdrop ->
                ExpressiveHeader(
                    title = title,
                    titleStyle = MaterialTheme.typography.titleMedium,
                    modifier = modifier,
                    backdrop = backdrop,
                    onBack = hapticClick(action = back),
                    backEnabled = canLeave,
                    floating = true,
                )
            },
        ) { topInset ->
            BoxWithConstraints(
                Modifier.fillMaxSize().safeHorizontalContentPadding(),
                contentAlignment = Alignment.TopCenter,
            ) {
                val wide = maxWidth >= 720.dp
                Column(
                    Modifier.widthIn(max = if (wide) 1000.dp else 600.dp)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = if (wide) 32.dp else 20.dp)
                        .padding(
                            top = topInset + 16.dp,
                            bottom = LocalMiniPlayerScrollClearance.current + safeDrawingBottomPadding() + 24.dp,
                        ),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    val video = state.video
                    val result = state.result
                    when {
                        result != null && !editing -> {
                            CoverPreview(
                                cover = null,
                                currentArtwork = result.artworkUrl,
                                caption = stringResource(R.string.local_video_saved),
                                modifier = Modifier.widthIn(max = 600.dp).align(Alignment.CenterHorizontally),
                            )
                            Text(result.name, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            VideoFeedback(state)
                            VideoAction(
                                label = stringResource(R.string.local_video_play_audio),
                                icon = Icons.Filled.PlayArrow,
                                onClick = {
                                    if (viewModel.play()) {
                                        onBack()
                                        openNowPlaying()
                                    }
                                },
                            )
                        }
                        video != null -> {
                            val preview: @Composable () -> Unit = {
                                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                    CoverPreview(
                                        cover = state.cover,
                                        currentArtwork = video.currentArtwork,
                                        caption = coverCaption(state.cover, video.currentArtwork),
                                    )
                                    Text(video.title, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    if (video.durationMs > 0) {
                                        Text(formatDuration(video.durationMs), color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                            }
                            val controls: @Composable () -> Unit = {
                                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                    CoverControls(
                                        video = video,
                                        cover = state.cover,
                                        enabled = !state.busy,
                                        onSelectFrame = viewModel::selectFrame,
                                        onSelectTime = viewModel::selectTime,
                                        onSelectSuggested = viewModel::selectSuggestedCover,
                                        onPickPhoto = pickPhoto,
                                    )
                                    VideoFeedback(state)
                                    VideoAction(
                                        label = stringResource(if (editing) R.string.local_video_save_cover else R.string.direct_download_import),
                                        icon = if (editing) Icons.Filled.Check else Icons.Filled.Add,
                                        enabled = !state.busy && (!editing || state.cover != null),
                                        onClick = viewModel::save,
                                    )
                                    if (viewModel.canSelectFile) {
                                        TextButton(onClick = hapticClick(action = pickVideo), enabled = !state.busy) {
                                            Text(stringResource(R.string.video_audio_select_another))
                                        }
                                    }
                                }
                            }
                            if (wide) {
                                Row(horizontalArrangement = Arrangement.spacedBy(28.dp)) {
                                    Box(Modifier.weight(1f)) { preview() }
                                    Box(Modifier.weight(1f)) { controls() }
                                }
                            } else {
                                preview()
                                controls()
                            }
                        }
                        state.busy -> {
                            VideoFeedback(state)
                            if (canLeave) {
                                TextButton(onClick = hapticClick(action = back)) {
                                    Text(stringResource(R.string.common_cancel))
                                }
                            }
                        }
                        result == null -> {
                            if (viewModel.canSelectFile && state.error == null) {
                                LocalVideoPrompt(pickVideo)
                            } else {
                                VideoFeedback(state)
                                VideoAction(
                                    label = stringResource(if (viewModel.canSelectFile) R.string.video_audio_select else R.string.webdav_retry),
                                    icon = Icons.Filled.VideoFile,
                                    onClick = if (viewModel.canSelectFile) pickVideo else ({ viewModel.load() }),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LocalVideoPrompt(onPick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(28.dp)
    val backdrop = rememberLayerBackdrop()
    Box(Modifier.fillMaxWidth().clip(shape)) {
        Box(
            Modifier.matchParentSize()
                .liquidGlassSource(backdrop)
                .background(Brush.linearGradient(listOf(colors.secondaryContainer, colors.surfaceContainer))),
        )
        Column(
            Modifier.fillMaxWidth().padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            LiquidGlassContainer(
                backdrop = backdrop,
                modifier = Modifier.size(56.dp),
                interactive = false,
            ) {
                Icon(Icons.Filled.VideoFile, null, tint = colors.onSurface, modifier = Modifier.size(26.dp))
            }
            Text(stringResource(R.string.local_video_prompt), style = MaterialTheme.typography.headlineSmall)
            Text(stringResource(R.string.local_video_import_intro), color = colors.onSurfaceVariant)
            VideoAction(stringResource(R.string.video_audio_select), Icons.Filled.Add, onClick = onPick)
        }
    }
}

@Composable
private fun coverCaption(cover: CoverSelection?, currentArtwork: String?): String = when {
    cover?.automatic == true -> stringResource(R.string.video_audio_auto_cover)
    cover?.timeMs != null -> stringResource(R.string.video_audio_frame, formatDuration(cover.timeMs))
    cover != null -> stringResource(R.string.video_audio_photo_cover)
    currentArtwork != null -> stringResource(R.string.local_video_current_cover)
    else -> stringResource(R.string.local_video_empty_cover)
}

@Composable
private fun CoverPreview(
    cover: CoverSelection?,
    currentArtwork: String?,
    caption: String,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val backdrop = if (LocalLiquidGlass.current && isLiquidGlassBackdropSupported()) rememberLayerBackdrop() else null
    val shape = RoundedCornerShape(26.dp)
    val coverUrl = currentArtwork?.takeIf { it.startsWith("file:///") }
    var artworkUnavailable by remember(currentArtwork) {
        mutableStateOf(currentArtwork != null && coverUrl == null)
    }
    Box(modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(shape)) {
        Box(
            Modifier.matchParentSize()
                .background(Brush.linearGradient(listOf(colors.surfaceContainerHigh, colors.tertiaryContainer)))
                .liquidGlassSource(backdrop),
            contentAlignment = Alignment.Center,
        ) {
            Crossfade(targetState = cover?.bitmap, label = "video cover") { bitmap ->
                when {
                    bitmap != null -> Image(
                        bitmap.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit,
                    )
                    coverUrl != null && !artworkUnavailable -> AsyncImage(
                        model = coverUrl, contentDescription = null,
                        modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Fit,
                        onError = { artworkUnavailable = true },
                    )
                    else -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Icon(Icons.Filled.VideoFile, null, Modifier.size(34.dp), tint = colors.onSurfaceVariant)
                    }
                }
            }
        }
        val captionGlass = if (backdrop != null) {
            Modifier.liquidGlass(
                backdrop = backdrop,
                luminanceAnimation = 0.5f,
                interactive = false,
                minScrim = 0.62f,
                maxScrim = 0.68f,
                forceDark = true,
            )
        } else {
            Modifier.background(colors.surfaceContainerHighest, CircleShape)
        }
        Text(
            text = if (cover == null && artworkUnavailable) {
                stringResource(R.string.local_video_unavailable_cover)
            } else caption,
            color = if (backdrop != null) Color.White else colors.onSurface,
            modifier = Modifier.align(Alignment.BottomStart).padding(12.dp).then(captionGlass)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            style = MaterialTheme.typography.labelMedium,
        )
    }
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun CoverControls(
    video: VideoAudioSource,
    cover: CoverSelection?,
    enabled: Boolean,
    onSelectFrame: (VideoCoverFrame) -> Unit,
    onSelectTime: (Long) -> Unit,
    onSelectSuggested: () -> Unit,
    onPickPhoto: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(24.dp)
    // The mini-player records this screen. A sibling source keeps the card out of its own capture.
    val backdrop = if (LocalLiquidGlass.current && isLiquidGlassBackdropSupported()) rememberLayerBackdrop() else null
    Box(Modifier.fillMaxWidth()) {
        if (backdrop != null) {
            Box(
                Modifier.matchParentSize().clip(shape).liquidGlassSource(backdrop)
                    .background(Brush.linearGradient(listOf(colors.secondaryContainer, colors.surfaceContainer))),
            )
        }
        LiquidGlassContainer(
            backdrop = backdrop,
            shape = shape,
            modifier = Modifier.fillMaxWidth(),
            interactive = false,
        ) {
            Column(
                Modifier.fillMaxWidth().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(stringResource(R.string.local_video_cover_options), style = MaterialTheme.typography.titleMedium)
                if (video.frames.isNotEmpty()) {
                    Row(
                        Modifier.fillMaxWidth().selectableGroup(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        video.frames.forEach { frame ->
                            VideoFrameOption(
                                frame, selected = cover?.timeMs == frame.timeMs, enabled = enabled,
                                onClick = { onSelectFrame(frame) }, modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
                if (video.durationMs > 1L) {
                    val label = stringResource(R.string.video_audio_choose_frame)
                    val end = (video.durationMs - 1L).toFloat()
                    val selectedTime = (cover?.timeMs ?: video.durationMs / 2L).toFloat().coerceIn(0f, end)
                    var time by remember(video.uri) { mutableFloatStateOf(selectedTime) }
                    LaunchedEffect(selectedTime, enabled) {
                        if (enabled) time = selectedTime
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(label, Modifier.weight(1f), color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                        Text(formatDuration(time.toLong()), style = MaterialTheme.typography.labelLarge)
                    }
                    Slider(
                        value = time,
                        onValueChange = { time = it },
                        onValueChangeFinished = hapticClick(HapticFeedbackType.Confirm) { onSelectTime(time.toLong()) },
                        valueRange = 0f..end,
                        enabled = enabled,
                        modifier = Modifier.fillMaxWidth().semantics { contentDescription = label },
                    )
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(
                        onClick = hapticClick(action = onPickPhoto),
                        enabled = enabled,
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = colors.surface.copy(alpha = 0.62f),
                            contentColor = colors.onSurface,
                        ),
                    ) {
                        Icon(Icons.Filled.Image, null, Modifier.size(18.dp))
                        Text(stringResource(R.string.video_audio_choose_photo), Modifier.padding(start = 6.dp))
                    }
                    if (video.suggestedFrame != null) {
                        FilledTonalButton(
                            onClick = hapticClick(HapticFeedbackType.Confirm, onSelectSuggested),
                            enabled = enabled,
                        ) {
                            Text(stringResource(R.string.video_audio_auto_cover))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun VideoFrameOption(
    frame: VideoCoverFrame,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(13.dp)
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.94f else 1f, spring(stiffness = 560f), label = "frame press")
    val stroke by animateColorAsState(if (selected) colors.primary else Color.Transparent, label = "frame selection")
    val timestamp = formatDuration(frame.timeMs)
    val caption = stringResource(R.string.video_audio_frame, timestamp)
    Surface(
        modifier.aspectRatio(1.65f).heightIn(min = 48.dp)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(shape)
            .selectable(
                selected = selected, enabled = enabled, role = Role.RadioButton,
                interactionSource = interaction, indication = null,
                onClick = hapticClick(HapticFeedbackType.Confirm, onClick),
            )
            .semantics { contentDescription = caption },
        shape = shape,
        border = BorderStroke(2.dp, stroke),
    ) {
        Box(Modifier.fillMaxSize().padding(3.dp).clip(RoundedCornerShape(10.dp))) {
            Image(frame.bitmap.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            Text(
                text = timestamp,
                color = Color.White,
                style = MaterialTheme.typography.labelSmall,
                modifier = Modifier.align(Alignment.BottomStart)
                    .padding(4.dp)
                    .background(Color.Black.copy(alpha = 0.72f), CircleShape)
                    .padding(horizontal = 6.dp, vertical = 2.dp)
                    .clearAndSetSemantics { },
            )
            if (selected) {
                Surface(
                    modifier = Modifier.align(Alignment.TopEnd).padding(4.dp).size(22.dp),
                    shape = CircleShape,
                    color = colors.primary,
                    contentColor = colors.onPrimary,
                ) {
                    Icon(Icons.Filled.Check, null, modifier = Modifier.padding(4.dp))
                }
            }
        }
    }
}

@Composable
private fun VideoAction(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.97f else 1f, spring(stiffness = 560f), label = "video action press")
    Button(
        onClick = hapticClick(HapticFeedbackType.Confirm, onClick),
        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).graphicsLayer { scaleX = scale; scaleY = scale },
        interactionSource = interaction,
        enabled = enabled,
    ) {
        Icon(icon, null, Modifier.size(20.dp))
        Text(label, Modifier.padding(start = ButtonDefaults.IconSpacing))
    }
}

@Composable
private fun VideoFeedback(state: LocalVideoImportState) {
    val announcement = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
    state.progressMessage?.let { message ->
        val percent = state.downloadPercent
        Text(
            if (percent == null) stringResource(message) else stringResource(R.string.webdav_video_download_progress, percent),
            modifier = announcement,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (percent == null) LinearProgressIndicator(Modifier.fillMaxWidth())
        else LinearProgressIndicator(progress = { percent / 100f }, modifier = Modifier.fillMaxWidth())
    }
    state.error?.let { Text(stringResource(it), modifier = announcement, color = MaterialTheme.colorScheme.error) }
}
