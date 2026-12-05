@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.lastwave.app.ui.player

import androidx.compose.material.icons.outlined.AddCircleOutline
import androidx.compose.material.icons.filled.CheckCircle
import com.lastwave.app.data.playlist.isLikedIn
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.ui.graphics.luminance
import androidx.compose.foundation.combinedClickable
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.lastwave.app.ui.common.PredictiveBackScreen
import com.lastwave.app.playback.haptics.MusicHapticsConfig
import com.lastwave.app.playback.haptics.MusicHapticsEngineMode
import com.lastwave.app.playback.haptics.MusicHapticsIntensity
import com.lastwave.app.playback.haptics.MusicHapticsMode
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.HorizontalDivider
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateIntAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.runtime.derivedStateOf
import androidx.compose.ui.graphics.lerp
import kotlin.math.cos
import kotlin.math.sin
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import kotlin.math.roundToInt
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import com.lastwave.app.ui.common.adaptiveContentWidth
import com.lastwave.app.ui.common.isTabletOrWideScreen
import com.lastwave.app.ui.theme.LocalMd3NavBar
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.layout.ContentScale
import coil.compose.AsyncImage
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.AllInclusive
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.ClearAll
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.FastRewind
import androidx.compose.material.icons.filled.FormatQuote
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.RepeatOne
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.VolumeMute
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material.icons.filled.SmartDisplay
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.automirrored.filled.ArrowForwardIos
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.SuggestionChipDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.zIndex
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.palette.graphics.Palette
import com.lastwave.app.R
import com.lastwave.app.data.localmusic.LocalMusicLibrary
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import androidx.media3.common.Player
import com.lastwave.app.data.generate.GeneratedTrack
import com.lastwave.app.data.lyrics.LyricsRepository
import com.lastwave.app.data.lyrics.LyricsResult
import com.lastwave.app.data.lyrics.LyricsSyncType
import kotlinx.coroutines.flow.update
import com.lastwave.app.data.playlist.PlaylistRepository
import com.lastwave.app.data.playlist.SavedPlaylist
import com.lastwave.app.data.playlist.LIKED_SONGS_MODE
import com.lastwave.app.playback.MusicPlayer
import com.lastwave.app.playback.MusicPlayerState
import com.lastwave.app.playback.PlaybackChromeState
import com.lastwave.app.playback.formatSampleRateKHz
import com.lastwave.app.playback.withoutProgress
import com.lastwave.app.playback.isSpatialAudioCodec
import com.lastwave.app.playback.qualityBadgeLabel
import com.lastwave.app.playback.SignalPathReport
import com.lastwave.app.playback.PlaybackProgressState
import com.lastwave.app.data.artwork.ArtworkNormalizer
import com.lastwave.app.playback.PlayableTrack
import com.lastwave.app.playback.toGeneratedTrack
import com.lastwave.app.playback.resolve.MetadataLog
import com.lastwave.app.ui.common.ArtworkImage
import com.lastwave.app.ui.common.ArtworkViewModel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import com.lastwave.app.ui.common.ExpressiveInlineLoadingIndicator
import com.lastwave.app.ui.common.ExpressiveMotion
import com.lastwave.app.ui.common.PlaylistCover
import com.lastwave.app.ui.common.TrackContextMenuSheet
import com.lastwave.app.playback.isWebDavTrack
import com.lastwave.app.ui.common.TrackMenuCapabilities
import com.lastwave.app.ui.common.TrackMenuTarget
import com.lastwave.app.ui.common.GroupGap
import com.lastwave.app.ui.common.groupPositionFor
import com.lastwave.app.ui.common.groupShape
import com.lastwave.app.ui.theme.LocalIsDarkTheme
import com.lastwave.app.ui.theme.LocalLiquidGlassBackdrop
import com.lastwave.app.ui.theme.isLiquidGlassBackdropSupported
import com.lastwave.app.ui.theme.liquidGlassContainerColor
import com.lastwave.app.ui.theme.liquidGlassSource
import com.lastwave.app.ui.theme.LocalLiquidGlassOverlayBackdrop
import com.lastwave.app.ui.theme.LiquidGlassPreset
import com.lastwave.app.ui.theme.Backdrop
import com.lastwave.app.ui.theme.rememberLayerBackdrop
import android.graphics.Bitmap
import androidx.compose.animation.core.Animatable
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.core.graphics.scale
import kotlinx.coroutines.isActive
import java.nio.IntBuffer
import kotlin.time.Duration.Companion.seconds
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlin.math.abs


internal var isQueueLockedState by mutableStateOf(false)

private data class QueueMenuSelection(val queue: List<PlayableTrack>, val index: Int, val revision: Any)

internal data class QueueDragMove(
    val queue: List<PlayableTrack>,
    val keys: List<String>,
    val currentIndex: Int,
) {
    fun matches(queue: List<PlayableTrack>, currentIndex: Int): Boolean =
        this.queue == queue && this.currentIndex == currentIndex
}

internal fun queueDragMove(
    queue: List<PlayableTrack>,
    keys: List<String>,
    currentIndex: Int,
    source: Int,
    target: Int,
): QueueDragMove? {
    val movedCurrentIndex = when {
        currentIndex == source -> target
        source < target && currentIndex in (source + 1)..target -> currentIndex - 1
        target < source && currentIndex in target until source -> currentIndex + 1
        else -> currentIndex
    }
    val reorderedQueue = queue.toMutableList().apply { add(target, removeAt(source)) }
    if (reorderedQueue == queue && movedCurrentIndex == currentIndex) return null
    val reorderedKeys = keys.toMutableList().apply { add(target, removeAt(source)) }
    return QueueDragMove(reorderedQueue, reorderedKeys, movedCurrentIndex)
}

internal data class QueueRemovalUndo(
    val track: PlayableTrack,
    val index: Int,
    val remainingQueue: List<PlayableTrack>,
    val queueGeneration: Long,
    val isCasting: Boolean,
) {
    fun canRestore(state: MusicPlayerState): Boolean =
        state.queue.isNotEmpty() && state.queue == remainingQueue &&
            state.queueGeneration == queueGeneration && state.isCasting == isCasting
}

private data class PendingQueueMove(val move: QueueDragMove, val playbackGeneration: Long)

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
internal fun QueuePanel(
    state: MusicPlayerState,
    player: MusicPlayer,
    bottomPadding: androidx.compose.ui.unit.Dp = 0.dp,
    modifier: Modifier = Modifier,
) {
    val isQueueLocked = isQueueLockedState
    val listState = rememberLazyListState()
    val haptics = LocalHapticFeedback.current
    val largeText = LocalDensity.current.fontScale >= 1.3f
    val translucentRows = isLiquidGlassBackdropSupported() && LocalLiquidGlassBackdrop.current != null
    val unknownArtist = stringResource(R.string.earhaven_unknown_artist)
    val moveUpLabel = stringResource(R.string.earhaven_queue_move_up)
    val moveDownLabel = stringResource(R.string.earhaven_queue_move_down)
    val undoTimeoutMillis = LocalAccessibilityManager.current
        ?.calculateRecommendedTimeoutMillis(3000L, containsText = true, containsControls = true)
        ?: 3000L
    val showLastQueueRemovalUndo by rememberUpdatedState(LocalShowLastQueueRemovalUndo.current)
    val scope = rememberCoroutineScope()
    val playbackGeneration = player.playRequestGeneration.get()
    var draggingKey by remember { mutableStateOf<String?>(null) }
    var draggingRevision by remember { mutableStateOf<Any?>(null) }
    var draggingIndex by remember { mutableIntStateOf(-1) }
    var dragOffsetY by remember { mutableFloatStateOf(0f) }
    var dragStartOffsetY by remember { mutableFloatStateOf(0f) }
    var pendingMove by remember { mutableStateOf<PendingQueueMove?>(null) }
    var confirmedMove by remember { mutableStateOf<QueueDragMove?>(null) }
    var menuSelection by remember { mutableStateOf<QueueMenuSelection?>(null) }
    var edgeScrollJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    fun cancelEdgeScroll() {
        edgeScrollJob?.cancel()
        edgeScrollJob = null
    }
    fun resetDrag() {
        cancelEdgeScroll()
        draggingKey = null
        draggingRevision = null
        dragOffsetY = 0f
    }
    DisposableEffect(Unit) {
        onDispose { cancelEdgeScroll() }
    }

    // Stable keys so animateItem() can animate moves instead of treating
    // every shifted row as a new item. Duplicates get occurrence suffixes.
    val defaultQueueKeys = remember(state.queue) {
        val counts = mutableMapOf<String, Int>()
        state.queue.map { item ->
            val base = item.videoId ?: item.playbackUrl
                ?: "${item.artist}|${item.title}|${item.album}"
            val n = counts.getOrDefault(base, 0)
            counts[base] = n + 1
            "$base#$n"
        }
    }
    val observedMove = pendingMove
    val acknowledgedMove = observedMove?.takeIf { it.playbackGeneration == playbackGeneration }
        ?.move?.takeIf { it.matches(state.queue, state.currentIndex) }
    val queueKeys = acknowledgedMove?.keys
        ?: confirmedMove?.takeIf { it.queue == state.queue }?.keys
        ?: defaultQueueKeys
    // Duplicate occurrences can take each other's keys when the list changes.
    // Reset gestures tied to the old list to keep them from removing a neighbor.
    val queueRevision = remember(state.queue, queueKeys, state.currentIndex, playbackGeneration, isQueueLocked) { Any() }
    val currentQueue by rememberUpdatedState(state.queue)
    val currentIndex by rememberUpdatedState(state.currentIndex)
    val currentPlaybackGeneration by rememberUpdatedState(playbackGeneration)
    val currentQueueKeys by rememberUpdatedState(queueKeys)
    val currentQueueRevision by rememberUpdatedState(queueRevision)
    val shuffleUpcoming = remember(state.queue, state.currentIndex, state.shuffleEnabled, state.repeatMode) {
        if (state.shuffleEnabled) runCatching { player.peekUpcomingIndices(3) }.getOrDefault(emptyList())
        else emptyList()
    }.filter { it in state.queue.indices && it != state.currentIndex }
    val queueStartIndex = if (shuffleUpcoming.isEmpty()) 0 else 1
    val currentQueueStartIndex by rememberUpdatedState(queueStartIndex)

    fun isMoveAllowed(): Boolean {
        val live = player.state.value
        return !isQueueLockedState && pendingMove == null &&
            live.queue == currentQueue && live.currentIndex == currentIndex &&
            player.playRequestGeneration.get() == currentPlaybackGeneration
    }

    fun requestMove(source: Int, target: Int): Boolean {
        if (!isMoveAllowed() || source !in currentQueue.indices || target !in currentQueue.indices) return false
        val move = queueDragMove(currentQueue, currentQueueKeys, currentIndex, source, target) ?: return false
        listState.requestScrollToItem(listState.firstVisibleItemIndex, listState.firstVisibleItemScrollOffset)
        draggingIndex = target
        pendingMove = PendingQueueMove(move, currentPlaybackGeneration)
        player.moveQueueItem(source, target)
        runCatching { haptics.performHapticFeedback(HapticFeedbackType.SegmentFrequentTick) }
        return true
    }

    fun moveDraggedItem() {
        if (draggingRevision !== currentQueueRevision || !isMoveAllowed()) return
        val key = draggingKey ?: return
        val source = currentQueueKeys.indexOf(key)
        val visible = listState.layoutInfo.visibleItemsInfo
        val draggedInfo = visible.firstOrNull { it.key == key } ?: return
        // Wait for both composition and layout to acknowledge the last move; otherwise
        // another pointer/scroll callback can move the neighbor now at the old index.
        if (source !in currentQueue.indices || source != draggingIndex ||
            draggedInfo.index != source + currentQueueStartIndex
        ) return
        val center = dragStartOffsetY + dragOffsetY + draggedInfo.size / 2f
        val target = visible.firstOrNull { info ->
            val queueIndex = info.index - currentQueueStartIndex
            queueIndex != source && currentQueueKeys.getOrNull(queueIndex) == info.key &&
                center >= info.offset && center <= info.offset + info.size &&
                (if (queueIndex > source) center > info.offset + info.size / 2f
                else center < info.offset + info.size / 2f)
        } ?: return
        requestMove(source, target.index - currentQueueStartIndex)
    }
    // Abort a stale drag if the queue itself changes underneath us
    // (track ended, clear-upcoming, fresh playQueue, …).
    LaunchedEffect(state.queue, state.currentIndex, playbackGeneration, isQueueLocked) {
        if (pendingMove !== observedMove) return@LaunchedEffect
        if (acknowledgedMove != null) confirmedMove = acknowledgedMove
        else if (confirmedMove?.queue != state.queue) confirmedMove = null
        pendingMove = null
        if (isQueueLocked || acknowledgedMove == null) {
            resetDrag()
        } else if (draggingKey != null) {
            draggingRevision = queueRevision
        }
    }
    LaunchedEffect(pendingMove) {
        val move = pendingMove ?: return@LaunchedEffect
        delay(750L)
        if (pendingMove === move) {
            pendingMove = null
            resetDrag()
        }
    }
    // Follow the now-playing song in long queues: auto-scroll on every track
    // change (and on first open), unless the user is dragging or has manually
    // scrolled within the last few seconds. The eye button still jumps on demand.
    var userScrollHoldUntil by remember { mutableLongStateOf(0L) }
    LaunchedEffect(listState.isScrollInProgress) {
        if (listState.isScrollInProgress) userScrollHoldUntil = System.currentTimeMillis() + 3_000L
    }
    LaunchedEffect(state.currentIndex, state.queue.size) {
        if (draggingKey != null || state.queue.isEmpty()) return@LaunchedEffect
        if (System.currentTimeMillis() < userScrollHoldUntil) return@LaunchedEffect
        val target = state.currentIndex.coerceIn(0, state.queue.size - 1)
        val listIndex = if (target == 0 && !largeText) 0 else target + queueStartIndex
        runCatching { listState.animateScrollToItem(listIndex) }
    }

    var recentlyRemoved by remember { mutableStateOf<QueueRemovalUndo?>(null) }
    var undoJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    var restoringUndo by remember { mutableStateOf(false) }
    fun clearUndo() {
        recentlyRemoved = null
        undoJob?.cancel()
        undoJob = null
        restoringUndo = false
    }

    val shownUndo = recentlyRemoved?.takeIf { it.canRestore(state) }
    val observedRemoval = recentlyRemoved
    LaunchedEffect(state.queue, state.queueGeneration, state.isCasting) {
        if (observedRemoval != null && recentlyRemoved === observedRemoval && shownUndo == null) {
            clearUndo()
        }
    }

    fun playTrack(index: Int) = player.onMain {
        if (pendingMove == null && draggingKey == null && currentQueueRevision === queueRevision &&
            player.state.value.queue == state.queue && player.playRequestGeneration.get() == playbackGeneration
        ) {
            player.seekToQueueItem(index)
        }
    }

    fun removeTrack(index: Int, expectedQueue: List<PlayableTrack>, revision: Any): Boolean {
        if (isQueueLockedState || draggingKey != null || pendingMove != null ||
            currentQueueRevision !== revision || player.state.value.queue != expectedQueue ||
            player.playRequestGeneration.get() != playbackGeneration
        ) return false
        val track = expectedQueue.getOrNull(index) ?: return false
        var queueEmptied = false
        val removed = player.removeQueueItemOnMain(index, expectedTrack = track) { undo ->
            queueEmptied = true
            clearUndo()
            showLastQueueRemovalUndo(track.title, undo)
        }
        if (removed && !queueEmptied) {
            clearUndo()
            recentlyRemoved = QueueRemovalUndo(
                track = track,
                index = index,
                remainingQueue = expectedQueue.toMutableList().apply { removeAt(index) },
                queueGeneration = state.queueGeneration,
                isCasting = state.isCasting,
            )
            undoJob = scope.launch {
                delay(undoTimeoutMillis)
                recentlyRemoved = null
            }
        }
        if (removed) haptics.performHapticFeedback(HapticFeedbackType.ToggleOff)
        return removed
    }

    Box(modifier = modifier) {
    Column(Modifier.fillMaxSize()) {
        if (state.queue.isNotEmpty()) {
            Row(
                Modifier.fillMaxWidth().padding(vertical = 10.dp, horizontal = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        pluralStringResource(R.plurals.downloads_count_tracks, state.queue.size, state.queue.size),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                    )
                    if (state.currentIndex in state.queue.indices) {
                        Text(
                            stringResource(R.string.earhaven_queue_position, state.currentIndex + 1),
                            style = MaterialTheme.typography.bodySmall,
                            color = Color.White.copy(alpha = 0.88f),
                        )
                    }
                    if (state.isEndlessQueue && !state.sleepTimerAtQueueEnd) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            val foreground = Color.White.copy(alpha = 0.88f)
                            Icon(
                                imageVector = Icons.Filled.AllInclusive,
                                contentDescription = null,
                                tint = foreground,
                                modifier = Modifier.size(16.dp),
                            )
                            Text(
                                stringResource(R.string.earhaven_queue_unlimited),
                                style = MaterialTheme.typography.bodySmall,
                                color = foreground,
                            )
                        }
                    }
                }
                PlayerGlassActionGroup {
                    val foreground = LocalContentColor.current
                    val buttonColors = IconButtonDefaults.iconButtonColors(
                        contentColor = foreground,
                        disabledContentColor = foreground.copy(alpha = 0.38f),
                    )
                    IconButton(
                        onClick = {
                            userScrollHoldUntil = 0L
                            scope.launch { listState.animateScrollToItem(state.currentIndex + queueStartIndex) }
                        },
                        enabled = state.currentIndex in state.queue.indices,
                        modifier = Modifier.size(48.dp),
                        colors = buttonColors,
                    ) {
                        Icon(
                            Icons.Filled.Visibility,
                            stringResource(R.string.earhaven_queue_scroll_current),
                        )
                    }
                    VerticalDivider(Modifier.height(18.dp), color = foreground.copy(alpha = 0.23f))
                    IconButton(
                        onClick = {
                            if (!isQueueLockedState && player.state.value.queue == state.queue &&
                                player.playRequestGeneration.get() == playbackGeneration
                            ) {
                                clearUndo()
                                haptics.performHapticFeedback(HapticFeedbackType.ContextClick)
                                player.clearQueueKeepCurrent()
                            }
                        },
                        enabled = state.currentIndex in state.queue.indices && state.queue.size > 1 && !isQueueLocked,
                        modifier = Modifier.size(48.dp),
                        colors = buttonColors,
                    ) {
                        Icon(Icons.Filled.Delete, stringResource(R.string.earhaven_queue_clear))
                    }
                }
            }
        }
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize().clipToBounds(),
            contentPadding = PaddingValues(bottom = bottomPadding + 12.dp),
            verticalArrangement = Arrangement.spacedBy(GroupGap),
        ) {
            if (state.queue.isEmpty()) {
                item {
                    Column(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 32.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(Icons.AutoMirrored.Filled.QueueMusic, contentDescription = null, tint = Color.White)
                        Text(
                            stringResource(R.string.wave_widget_no_up_next),
                            style = MaterialTheme.typography.titleMedium,
                            textAlign = TextAlign.Center,
                            color = Color.White,
                        )
                    }
                }
            }
            if (shuffleUpcoming.isNotEmpty()) {
                item(key = "queue_shuffle_preview") {
                    Surface(
                        modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp),
                        shape = RoundedCornerShape(20.dp),
                        color = MaterialTheme.colorScheme.surfaceContainer.copy(alpha = if (translucentRows) 0.92f else 1f),
                    ) {
                        Column(
                            Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                stringResource(R.string.earhaven_queue_shuffle_order),
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp).semantics { heading() },
                                style = MaterialTheme.typography.labelLarge,
                            )
                            shuffleUpcoming.forEach { queueIndex ->
                                val item = state.queue[queueIndex]
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(12.dp))
                                        .clickable { playTrack(queueIndex) }
                                        .padding(horizontal = 6.dp, vertical = 6.dp),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    PlayerArtwork(item, Modifier.size(36.dp), 8.dp)
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            item.title,
                                            maxLines = if (largeText) 2 else 1,
                                            overflow = TextOverflow.Ellipsis,
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                        if (item.artist.isNotBlank()) {
                                            Text(
                                                if (item.artist == LocalMusicLibrary.UNKNOWN_ARTIST) unknownArtist else item.artist,
                                                maxLines = if (largeText) 2 else 1,
                                                overflow = TextOverflow.Ellipsis,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            itemsIndexed(
                state.queue,
                key = { index, _ -> queueKeys.getOrNull(index) ?: index.toString() },
                contentType = { _, _ -> "queue_item" },
            ) { index, item ->
                val isCurrent = index == state.currentIndex
                val stableKey = queueKeys.getOrNull(index) ?: index.toString()
                val isDragging = stableKey == draggingKey
                val dragTranslationY by remember(stableKey) {
                    derivedStateOf {
                        if (stableKey == draggingKey) {
                            dragStartOffsetY + dragOffsetY - (listState.layoutInfo.visibleItemsInfo
                                .firstOrNull { it.key == stableKey }?.offset ?: dragStartOffsetY.toInt())
                        } else 0f
                    }
                }
                val rowOffsetY = remember(stableKey) { Animatable(0f) }
                fun finishDrag() {
                    if (draggingKey != stableKey) return
                    cancelEdgeScroll()
                    val offset = dragTranslationY
                    scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                        rowOffsetY.snapTo(offset)
                        resetDrag()
                        rowOffsetY.animateTo(0f, ExpressiveMotion.effectsDefault())
                    }
                }
                val position = groupPositionFor(index, state.queue.size)
                val itemShape = groupShape(position)

                val dismissState = key(queueRevision) {
                    androidx.compose.material3.rememberSwipeToDismissBoxState(
                        confirmValueChange = { dismissValue ->
                            dismissValue == androidx.compose.material3.SwipeToDismissBoxValue.EndToStart &&
                                removeTrack(index, state.queue, queueRevision)
                        },
                    )
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .zIndex(if (isDragging || rowOffsetY.value != 0f) 10f else 0f)
                        .animateItem(
                            fadeInSpec = null,
                            fadeOutSpec = null,
                            placementSpec = if (isDragging) null else ExpressiveMotion.effectsDefault(),
                        )
                        .graphicsLayer {
                            // Compensate the new layout origin immediately, without an animation frame of lag.
                            translationY = if (isDragging) dragTranslationY else rowOffsetY.value
                            shadowElevation = if (isDragging) 18f else 0f
                            alpha = if (isDragging) 0.96f else 1f
                        },
                ) {
                    androidx.compose.material3.SwipeToDismissBox(
                        state = dismissState,
                        enableDismissFromStartToEnd = false,
                        enableDismissFromEndToStart = !isQueueLocked && draggingKey == null && pendingMove == null,
                        modifier = Modifier.fillMaxWidth(),
                        backgroundContent = {
                            if (dismissState.dismissDirection == androidx.compose.material3.SwipeToDismissBoxValue.EndToStart) {
                                Box(
                                    Modifier
                                        .fillMaxSize()
                                        .clip(itemShape)
                                        .background(MaterialTheme.colorScheme.errorContainer)
                                        .padding(horizontal = 24.dp),
                                    contentAlignment = Alignment.CenterEnd
                                ) {
                                    Icon(
                                        Icons.Filled.DeleteOutline,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onErrorContainer,
                                    )
                                }
                            }
                        },
                        content = {
                            val colors = MaterialTheme.colorScheme
                            val currentTrackLabel = stringResource(R.string.earhaven_player_now_playing)
                            val removeTrackLabel = stringResource(R.string.menu_remove_from_queue)
                            val secondaryText = if (isCurrent) colors.onPrimaryContainer else colors.onSurfaceVariant
                            Surface(
                                onClick = { playTrack(index) },
                                shape = itemShape,
                                color = if (isCurrent) {
                                    colors.primaryContainer.copy(alpha = if (translucentRows) 0.95f else 1f)
                                } else {
                                    colors.surfaceContainerHigh.copy(alpha = if (translucentRows) 0.92f else 1f)
                                },
                                contentColor = if (isCurrent) colors.onPrimaryContainer else colors.onSurface,
                                modifier = Modifier.fillMaxWidth().semantics {
                                    if (isCurrent) stateDescription = currentTrackLabel
                                    if (!isQueueLocked && draggingKey == null && pendingMove == null) {
                                        customActions = buildList {
                                            if (index > 0 &&
                                                (state.queue[index - 1] != item || state.currentIndex in (index - 1)..index)
                                            ) {
                                                add(CustomAccessibilityAction(moveUpLabel) {
                                                    currentQueueRevision === queueRevision && draggingKey == null &&
                                                        requestMove(index, index - 1)
                                                })
                                            }
                                            if (index < state.queue.lastIndex &&
                                                (state.queue[index + 1] != item || state.currentIndex in index..(index + 1))
                                            ) {
                                                add(CustomAccessibilityAction(moveDownLabel) {
                                                    currentQueueRevision === queueRevision && draggingKey == null &&
                                                        requestMove(index, index + 1)
                                                })
                                            }
                                            add(CustomAccessibilityAction(removeTrackLabel) {
                                                removeTrack(index, state.queue, queueRevision)
                                            })
                                        }
                                    }
                                },
                            ) {
                                Row(
                                    Modifier.fillMaxWidth().padding(start = 10.dp, end = 2.dp, top = 8.dp, bottom = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    PlayerArtwork(item, Modifier.size(48.dp), 11.dp)
                                    Column(
                                        Modifier.weight(1f).padding(start = 10.dp, end = 2.dp),
                                        verticalArrangement = Arrangement.spacedBy(2.dp),
                                    ) {
                                        if (isCurrent) {
                                            Text(
                                                currentTrackLabel,
                                                modifier = Modifier.clearAndSetSemantics { },
                                                style = MaterialTheme.typography.labelMedium,
                                                fontWeight = FontWeight.Bold,
                                            )
                                        }
                                        Text(
                                            item.title,
                                            maxLines = if (largeText) 3 else 1,
                                            overflow = TextOverflow.Ellipsis,
                                            style = MaterialTheme.typography.titleMedium,
                                            fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.SemiBold,
                                        )
                                        if (item.artist.isNotBlank()) {
                                            Text(
                                                if (item.artist == LocalMusicLibrary.UNKNOWN_ARTIST) unknownArtist else item.artist,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = secondaryText,
                                                maxLines = if (largeText) 2 else 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    }
                                    IconButton(
                                        onClick = { menuSelection = QueueMenuSelection(state.queue, index, queueRevision) },
                                        enabled = !item.isWebDavTrack() || !isQueueLocked,
                                        modifier = Modifier.size(48.dp),
                                        colors = IconButtonDefaults.iconButtonColors(
                                            contentColor = secondaryText,
                                            disabledContentColor = secondaryText.copy(alpha = 0.38f),
                                        ),
                                    ) {
                                        Icon(
                                            Icons.Filled.MoreVert,
                                            contentDescription = stringResource(R.string.player_menu_cd),
                                        )
                                    }
                                    if (!isQueueLocked && state.queue.size > 1) {
                                        Icon(
                                            Icons.Filled.DragHandle,
                                            stringResource(R.string.queue_drag_hint),
                                            tint = secondaryText,
                                            modifier = Modifier
                                                .size(48.dp)
                                                .clip(RoundedCornerShape(14.dp))
                                                .background(
                                                    if (isDragging) colors.primary.copy(alpha = 0.18f) else Color.Transparent,
                                                )
                                                .pointerInput(stableKey) {
                                                    detectVerticalDragGestures(
                                                        onDragStart = {
                                                            if (!isMoveAllowed()) return@detectVerticalDragGestures
                                                            val source = currentQueueKeys.indexOf(stableKey)
                                                            val info = listState.layoutInfo.visibleItemsInfo
                                                                .firstOrNull { it.key == stableKey && it.index == source + currentQueueStartIndex }
                                                                ?: return@detectVerticalDragGestures
                                                            draggingKey = stableKey
                                                            draggingRevision = currentQueueRevision
                                                            draggingIndex = source
                                                            dragStartOffsetY = info.offset + rowOffsetY.value
                                                            dragOffsetY = 0f
                                                            cancelEdgeScroll()
                                                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                                        },
                                                        onDragEnd = { finishDrag() },
                                                        onDragCancel = { finishDrag() },
                                                        onVerticalDrag = { _, dragAmount ->
                                                            if (draggingKey != stableKey) return@detectVerticalDragGestures
                                                            dragOffsetY += dragAmount
                                                            moveDraggedItem()
                                                            val layoutInfo = listState.layoutInfo
                                                            val draggedInfo = layoutInfo.visibleItemsInfo.firstOrNull { it.key == stableKey }
                                                                ?: return@detectVerticalDragGestures
                                                            val draggedCenter = dragStartOffsetY + dragOffsetY + draggedInfo.size / 2f

                                                            val viewportStart = runCatching { layoutInfo.viewportStartOffset }.getOrDefault(0)
                                                            val viewportEnd = runCatching { layoutInfo.viewportEndOffset }.getOrDefault(0)
                                                            if (viewportEnd <= viewportStart) {
                                                                cancelEdgeScroll()
                                                                return@detectVerticalDragGestures
                                                            }
                                                            val edgeZone = 180
                                                            val direction = when {
                                                                draggedCenter < viewportStart + edgeZone -> -1f
                                                                draggedCenter > viewportEnd - edgeZone -> 1f
                                                                else -> 0f
                                                            }
                                                            if (direction == 0f) {
                                                                cancelEdgeScroll()
                                                            } else if (edgeScrollJob?.isActive != true) {
                                                                edgeScrollJob = scope.launch {
                                                                    while (isActive) {
                                                                        androidx.compose.runtime.withFrameNanos { }
                                                                        val scrolled = listState.scrollBy(direction * 10f)
                                                                        moveDraggedItem()
                                                                        if (scrolled == 0f) break
                                                                    }
                                                                }
                                                            }
                                                        },
                                                    )
                                                }
                                                .padding(12.dp),
                                        )
                                    }
                                }
                            }
                        }
                    )
                }
            }
        }
    }

    AnimatedVisibility(
        visible = shownUndo != null,
        enter = slideInVertically { it } + fadeIn(),
        exit = slideOutVertically { it } + fadeOut(),
        modifier = Modifier
            .align(Alignment.BottomCenter)
            .padding(bottom = 16.dp + bottomPadding)
            .padding(horizontal = 20.dp),
    ) {
        val removed = shownUndo
        if (removed != null) {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.inverseSurface,
                contentColor = MaterialTheme.colorScheme.inverseOnSurface,
                tonalElevation = 6.dp,
                shadowElevation = 8.dp,
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = stringResource(R.string.earhaven_queue_removed, removed.track.title),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        maxLines = if (largeText) 3 else 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f).padding(end = 8.dp).semantics {
                            liveRegion = LiveRegionMode.Polite
                        },
                    )
                    TextButton(
                        onClick = {
                            if (recentlyRemoved === removed && !restoringUndo) {
                                undoJob?.cancel()
                                restoringUndo = true
                                undoJob = scope.launch {
                                    try {
                                        if (player.restoreQueueItem(removed.index, removed.track, removed::canRestore)) {
                                            haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                                        }
                                    } finally {
                                        if (recentlyRemoved === removed) clearUndo()
                                    }
                                }
                            }
                        },
                        enabled = !restoringUndo,
                        colors = ButtonDefaults.textButtonColors(
                            contentColor = MaterialTheme.colorScheme.inversePrimary
                        ),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.earhaven_queue_undo),
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
            }
        }
    }
}

    menuSelection?.let { (queue, index, revision) ->
        val itemTrack = queue[index]
        val canRemove = !isQueueLocked && state.queue == queue && queueRevision === revision && pendingMove == null
        if (itemTrack.isWebDavTrack()) {
            AlertDialog(
                onDismissRequest = { menuSelection = null },
                title = { Text(itemTrack.title, maxLines = 3, overflow = TextOverflow.Ellipsis) },
                confirmButton = {
                    TextButton(
                        enabled = canRemove,
                        onClick = {
                            removeTrack(index, queue, revision)
                            menuSelection = null
                        },
                    ) { Text(stringResource(R.string.webdav_remove_from_queue)) }
                },
                dismissButton = {
                    TextButton(onClick = { menuSelection = null }) {
                        Text(stringResource(R.string.common_cancel))
                    }
                },
            )
        } else {
            TrackContextMenuSheet(
                target = TrackMenuTarget.Track(itemTrack.title, itemTrack.artist, itemTrack.album.orEmpty()),
                capabilities = TrackMenuCapabilities(),
                playableTrack = itemTrack,
                onDismiss = { menuSelection = null },
                onRemoveFromQueue = if (canRemove) ({ removeTrack(index, queue, revision) }) else null,
            )
        }
    }
}
