package com.lastwave.app.ui.player

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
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
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.QueueMusic
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lastwave.app.R
import com.lastwave.app.playback.MusicPlayer
import com.lastwave.app.playback.MusicPlayerState
import com.lastwave.app.playback.SLEEP_TIMER_PRESET_MINUTES
import com.lastwave.app.playback.SleepTimerMode
import com.lastwave.app.ui.common.ExpressiveMotion
import com.lastwave.app.ui.common.expressivePressScale
import com.lastwave.app.ui.theme.LocalIsDarkTheme
import com.lastwave.app.ui.theme.LocalLiquidGlassBackdrop
import com.lastwave.app.ui.theme.isLiquidGlassBackdropSupported
import com.lastwave.app.ui.theme.liquidGlass

internal fun Modifier.hideBehindSleepTimerPanel(visible: Boolean): Modifier =
    if (visible) {
        clearAndSetSemantics {}
            .focusProperties { onEnter = { cancelFocusChange() } }
            .focusGroup()
    } else this

@Composable
internal fun BoxScope.SleepTimerPanel(
    player: MusicPlayer,
    visible: Boolean,
    onDismiss: () -> Unit,
) {
    var showCustom by rememberSaveable { mutableStateOf(false) }
    var customMinutes by rememberSaveable { mutableStateOf("") }
    val focusManager = LocalFocusManager.current
    val navigateBack = {
        focusManager.clearFocus()
        if (showCustom) showCustom = false else onDismiss()
    }
    val closePanel = {
        focusManager.clearFocus()
        showCustom = false
        customMinutes = ""
        onDismiss()
    }
    val dismissByTap by rememberUpdatedState(closePanel)
    BackHandler(enabled = visible, onBack = navigateBack)
    LaunchedEffect(visible) {
        if (visible) focusManager.clearFocus()
    }
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(ExpressiveMotion.effectsFast()),
        exit = fadeOut(ExpressiveMotion.effectsFast()),
        modifier = Modifier.matchParentSize().zIndex(101f),
    ) {
        val state by player.stateWithoutProgress.collectAsStateWithLifecycle()
        val countdown = state.sleepTimerRemainingMs
        val timerMode = state.sleepTimerMode
        val timerActive = timerMode != null
        val title = stringResource(if (showCustom) R.string.earhaven_custom_timer else R.string.menu_sleep_timer)
        val status = when {
            showCustom -> null
            timerMode == SleepTimerMode.STOP_AFTER_TRACK ->
                stringResource(R.string.earhaven_timer_stop_after_track_active)
            timerMode == SleepTimerMode.QUEUE_END -> stringResource(R.string.earhaven_timer_queue_active)
            countdown != null -> stringResource(R.string.earhaven_timer_remaining, formatSleepTimerRemaining(countdown))
            else -> stringResource(R.string.earhaven_timer_inactive)
        }
        val setMinutes: (Int) -> Unit = { minutes ->
            player.setSleepTimerMinutes(minutes)
            closePanel()
        }
        val isDark = LocalIsDarkTheme.current
        val density = LocalDensity.current
        val fontScale = LocalConfiguration.current.fontScale
        val panelDensity = remember(density, fontScale) { Density(density.density, fontScale) }
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
            Box(
                Modifier.matchParentSize()
                    .background(Color.Black.copy(alpha = if (isDark) 0.34f else 0.22f))
                    .pointerInput(Unit) { detectTapGestures { dismissByTap() } },
            )
            Box(
                Modifier.fillMaxWidth()
                    .windowInsetsPadding(WindowInsets.safeDrawing)
                    .imePadding()
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                contentAlignment = Alignment.BottomCenter,
            ) {
                SleepTimerGlassSurface(
                    modifier = Modifier.widthIn(max = 460.dp).fillMaxWidth()
                        .animateEnterExit(
                            enter = slideInVertically(ExpressiveMotion.spatialDefault()) { it / 4 },
                            exit = slideOutVertically(ExpressiveMotion.spatialDefault()) { it / 4 },
                        )
                        .pointerInput(Unit) { detectTapGestures { } }
                        .semantics { paneTitle = title },
                    shape = RoundedCornerShape(32.dp),
                    strongFrost = true,
                ) {
                    CompositionLocalProvider(LocalDensity provides panelDensity) {
                        val scroll = rememberScrollState()
                        LaunchedEffect(showCustom) { scroll.scrollTo(0) }
                        Column(
                            modifier = Modifier.fillMaxWidth()
                                .verticalScroll(scroll)
                                .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            TimerPanelHeader(title, status, timerActive, navigateBack)
                            if (showCustom) {
                                CustomTimerDuration(
                                    minutesText = customMinutes,
                                    onTextChange = { customMinutes = it.filter(Char::isDigit).take(4) },
                                    onBack = navigateBack,
                                    onSetMinutes = setMinutes,
                                )
                            } else {
                                TimerOptions(
                                    state = state,
                                    onQueueEnd = {
                                        if (player.setSleepTimerAtQueueEnd()) closePanel()
                                    },
                                    onStopAfterTrack = {
                                        if (player.setSleepTimerAtStopAfterTrack()) closePanel()
                                    },
                                    onCustom = { showCustom = true },
                                    onSetMinutes = setMinutes,
                                )
                                if (timerActive) {
                                    TimerChoice(
                                        stringResource(R.string.earhaven_timer_cancel),
                                        Modifier.fillMaxWidth(),
                                        onClick = { setMinutes(0) },
                                    )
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
private fun TimerPanelHeader(title: String, status: String?, active: Boolean, onBack: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val foreground = LocalContentColor.current
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(
            Modifier.size(44.dp).clip(CircleShape)
                .background(if (active) colors.primary else colors.secondaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.Filled.Bedtime,
                contentDescription = null,
                tint = if (active) colors.onPrimary else colors.onSecondaryContainer,
                modifier = Modifier.size(21.dp),
            )
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            if (status != null) {
                Text(status, style = MaterialTheme.typography.bodySmall, color = foreground.copy(alpha = 0.86f))
            }
        }
        IconButton(
            onClick = hapticClick(action = onBack),
            colors = IconButtonDefaults.iconButtonColors(
                containerColor = foreground.copy(alpha = 0.075f),
                contentColor = foreground,
            ),
            modifier = Modifier.size(48.dp),
        ) {
            Icon(
                if (status == null) Icons.AutoMirrored.Filled.ArrowBack else Icons.Filled.Close,
                stringResource(if (status == null) R.string.pd_back_cd else R.string.common_close),
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@Composable
private fun CustomTimerDuration(
    minutesText: String,
    onTextChange: (String) -> Unit,
    onBack: () -> Unit,
    onSetMinutes: (Int) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val foreground = LocalContentColor.current
    val validMinutes = minutesText.toIntOrNull()?.takeIf { it in 1..180 }
    val startCountdown = { validMinutes?.let(onSetMinutes); Unit }
    OutlinedTextField(
        value = minutesText,
        onValueChange = onTextChange,
        label = { Text(stringResource(R.string.earhaven_timer_minutes)) },
        supportingText = {
            Text(stringResource(R.string.earhaven_timer_custom_range), color = foreground.copy(alpha = 0.86f))
        },
        singleLine = true,
        isError = minutesText.isNotEmpty() && validMinutes == null,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { startCountdown() }),
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = OutlinedTextFieldDefaults.colors(
            focusedTextColor = foreground,
            unfocusedTextColor = foreground,
            errorTextColor = colors.onErrorContainer,
            focusedLabelColor = foreground,
            unfocusedLabelColor = foreground.copy(alpha = 0.86f),
            errorLabelColor = foreground,
            focusedContainerColor = foreground.copy(alpha = 0.16f),
            unfocusedContainerColor = foreground.copy(alpha = 0.09f),
            errorContainerColor = colors.errorContainer,
            cursorColor = foreground,
            errorCursorColor = colors.onErrorContainer,
            focusedBorderColor = foreground,
            unfocusedBorderColor = foreground.copy(alpha = 0.72f),
            errorBorderColor = foreground,
        ),
    )
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TimerChoice(stringResource(R.string.common_cancel), Modifier.weight(1f), onClick = onBack)
        TimerChoice(
            stringResource(R.string.earhaven_timer_set),
            Modifier.weight(1f),
            emphasized = true,
            enabled = validMinutes != null,
            onClick = startCountdown,
        )
    }
}

@Composable
private fun TimerOptions(
    state: MusicPlayerState,
    onQueueEnd: () -> Unit,
    onStopAfterTrack: () -> Unit,
    onCustom: () -> Unit,
    onSetMinutes: (Int) -> Unit,
) {
    val enabled = state.canSetSleepTimerAtQueueEnd && state.queue.isNotEmpty()
    val unavailableDetail = stringResource(R.string.earhaven_timer_queue_unavailable)
    Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        TimerModeOption(
            icon = Icons.Filled.MusicNote,
            title = stringResource(R.string.earhaven_timer_stop_after_track),
            detail = if (enabled) {
                stringResource(R.string.earhaven_timer_stop_after_track_detail)
            } else {
                unavailableDetail
            },
            selected = state.sleepTimerMode == SleepTimerMode.STOP_AFTER_TRACK,
            enabled = enabled,
            onClick = onStopAfterTrack,
        )
        TimerModeOption(
            icon = Icons.AutoMirrored.Outlined.QueueMusic,
            title = stringResource(R.string.earhaven_timer_queue_end),
            detail = if (enabled) {
                stringResource(R.string.earhaven_timer_queue_detail)
            } else {
                unavailableDetail
            },
            selected = state.sleepTimerMode == SleepTimerMode.QUEUE_END,
            enabled = enabled,
            onClick = onQueueEnd,
        )
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val columns = if (maxWidth < 276.dp || LocalDensity.current.fontScale >= 1.25f) 2 else 3
            val choices = remember(columns) { (SLEEP_TIMER_PRESET_MINUTES + null).chunked(columns) }
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                for (row in choices) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (minutes in row) {
                            if (minutes == null) {
                                TimerChoice(stringResource(R.string.earhaven_timer_custom), Modifier.weight(1f), onClick = onCustom)
                            } else {
                                TimerChoice(
                                    stringResource(R.string.menu_timer_minutes, minutes),
                                    Modifier.weight(1f),
                                    selected = state.sleepTimerDurationMs == minutes * 60_000L,
                                    onClick = { onSetMinutes(minutes) },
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
private fun TimerModeOption(
    icon: ImageVector,
    title: String,
    detail: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val foreground = LocalContentColor.current
    val contentColor = if (selected) colors.onPrimaryContainer else foreground
    val interaction = remember { MutableInteractionSource() }
    Row(
        modifier = Modifier.fillMaxWidth()
            .expressivePressScale(interaction)
            .clip(RoundedCornerShape(20.dp))
            .background(if (selected) colors.primaryContainer else foreground.copy(alpha = 0.07f))
            .selectable(
                selected = selected,
                enabled = enabled,
                role = Role.RadioButton,
                interactionSource = interaction,
                indication = null,
                onClick = hapticClick(action = onClick),
            )
            .heightIn(min = 52.dp)
            .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(icon, null, tint = contentColor, modifier = Modifier.size(20.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, color = contentColor)
            Text(
                detail,
                style = MaterialTheme.typography.bodySmall,
                color = contentColor.copy(alpha = 0.86f),
            )
        }
        if (selected) Icon(Icons.Filled.Check, null, tint = contentColor, modifier = Modifier.size(18.dp))
    }
}

@Composable
private fun TimerChoice(
    label: String,
    modifier: Modifier = Modifier,
    selected: Boolean? = null,
    emphasized: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val primary = selected == true || (emphasized && enabled)
    val foreground = LocalContentColor.current
    val action = hapticClick(action = onClick)
    val interaction = remember { MutableInteractionSource() }
    val shape = RoundedCornerShape(24.dp)
    val clickable = if (selected != null) {
        Modifier.selectable(
            selected = selected,
            interactionSource = interaction,
            indication = null,
            enabled = enabled,
            role = Role.RadioButton,
            onClick = action,
        )
    } else {
        Modifier.clickable(
            interactionSource = interaction,
            indication = null,
            enabled = enabled,
            role = Role.Button,
            onClick = action,
        )
    }
    Box(
        modifier.expressivePressScale(interaction)
            .clip(shape)
            .background(if (primary) colors.primary else foreground.copy(alpha = 0.075f))
            .then(clickable)
            .heightIn(min = 48.dp)
            .padding(horizontal = 8.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            style = MaterialTheme.typography.labelLarge,
            color = if (primary) colors.onPrimary else foreground.copy(alpha = if (enabled) 0.93f else 0.42f),
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
internal fun SleepTimerGlassSurface(
    modifier: Modifier,
    shape: Shape,
    strongFrost: Boolean = false,
    content: @Composable () -> Unit,
) {
    val backdrop = LocalLiquidGlassBackdrop.current
    val isDark = LocalIsDarkTheme.current
    val glassBackdrop = backdrop?.takeIf { isLiquidGlassBackdropSupported() }
    val hasGlass = glassBackdrop != null
    val darkPanel = isDark && strongFrost
    val glass = if (glassBackdrop != null) {
        Modifier.liquidGlass(
            backdrop = glassBackdrop,
            luminanceAnimation = 0.5f,
            shape = shape,
            interactive = false,
            blurScale = if (strongFrost) 1.75f else 1f,
            minScrim = when {
                darkPanel -> 0.76f
                strongFrost -> 0.64f
                else -> 0.49f
            },
            maxScrim = when {
                darkPanel -> 0.82f
                strongFrost -> 0.69f
                else -> 0.64f
            },
        )
    } else Modifier
    Surface(
        modifier = modifier.then(glass),
        shape = shape,
        color = if (hasGlass) Color.Transparent else MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = if (hasGlass) { if (isDark) Color.White else Color.Black } else MaterialTheme.colorScheme.onSurface,
        shadowElevation = if (hasGlass) 0.dp else 5.dp,
        content = content,
    )
}

internal fun formatSleepTimerRemaining(remainingMs: Long): String {
    val hours = remainingMs / 3_600_000L
    val minutes = (remainingMs / 60_000L) % 60L
    val seconds = (remainingMs / 1_000L) % 60L
    return if (hours > 0) "%d:%02d:%02d".format(hours, minutes, seconds)
    else "%02d:%02d".format(minutes, seconds)
}
