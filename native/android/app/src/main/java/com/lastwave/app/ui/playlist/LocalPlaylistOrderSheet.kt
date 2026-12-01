package com.lastwave.app.ui.playlist

import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.lastwave.app.R
import com.lastwave.app.data.generate.GeneratedTrack
import com.lastwave.app.data.localmusic.LocalOfflineRepository
import com.lastwave.app.ui.common.adaptiveContentWidth
import kotlinx.coroutines.isActive

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LocalPlaylistOrderSheet(
    playlist: LocalOfflineRepository.OfflinePlaylist,
    tracksByUrl: Map<String, GeneratedTrack>,
    onDismiss: () -> Unit,
    onSave: suspend (List<String>) -> Unit,
) {
    val editState = rememberLocalLibraryEditState()
    var order by remember(playlist.id, playlist.trackUrls) { mutableStateOf(playlist.trackUrls) }
    var lastLoadedOrder by remember(playlist.id) { mutableStateOf(playlist.trackUrls) }
    var refreshed by remember(playlist.id) { mutableStateOf(false) }
    val listState = rememberLazyListState()
    val haptic = LocalHapticFeedback.current
    val edgeZone = with(LocalDensity.current) { 48.dp.toPx() }
    val maxScrollStep = with(LocalDensity.current) { 8.dp.toPx() }
    var draggedUrl by remember { mutableStateOf<String?>(null) }
    var dragOffset by remember { mutableFloatStateOf(0f) }

    fun move(url: String, destination: Int) {
        val source = order.indexOf(url)
        if (source < 0 || destination !in order.indices || source == destination) return
        order = order.toMutableList().apply { add(destination, removeAt(source)) }
    }

    fun endDrag() {
        draggedUrl = null
        dragOffset = 0f
    }

    fun reorderUnderDrag(url: String) {
        val visible = listState.layoutInfo.visibleItemsInfo
        val source = visible.firstOrNull { it.key == url } ?: return
        val center = source.offset + source.size / 2f + dragOffset
        val target = visible.firstOrNull {
            it.key != url && center >= it.offset && center < it.offset + it.size
        } ?: return
        if (order.getOrNull(target.index) != target.key) return
        dragOffset += (source.offset - target.offset).toFloat()
        move(url, target.index)
    }

    LaunchedEffect(playlist.trackUrls) {
        if (lastLoadedOrder != playlist.trackUrls) {
            endDrag()
            refreshed = true
            lastLoadedOrder = playlist.trackUrls
        }
    }
    LaunchedEffect(draggedUrl) {
        val url = draggedUrl ?: return@LaunchedEffect
        while (isActive && draggedUrl == url) {
            withFrameNanos { }
            val layout = listState.layoutInfo
            val source = layout.visibleItemsInfo.firstOrNull { it.key == url } ?: continue
            val center = source.offset + source.size / 2f + dragOffset
            val aboveZone = (layout.viewportStartOffset + edgeZone - center) / edgeZone
            val belowZone = (center - layout.viewportEndOffset + edgeZone) / edgeZone
            val step = (belowZone.coerceIn(0f, 1f) - aboveZone.coerceIn(0f, 1f)) * maxScrollStep
            if (step != 0f) {
                dragOffset += listState.scrollBy(step)
                reorderUnderDrag(url)
            }
        }
    }

    ModalBottomSheet(
        onDismissRequest = { if (!editState.saving) onDismiss() },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(Modifier.fillMaxWidth().adaptiveContentWidth(maxWidth = 640.dp)) {
            Text(
                stringResource(R.string.local_edit_playlist_order),
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
            )
            if (refreshed) {
                Text(
                    stringResource(R.string.local_playlist_order_refreshed),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp),
                )
            }
            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f, fill = false),
                contentPadding = PaddingValues(horizontal = 8.dp),
            ) {
                itemsIndexed(order, key = { _, url -> url }) { index, url ->
                    val track = tracksByUrl[LocalOfflineRepository.normalizeUrl(url)]
                    val isDragging = draggedUrl == url
                    ListItem(
                        headlineContent = {
                            Text(
                                track?.name ?: stringResource(R.string.local_unavailable_track),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        leadingContent = { Text((index + 1).toString()) },
                        trailingContent = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                IconButton(onClick = { move(url, index - 1) }, enabled = index > 0 && !editState.saving) {
                                    Icon(Icons.Filled.ArrowUpward, stringResource(R.string.local_move_track_up))
                                }
                                IconButton(onClick = { move(url, index + 1) }, enabled = index < order.lastIndex && !editState.saving) {
                                    Icon(Icons.Filled.ArrowDownward, stringResource(R.string.local_move_track_down))
                                }
                                Icon(
                                    Icons.Filled.DragHandle,
                                    stringResource(R.string.queue_drag_hint),
                                    modifier = Modifier.size(48.dp).pointerInput(url, playlist.trackUrls, editState.saving) {
                                        if (editState.saving) return@pointerInput
                                        detectDragGestures(
                                            onDragStart = {
                                                draggedUrl = url
                                                dragOffset = 0f
                                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                            },
                                            onDragEnd = ::endDrag,
                                            onDragCancel = ::endDrag,
                                        ) { change, delta ->
                                            if (draggedUrl != url) return@detectDragGestures
                                            change.consume()
                                            dragOffset += delta.y
                                            reorderUnderDrag(url)
                                        }
                                    }.padding(12.dp),
                                )
                            }
                        },
                        modifier = Modifier.zIndex(if (isDragging) 1f else 0f).graphicsLayer {
                            translationY = if (isDragging) dragOffset else 0f
                        },
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.End,
            ) {
                TextButton(onClick = onDismiss, enabled = !editState.saving) { Text(stringResource(R.string.common_cancel)) }
                Button(onClick = { editState.launch(onDismiss) { onSave(order) } }, enabled = order != playlist.trackUrls && !editState.saving) {
                    Text(stringResource(R.string.common_save))
                }
            }
        }
    }
}
