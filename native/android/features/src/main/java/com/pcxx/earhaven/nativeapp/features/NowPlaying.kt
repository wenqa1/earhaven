package com.pcxx.earhaven.nativeapp.features

import android.animation.ValueAnimator
import android.graphics.BitmapFactory
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pcxx.earhaven.nativeapp.domain.AudioItem
import com.pcxx.earhaven.nativeapp.domain.PlaybackMode
import com.pcxx.earhaven.nativeapp.domain.SleepTimerState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun NowPlaying(track: AudioItem, model: PlayerPresentation, onClose: () -> Unit, onQueue: () -> Unit) {
    val playback by model.state.collectAsState()
    val motion = ValueAnimator.areAnimatorsEnabled()
    val density = LocalDensity.current
    val closeDistance = with(density) { 86.dp.toPx() }
    val flingDistance = with(density) { 16.dp.toPx() }
    val flingSpeed = with(density) { 850.dp.toPx() }
    val haptics = LocalHapticFeedback.current
    var pull by remember { mutableFloatStateOf(0f) }
    var pulling by remember { mutableStateOf(false) }
    var showSleepTimer by remember { mutableStateOf(false) }
    val pullOffset by animateFloatAsState(
        pull,
        animationSpec = if (pulling || !motion) snap() else spring(dampingRatio = 0.82f),
        label = "Player pull",
    )
    val dragToClose = Modifier.draggable(
        orientation = Orientation.Vertical,
        state = rememberDraggableState { pull = (pull + it).coerceAtLeast(0f) },
        onDragStarted = {
            pull = pullOffset
            pulling = true
        },
        onDragStopped = { velocity ->
            pulling = false
            if (pull >= closeDistance || (pull >= flingDistance && velocity > flingSpeed)) {
                haptics.performHapticFeedback(HapticFeedbackType.VirtualKey)
                onClose()
            } else {
                pull = 0f
            }
        },
    )
    val artworkTint = rememberArtworkTint(track.artworkPath, track.id)
    val backdrop by animateColorAsState(
        lerp(AppBackground, artworkTint, 0.48f),
        animationSpec = if (motion) tween(380) else snap(),
        label = "Artwork atmosphere",
    )
    Surface(Modifier.fillMaxSize().graphicsLayer { translationY = pullOffset }, color = AppBackground) {
        Column(
            Modifier.fillMaxSize()
                .background(Brush.verticalGradient(0f to backdrop, 0.64f to AppBackground))
                .windowInsetsPadding(WindowInsets.safeDrawing),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(
                Modifier.widthIn(max = 1040.dp).fillMaxWidth().padding(horizontal = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Spacer(Modifier.padding(top = 8.dp).size(30.dp, 3.dp).background(Color.White.copy(alpha = 0.34f), CircleShape))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    PlayerControl(PlayerSymbol.Back, "收起播放器", onClose)
                    Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                        Text("正在收听", color = PrimaryText, style = MaterialTheme.typography.titleSmall, modifier = Modifier.semantics { heading() })
                    }
                    PlayerControl(PlayerSymbol.Queue, "播放队列", onQueue)
                }
            }
            BoxWithConstraints(
                Modifier.weight(1f).fillMaxWidth().widthIn(max = 1040.dp).padding(horizontal = 25.dp),
                contentAlignment = Alignment.Center,
            ) {
                val wide = maxWidth >= 580.dp && maxWidth > maxHeight
                val artworkSize = if (wide) minOf(420.dp, maxWidth * 0.46f, maxHeight - 24.dp)
                else minOf(380.dp, maxWidth, (maxHeight - 280.dp).coerceAtLeast(110.dp))
                val queue = playback.queue
                val trackIndex = if (track.id == playback.current?.id) {
                    queue.indexOfFirst { it.id == track.id }
                } else {
                    -1
                }
                val canGoBack = trackIndex > 0
                val canGoForward = trackIndex in 0 until queue.lastIndex
                val scrollable = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(vertical = 12.dp)
                val cover: @Composable () -> Unit = {
                    PlayerCover(
                        track = track,
                        queue = queue,
                        playing = playback.playing,
                        canGoBack = canGoBack,
                        canGoForward = canGoForward,
                        onPrevious = model::previous,
                        onNext = model::next,
                        modifier = Modifier.size(artworkSize.coerceAtLeast(100.dp)).then(dragToClose),
                    )
                }
                if (wide) {
                    Row(scrollable, horizontalArrangement = Arrangement.spacedBy(32.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically) {
                        cover()
                        Column(Modifier.widthIn(max = 440.dp).weight(1f)) {
                            PlayerDetails(track, model, canGoBack, canGoForward, onSleepTimer = { showSleepTimer = true })
                        }
                    }
                } else {
                    Column(scrollable, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(23.dp)) {
                        cover()
                        Column(Modifier.widthIn(max = 450.dp).fillMaxWidth()) {
                            PlayerDetails(track, model, canGoBack, canGoForward, onSleepTimer = { showSleepTimer = true })
                        }
                    }
                }
            }
        }
    }
    if (showSleepTimer) {
        ModalBottomSheet(
            onDismissRequest = { showSleepTimer = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = AppBackground,
        ) {
            SleepTimerSheet(model, onDismiss = { showSleepTimer = false })
        }
    }
}

@Composable
private fun PlayerCover(
    track: AudioItem,
    queue: List<AudioItem>,
    playing: Boolean,
    canGoBack: Boolean,
    canGoForward: Boolean,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    modifier: Modifier,
) {
    val motion = ValueAnimator.areAnimatorsEnabled()
    val density = LocalDensity.current
    val changeDistance = with(density) { 58.dp.toPx() }
    val flingDistance = with(density) { 16.dp.toPx() }
    val flingSpeed = with(density) { 780.dp.toPx() }
    val haptics = LocalHapticFeedback.current
    var drag by remember { mutableFloatStateOf(0f) }
    var dragging by remember { mutableStateOf(false) }
    val offset by animateFloatAsState(
        drag,
        animationSpec = if (dragging || !motion) snap() else spring(dampingRatio = 0.79f),
        label = "Cover drag",
    )
    val coverScale by animateFloatAsState(
        if (playing) 1f else 0.94f,
        animationSpec = if (motion) spring(dampingRatio = 0.81f, stiffness = 280f) else snap(),
        label = "Cover playback state",
    )
    Box(
        modifier.draggable(
            orientation = Orientation.Horizontal,
            enabled = canGoBack || canGoForward,
            state = rememberDraggableState { delta ->
                drag = (drag + delta).coerceIn(-changeDistance * 2, changeDistance * 2)
            },
            onDragStarted = {
                drag = offset
                dragging = true
            },
            onDragStopped = { velocity ->
                dragging = false
                val commit = abs(drag) >= changeDistance ||
                    (abs(drag) >= flingDistance && abs(velocity) >= flingSpeed && drag * velocity > 0)
                if (commit && ((drag < 0 && canGoForward) || (drag > 0 && canGoBack))) {
                    haptics.performHapticFeedback(HapticFeedbackType.VirtualKey)
                    if (drag < 0) onNext() else onPrevious()
                }
                drag = 0f
            },
        ),
    ) {
        AnimatedContent(
            targetState = track,
            modifier = Modifier.fillMaxSize().graphicsLayer {
                scaleX = coverScale
                scaleY = coverScale
                translationX = if (motion) offset * 0.65f else 0f
                rotationZ = if (motion) (offset / changeDistance * 2.5f).coerceIn(-5f, 5f) else 0f
            },
            contentKey = { it.id },
            transitionSpec = {
                val from = queue.indexOfFirst { it.id == initialState.id }
                val to = queue.indexOfFirst { it.id == targetState.id }
                when {
                    !motion -> fadeIn(snap()) togetherWith fadeOut(snap())
                    from < 0 || to < 0 -> fadeIn(tween(200)) togetherWith fadeOut(tween(170))
                    else -> {
                        val direction = if (to > from) 1 else -1
                        (slideInHorizontally(tween(250)) { it * direction / 3 } + fadeIn(tween(200))) togetherWith
                            (slideOutHorizontally(tween(220)) { -it * direction / 4 } + fadeOut(tween(170)))
                    }
                }
            },
            label = "Cover change",
        ) { item ->
            val shape = RoundedCornerShape(22.dp)
            PlayerArtwork(
                item.artworkPath,
                Modifier.fillMaxSize().shadow(15.dp, shape).clip(shape).border(1.dp, Color.White.copy(alpha = 0.12f), shape),
                fallbackSeed = item.id,
            )
        }
    }
}

@Composable
private fun PlayerDetails(
    track: AudioItem,
    model: PlayerPresentation,
    canGoBack: Boolean,
    canGoForward: Boolean,
    onSleepTimer: () -> Unit,
) {
    val playback by model.state.collectAsState()
    Text(
        track.title,
        modifier = Modifier.semantics { heading() },
        color = PrimaryText,
        fontSize = 28.sp,
        fontWeight = FontWeight.SemiBold,
        lineHeight = 34.sp,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
    )
    if (track.artist.isNotBlank()) {
        Text(track.artist, Modifier.padding(top = 4.dp), color = SecondaryText, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    PlaybackProgress(playback.sessionId, playback.durationMs, playback.positionMs, playback.canSeek, model::seek)
    Row(
        Modifier.fillMaxWidth().padding(top = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(22.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PlayerControl(PlayerSymbol.Previous, "上一条", model::previous, enabled = canGoBack, iconSize = 26.dp, buttonSize = 52.dp)
        PlayerControl(
            if (playback.playWhenReady) PlayerSymbol.Pause else PlayerSymbol.Play,
            if (playback.playWhenReady) "暂停" else "播放",
            model::toggle,
            tint = AppBackground,
            fill = Accent,
            iconSize = 32.dp,
            buttonSize = 70.dp,
        )
        PlayerControl(PlayerSymbol.Next, "下一条", model::next, enabled = canGoForward, iconSize = 26.dp, buttonSize = 52.dp)
    }
    PlaybackModeControl(playback.mode, model::setPlaybackMode)
    SleepTimerControl(
        timer = playback.sleepTimer,
        onClick = onSleepTimer,
        modifier = Modifier.padding(top = 8.dp),
    )
}

@Composable
private fun PlaybackModeControl(mode: PlaybackMode, onMode: (PlaybackMode) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxWidth().padding(top = 12.dp)) {
        Surface(
            onClick = { expanded = true },
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                .semantics { contentDescription = "播放模式，${mode.label}" },
            shape = RoundedCornerShape(18.dp),
            color = Color.White.copy(alpha = 0.07f),
        ) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("播放模式", Modifier.weight(1f), color = PrimaryText, style = MaterialTheme.typography.labelLarge)
                Text(mode.label, color = Accent, style = MaterialTheme.typography.labelLarge)
            }
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            PlaybackMode.entries.forEach { choice ->
                DropdownMenuItem(
                    text = { Text(choice.label, fontWeight = if (choice == mode) FontWeight.SemiBold else FontWeight.Normal) },
                    onClick = {
                        expanded = false
                        onMode(choice)
                    },
                    modifier = Modifier.semantics { selected = choice == mode },
                )
            }
        }
    }
}

private val PlaybackMode.label: String
    get() = when (this) {
        PlaybackMode.SINGLE -> "播完暂停"
        PlaybackMode.CONTINUOUS -> "连续播放"
        PlaybackMode.REPEAT_ONE -> "单曲循环"
    }

@Composable
internal fun SleepTimerControl(
    timer: SleepTimerState,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val active = timer != SleepTimerState.Off
    val summary = timer.description
    Surface(
        onClick = onClick,
        modifier = modifier.fillMaxWidth().heightIn(min = TimerControlMinHeight)
            .semantics { contentDescription = if (active) "睡眠定时，$summary" else "设置睡眠定时" },
        shape = MaterialTheme.shapes.large,
        color = if (active) colors.secondaryContainer else colors.surfaceContainer,
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = TimerHorizontalPadding, vertical = TimerVerticalPadding),
            horizontalArrangement = Arrangement.spacedBy(TimerGap),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PlayerGlyph(PlayerSymbol.SleepTimer, if (active) colors.primary else colors.onSurfaceVariant)
            Column(Modifier.weight(1f)) {
                Text("睡眠定时", style = MaterialTheme.typography.titleSmall)
                Text(summary, color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

@Composable
internal fun SleepTimerSheet(model: PlayerPresentation, onDismiss: () -> Unit) {
    val playback by model.state.collectAsState()
    val timer = playback.sleepTimer
    val countdown = timer as? SleepTimerState.Countdown
    val colors = MaterialTheme.colorScheme
    var showCustom by rememberSaveable { mutableStateOf(false) }
    var customInput by rememberSaveable { mutableStateOf("") }
    val presets = listOf(10, 15, 20, 30, 60)
    val selectedMinutes = countdown?.minutes
    val customSelected = selectedMinutes != null && selectedMinutes !in presets
    val startCountdown: (Int) -> Unit = { minutes ->
        model.startSleepTimer(minutes)
        onDismiss()
    }
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding()
            .padding(horizontal = TimerSheetPadding, vertical = TimerOptionGap),
        verticalArrangement = Arrangement.spacedBy(TimerGap),
    ) {
        Text("睡眠定时", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
        if (timer != SleepTimerState.Off) {
            Text(timer.description, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        }
        Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(TimerOptionGap)) {
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(TimerOptionGap)) {
                presets.take(3).forEach { minutes ->
                    SleepDurationOption(minutes, selectedMinutes == minutes, { startCountdown(minutes) }, Modifier.weight(1f))
                }
            }
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(TimerOptionGap)) {
                presets.drop(3).forEach { minutes ->
                    SleepDurationOption(minutes, selectedMinutes == minutes, { startCountdown(minutes) }, Modifier.weight(1f))
                }
                SleepDurationOption(
                    null,
                    customSelected,
                    {
                        customInput = selectedMinutes?.takeIf { customSelected }?.toString().orEmpty()
                        showCustom = true
                    },
                    Modifier.weight(1f),
                )
            }
            if (showCustom) {
                val customMinutes = customInput.toIntOrNull()?.takeIf { it in 1..180 }
                OutlinedTextField(
                    value = customInput,
                    onValueChange = { if (it.length <= 3 && it.all(Char::isDigit)) customInput = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("分钟数（1–180）") },
                    isError = customInput.isNotEmpty() && customMinutes == null,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = { showCustom = false }) { Text("取消输入") }
                    TextButton(onClick = { customMinutes?.let(startCountdown) }, enabled = customMinutes != null) {
                        Text("设置定时")
                    }
                }
            }
            val endOptionsEnabled = playback.current != null
            SleepEndOption("播完当前", timer == SleepTimerState.EndOfCurrent, endOptionsEnabled) {
                model.sleepAfterCurrent()
                onDismiss()
            }
            SleepEndOption("播完列表", timer == SleepTimerState.EndOfQueue, endOptionsEnabled) {
                model.sleepAfterQueue()
                onDismiss()
            }
        }
        if (timer != SleepTimerState.Off) {
            TextButton(
                onClick = {
                    model.cancelSleepTimer()
                    onDismiss()
                },
                modifier = Modifier.fillMaxWidth().heightIn(min = TimerTouchTarget),
            ) {
                Text("取消定时")
            }
        }
    }
}

@Composable
private fun SleepDurationOption(minutes: Int?, selected: Boolean, onClick: () -> Unit, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    val largeText = LocalDensity.current.fontScale >= TimerMultilineFontScale
    val label = minutes?.let { "$it 分钟" } ?: "自定义"
    val displayLabel = if (largeText && minutes != null) "$minutes\n分钟" else label
    Surface(
        modifier = modifier.fillMaxHeight(),
        shape = MaterialTheme.shapes.large,
        color = if (selected) colors.secondaryContainer else colors.surfaceContainer,
    ) {
        Box(
            Modifier.selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
                .fillMaxSize().heightIn(min = TimerTouchTarget)
                .padding(horizontal = if (largeText) TimerMultilineLabelPadding else TimerOptionGap, vertical = TimerOptionGap),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                displayLabel,
                modifier = if (displayLabel == label) Modifier else Modifier.clearAndSetSemantics { text = AnnotatedString(label) },
                color = if (selected) colors.primary else colors.onSurface,
                style = MaterialTheme.typography.labelLarge,
                textAlign = TextAlign.Center,
                softWrap = false,
            )
        }
    }
}

@Composable
private fun SleepEndOption(label: String, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .heightIn(min = TimerTouchTarget),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(TimerGap),
    ) {
        RadioButton(selected = selected, onClick = null, enabled = enabled)
        Text(label, style = MaterialTheme.typography.bodyLarge)
    }
}

private val SleepTimerState.description: String
    get() = when (this) {
        SleepTimerState.Off -> "设置暂停时间"
        is SleepTimerState.Countdown -> "${formatSleepTimer(remainingMs)} 后暂停播放"
        SleepTimerState.EndOfCurrent -> "播完当前后暂停"
        SleepTimerState.EndOfQueue -> "播完列表后暂停"
    }

private val TimerTouchTarget = 48.dp
private val TimerControlMinHeight = 56.dp
private val TimerHorizontalPadding = 16.dp
private val TimerVerticalPadding = 10.dp
private val TimerSheetPadding = 20.dp
private val TimerGap = 12.dp
private val TimerOptionGap = 8.dp
private val TimerMultilineLabelPadding = 4.dp
private const val TimerMultilineFontScale = 1.3f

internal fun formatSleepTimer(milliseconds: Long): String {
    val roundedUp = if (milliseconds > 0L) ((milliseconds + 999L) / 1_000L) * 1_000L else 0L
    return formatTime(roundedUp)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PlaybackProgress(sessionId: String?, duration: Long, position: Long, canSeek: Boolean, onSeek: (Long) -> Unit) {
    var scrubFraction by remember(sessionId, canSeek) { mutableStateOf<Float?>(null) }
    val fraction = scrubFraction ?: if (duration > 0L) (position.toDouble() / duration).coerceIn(0.0, 1.0).toFloat() else 0f
    val value = scrubFraction?.let { (it.toDouble() * duration).toLong() } ?: position
    val motion = ValueAnimator.areAnimatorsEnabled()
    val interactions = remember { MutableInteractionSource() }
    val dragged by interactions.collectIsDraggedAsState()
    val pressed by interactions.collectIsPressedAsState()
    val thumbScale by animateFloatAsState(
        if (dragged || pressed) 1.35f else 1f,
        animationSpec = if (motion) tween(110) else snap(),
        label = "Seek thumb",
    )
    Slider(
        value = fraction,
        onValueChange = { scrubFraction = it },
        onValueChangeFinished = {
            if (canSeek) scrubFraction?.let { onSeek((it.toDouble() * duration).toLong()) }
            scrubFraction = null
        },
        enabled = canSeek && duration > 0L,
        interactionSource = interactions,
        modifier = Modifier.fillMaxWidth().padding(top = 7.dp).semantics { contentDescription = "播放进度" },
        thumb = {
            Box(Modifier.size(12.dp).graphicsLayer { scaleX = thumbScale; scaleY = thumbScale }.background(Accent, CircleShape))
        },
        track = { state ->
            Canvas(Modifier.fillMaxWidth().height(4.dp)) {
                val radius = CornerRadius(size.height / 2f)
                drawRoundRect(Color.White.copy(alpha = 0.19f), cornerRadius = radius)
                val progressWidth = size.width * state.value.coerceIn(0f, 1f)
                if (progressWidth > 0f) {
                    val start = if (layoutDirection == androidx.compose.ui.unit.LayoutDirection.Rtl) size.width - progressWidth else 0f
                    drawRoundRect(Accent, topLeft = Offset(start, 0f), size = Size(progressWidth, size.height), cornerRadius = radius)
                }
            }
        },
    )
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        val timeStyle = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum")
        Text(formatTime(value.coerceIn(0L, duration.coerceAtLeast(0L))), color = SecondaryText, style = timeStyle)
        Text(formatTime(duration), color = SecondaryText, style = timeStyle)
    }
}

@Composable
internal fun PlayerControl(
    symbol: PlayerSymbol,
    label: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    tint: Color = PrimaryText,
    fill: Color = Color.Transparent,
    iconSize: Dp = 22.dp,
    buttonSize: Dp = 48.dp,
) {
    val motion = ValueAnimator.areAnimatorsEnabled()
    val haptics = LocalHapticFeedback.current
    val interactions = remember { MutableInteractionSource() }
    val pressed by interactions.collectIsPressedAsState()
    val scale by animateFloatAsState(
        if (pressed && motion) 0.91f else 1f,
        animationSpec = if (motion) spring(stiffness = 600f) else snap(),
        label = "Control press",
    )
    val shape = RoundedCornerShape(24.dp)
    Box(
        Modifier.size(buttonSize).clip(shape)
            .clickable(enabled = enabled, role = Role.Button, interactionSource = interactions, indication = null) {
                haptics.performHapticFeedback(HapticFeedbackType.VirtualKey)
                onClick()
            }
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.fillMaxSize().graphicsLayer { scaleX = scale; scaleY = scale }
                .clip(shape).background(if (pressed && fill == Color.Transparent) Color.White.copy(alpha = 0.08f) else fill),
            contentAlignment = Alignment.Center,
        ) {
            AnimatedContent(
                targetState = symbol,
                transitionSpec = { if (motion) fadeIn(tween(125)) togetherWith fadeOut(tween(90)) else fadeIn(snap()) togetherWith fadeOut(snap()) },
                label = "Transport icon",
            ) { glyph ->
                PlayerGlyph(glyph, if (enabled) tint else tint.copy(alpha = 0.28f), Modifier.size(iconSize))
            }
        }
    }
}
private val AppBackground = Color(0xFF171615)
private val PrimaryText = Color(0xFFF5F1E9)
private val SecondaryText = Color(0xFFBEB9B0)
private val Accent = Color(0xFFE89569)

@Composable
private fun rememberArtworkTint(path: String?, fallbackSeed: String): Color {
    val tint by produceState(
        initialValue = fallbackArtworkTint(fallbackSeed),
        key1 = path,
        key2 = fallbackSeed,
    ) {
        value = withContext(Dispatchers.IO) {
            if (path.isNullOrBlank()) return@withContext fallbackArtworkTint(fallbackSeed)
            runCatching {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(path, bounds)
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching fallbackArtworkTint(fallbackSeed)
                var sample = 1
                while (bounds.outWidth / sample > 96 || bounds.outHeight / sample > 96) sample *= 2
                val bitmap = BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
                    ?: return@runCatching fallbackArtworkTint(fallbackSeed)
                val buckets = HashMap<Int, Int>()
                for (y in 0 until bitmap.height step 2) {
                    for (x in 0 until bitmap.width step 2) {
                        val pixel = bitmap.getPixel(x, y)
                        val red = android.graphics.Color.red(pixel)
                        val green = android.graphics.Color.green(pixel)
                        val blue = android.graphics.Color.blue(pixel)
                        val key = (red shr 4 shl 8) or (green shr 4 shl 4) or (blue shr 4)
                        buckets[key] = (buckets[key] ?: 0) + 1
                    }
                }
                val key = buckets.maxByOrNull { (bucket, count) ->
                    val red = (bucket shr 8 and 15) * 17
                    val green = (bucket shr 4 and 15) * 17
                    val blue = (bucket and 15) * 17
                    val maximum = maxOf(red, green, blue)
                    val minimum = minOf(red, green, blue)
                    val saturation = if (maximum == 0) 0f else (maximum - minimum).toFloat() / maximum
                    count * (0.35f + saturation)
                }?.key ?: return@runCatching fallbackArtworkTint(fallbackSeed)
                val red = (key shr 8 and 15) * 17
                val green = (key shr 4 and 15) * 17
                val blue = (key and 15) * 17
                Color(android.graphics.Color.rgb(red, green, blue))
            }.getOrElse { fallbackArtworkTint(fallbackSeed) }
        }
    }
    return tint
}

private fun fallbackArtworkTint(seed: String): Color {
    val colors = listOf(Color(0xFF704341), Color(0xFF47616D), Color(0xFF766044), Color(0xFF534768), Color(0xFF45604D))
    val index = (seed.hashCode().toLong() and 0x7fffffffL).rem(colors.size).toInt()
    return colors[index]
}
