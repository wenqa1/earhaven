package com.pcxx.earhaven.nativeapp.features

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.pcxx.earhaven.nativeapp.domain.ImportStage
import kotlin.math.roundToInt

private val SectionGap = 16.dp
private val ItemGap = 8.dp
private val TouchTarget = 48.dp
private val CoverPreviewSize = 152.dp
private val FrameOptionWidth = 112.dp
private const val AutoCover = "auto"
private const val CustomCover = "custom"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun VideoImportSheet(
    entries: List<VideoImportEntry>,
    snackbar: SnackbarHostState,
    model: PlayerPresentation,
    canPickFiles: Boolean,
    pickerError: String?,
    onPickFiles: () -> Unit,
    onClose: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    var reviewId by rememberSaveable { mutableStateOf<String?>(null) }
    val reviewing = entries.firstOrNull { it.job.id == reviewId && it.job.stage == ImportStage.CONFIRMING }
    val maxHeight = LocalWindowInfo.current.containerDpSize.height * 0.9f
    ModalBottomSheet(
        onDismissRequest = onClose,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = colors.surface,
        dragHandle = null,
        contentWindowInsets = { WindowInsets.safeDrawing },
    ) {
        Box(Modifier.fillMaxWidth().heightIn(max = maxHeight)) {
            Column(Modifier.fillMaxWidth()) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = SectionGap, vertical = ItemGap),
                    horizontalArrangement = Arrangement.spacedBy(ItemGap),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (reviewing != null) {
                        val backLabel = stringResource(R.string.video_import_back_to_tasks)
                        IconButton(onClick = { reviewId = null }, modifier = Modifier.semantics {
                            contentDescription = backLabel
                        }) {
                            PlayerGlyph(PlayerSymbol.Back, colors.onSurface, Modifier.rotate(90f))
                        }
                    }
                    Text(
                        stringResource(if (reviewing == null) R.string.video_import_title else R.string.video_import_choose_cover),
                        modifier = Modifier.weight(1f).semantics { heading() },
                        style = MaterialTheme.typography.titleLarge,
                    )
                    val closeLabel = stringResource(R.string.video_import_close)
                    IconButton(onClick = onClose, modifier = Modifier.semantics { contentDescription = closeLabel }) {
                        PlayerGlyph(PlayerSymbol.Close, colors.onSurface)
                    }
                }
                if (reviewing != null) {
                    key(reviewing.job.id) { VideoCoverReview(reviewing, model) }
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxWidth(),
                        contentPadding = PaddingValues(start = SectionGap, end = SectionGap, bottom = SectionGap),
                        verticalArrangement = Arrangement.spacedBy(SectionGap),
                    ) {
                        item(key = "pick-files") {
                            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(ItemGap)) {
                                Button(onClick = onPickFiles, enabled = canPickFiles, shape = MaterialTheme.shapes.medium) {
                                    Text(stringResource(R.string.video_import_pick_files))
                                }
                                if (pickerError != null) {
                                    Text(pickerError, color = colors.error, modifier = Modifier.semantics {
                                        liveRegion = LiveRegionMode.Polite
                                    })
                                }
                            }
                        }
                        items(entries, key = { it.job.id }) { entry ->
                            VideoImportRow(entry, model, onReview = { reviewId = entry.job.id })
                        }
                    }
                }
            }
            SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(horizontal = ItemGap))
        }
    }
}

@Composable
private fun VideoImportRow(entry: VideoImportEntry, model: PlayerPresentation, onReview: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val job = entry.job
    val working = job.stage == ImportStage.PROBING || job.stage == ImportStage.EXTRACTING || job.stage == ImportStage.COVERING
    val stageLabel = when (job.stage) {
        ImportStage.QUEUED -> R.string.video_import_queued
        ImportStage.PROBING -> R.string.video_import_probing
        ImportStage.EXTRACTING -> R.string.video_import_extracting
        ImportStage.COVERING -> R.string.video_import_covering
        ImportStage.CONFIRMING -> if (entry.isSaving) R.string.video_import_saving else R.string.video_import_needs_cover
        ImportStage.DONE -> R.string.import_item_imported
        ImportStage.FAILED -> R.string.import_item_save_failed
        ImportStage.CANCELED -> R.string.video_import_canceled
    }
    val outcome = entry.outcome.takeIf { job.stage == ImportStage.DONE || job.stage == ImportStage.FAILED }
    val progress = job.progress.coerceIn(0.0, 1.0).toFloat()
    val stageText = stringResource(outcome?.importOutcomeLabel() ?: stageLabel)
    val detail = if (working) stringResource(R.string.video_import_progress, stageText, (progress * 100).roundToInt()) else stageText
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(ItemGap)) {
        HorizontalDivider(color = colors.outlineVariant)
        Text(job.displayName, style = MaterialTheme.typography.titleMedium)
        Text(
            detail,
            color = if (outcome?.failed == true || job.stage == ImportStage.FAILED) colors.error else colors.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium,
        )
        if (working) {
            LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
        } else if (entry.isSaving) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }
        val canReview = job.stage == ImportStage.CONFIRMING && !entry.isSaving
        val canCancel = (job.stage == ImportStage.QUEUED || job.stage == ImportStage.FAILED || working || canReview) &&
            !entry.isUpdatingCover
        if (canReview) {
            Button(onClick = onReview, shape = MaterialTheme.shapes.medium) {
                Text(stringResource(R.string.video_import_choose_cover))
            }
        }
        if (canCancel) {
            TextButton(onClick = { model.cancelVideo(job.id) }) { Text(stringResource(R.string.video_import_cancel)) }
        }
        if (entry.canRetry) {
            TextButton(onClick = { model.retryVideo(job.id) }) { Text(stringResource(R.string.video_import_retry)) }
        }
    }
}

@Composable
private fun VideoCoverReview(entry: VideoImportEntry, model: PlayerPresentation) {
    val colors = MaterialTheme.colorScheme
    val job = entry.job
    if (entry.isSaving) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = SectionGap).padding(bottom = SectionGap),
            verticalArrangement = Arrangement.spacedBy(ItemGap),
        ) {
            Text(job.displayName, style = MaterialTheme.typography.bodyMedium)
            Text(stringResource(R.string.video_import_saving), color = colors.onSurfaceVariant)
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }
        return
    }
    var selectedCover by rememberSaveable { mutableStateOf(if (entry.customCoverPath == null) AutoCover else CustomCover) }
    var trashOriginal by rememberSaveable { mutableStateOf(false) }
    var photoPickerOpen by rememberSaveable { mutableStateOf(false) }
    var photoPickerFailed by rememberSaveable { mutableStateOf(false) }
    var awaitingCoverVersion by rememberSaveable { mutableStateOf<Long?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        photoPickerOpen = false
        if (uri != null) {
            awaitingCoverVersion = entry.customCoverVersion
            model.setVideoCover(job.id, uri)
        }
    }
    LaunchedEffect(entry.customCoverVersion) {
        val previousVersion = awaitingCoverVersion ?: return@LaunchedEffect
        if (entry.customCoverVersion != previousVersion && entry.customCoverPath != null) {
            selectedCover = CustomCover
            awaitingCoverVersion = null
        }
    }
    val auto = entry.frames.firstOrNull { it.positionMs == entry.automaticFrameMs }
    val selectedFrame = entry.frames.firstOrNull { it.positionMs.toString() == selectedCover }
    val choice = when {
        selectedCover == CustomCover && entry.customCoverPath != null -> VideoCoverChoice.Custom
        selectedFrame != null -> VideoCoverChoice.Frame(selectedFrame.positionMs)
        else -> VideoCoverChoice.Auto
    }
    val previewPath = when (choice) {
        VideoCoverChoice.Auto -> auto?.artworkPath
        VideoCoverChoice.Custom -> entry.customCoverPath
        is VideoCoverChoice.Frame -> selectedFrame?.artworkPath
    }
    val actionsEnabled = !photoPickerOpen && !entry.isUpdatingCover
    LazyColumn(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(start = SectionGap, end = SectionGap, bottom = SectionGap),
        verticalArrangement = Arrangement.spacedBy(SectionGap),
    ) {
        item(key = "source") {
            Text(job.displayName, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        }
        item(key = "preview") {
            if (previewPath != null) {
                val previewLabel = when (choice) {
                    VideoCoverChoice.Auto -> stringResource(R.string.video_import_suggested_caption, formatTime(requireNotNull(auto).positionMs))
                    VideoCoverChoice.Custom -> stringResource(R.string.video_import_custom_caption)
                    is VideoCoverChoice.Frame -> stringResource(R.string.video_import_frame_caption, formatTime(choice.positionMs))
                }
                Column(
                    Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(ItemGap),
                ) {
                    key(if (choice == VideoCoverChoice.Custom) entry.customCoverVersion else previewPath) {
                        PlayerArtwork(previewPath, Modifier.size(CoverPreviewSize).clip(MaterialTheme.shapes.large))
                    }
                    Text(previewLabel, color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
                }
            } else {
                Text(stringResource(R.string.video_import_no_suggested_cover), style = MaterialTheme.typography.bodyMedium)
            }
        }
        if (entry.frames.isNotEmpty() || entry.customCoverPath != null) {
            item(key = "cover-choices") {
                LazyRow(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(ItemGap)) {
                    item(key = AutoCover) {
                        CoverOption(
                            title = stringResource(if (auto == null) R.string.video_import_no_cover else R.string.video_import_auto_cover),
                            path = auto?.artworkPath,
                            selected = choice == VideoCoverChoice.Auto,
                            enabled = actionsEnabled,
                            onSelect = { selectedCover = AutoCover },
                        )
                    }
                    if (entry.customCoverPath != null) {
                        item(key = CustomCover) {
                            key(entry.customCoverVersion) {
                                CoverOption(
                                    title = stringResource(R.string.video_import_custom_cover),
                                    path = entry.customCoverPath,
                                    selected = choice == VideoCoverChoice.Custom,
                                    enabled = actionsEnabled,
                                    onSelect = { selectedCover = CustomCover },
                                )
                            }
                        }
                    }
                    items(entry.frames.filter { it.positionMs != entry.automaticFrameMs }, key = { it.positionMs }) { frame ->
                        CoverOption(
                            title = formatTime(frame.positionMs),
                            path = frame.artworkPath,
                            selected = choice == VideoCoverChoice.Frame(frame.positionMs),
                            enabled = actionsEnabled,
                            onSelect = { selectedCover = frame.positionMs.toString() },
                        )
                    }
                }
            }
        }
        item(key = "pick-cover") {
            Column(verticalArrangement = Arrangement.spacedBy(ItemGap)) {
                TextButton(
                    enabled = actionsEnabled,
                    onClick = {
                        photoPickerFailed = false
                        photoPickerOpen = true
                        try {
                            picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                        } catch (_: RuntimeException) {
                            photoPickerOpen = false
                            photoPickerFailed = true
                        }
                    },
                ) { Text(stringResource(R.string.video_import_pick_photo)) }
                if (entry.isUpdatingCover) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
                val error = when {
                    photoPickerFailed -> R.string.video_import_photo_picker_error
                    else -> entry.outcome?.takeIf { it.failed }?.importOutcomeLabel()
                }
                if (error != null) {
                    Text(stringResource(error), color = colors.error, modifier = Modifier.semantics {
                        liveRegion = LiveRegionMode.Polite
                    })
                }
            }
        }
        item(key = "save") {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(ItemGap)) {
                if (entry.canTrashOriginal) {
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = TouchTarget).toggleable(
                            value = trashOriginal,
                            enabled = actionsEnabled,
                            role = Role.Checkbox,
                            onValueChange = { trashOriginal = it },
                        ),
                        horizontalArrangement = Arrangement.spacedBy(ItemGap),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(checked = trashOriginal, onCheckedChange = null, enabled = actionsEnabled)
                        Text(stringResource(R.string.video_import_trash_original), style = MaterialTheme.typography.bodyMedium)
                    }
                } else {
                    Text(stringResource(R.string.video_import_keep_original), color = colors.onSurfaceVariant)
                }
                Button(
                    modifier = Modifier.fillMaxWidth(),
                    enabled = actionsEnabled,
                    onClick = { model.confirmVideo(job.id, choice, entry.canTrashOriginal && trashOriginal) },
                    shape = MaterialTheme.shapes.medium,
                ) {
                    Text(stringResource(R.string.video_import_save))
                }
            }
        }
    }
}

@Composable
private fun CoverOption(title: String, path: String?, selected: Boolean, enabled: Boolean, onSelect: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(
        Modifier.width(FrameOptionWidth).clip(MaterialTheme.shapes.medium)
            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onSelect),
        verticalArrangement = Arrangement.spacedBy(ItemGap),
    ) {
        Box(Modifier.fillMaxWidth().aspectRatio(1f), contentAlignment = Alignment.Center) {
            if (path != null) {
                PlayerArtwork(path, Modifier.fillMaxWidth().aspectRatio(1f).clip(MaterialTheme.shapes.medium), maximumPixels = 256)
            } else {
                PlayerGlyph(PlayerSymbol.Library, colors.onSurfaceVariant)
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            RadioButton(selected = selected, onClick = null, enabled = enabled)
            Text(
                title,
                modifier = Modifier.padding(start = ItemGap),
                color = if (selected) colors.primary else colors.onSurfaceVariant,
                style = MaterialTheme.typography.labelMedium,
            )
        }
    }
}
