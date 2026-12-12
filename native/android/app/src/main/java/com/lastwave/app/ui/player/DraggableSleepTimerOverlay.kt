package com.lastwave.app.ui.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.lastwave.app.R
import com.lastwave.app.ui.common.expressivePressScale
import kotlin.math.roundToInt

@Composable
internal fun DraggableSleepTimerOverlay(
    visible: Boolean,
    sleepTimerRemainingMs: Long?,
    sleepTimerDurationMs: Long?,
    sleepTimerAtQueueEnd: Boolean,
    sleepTimerStopAfterTrack: Boolean,
    onCycleTimer: () -> Unit,
    onOpenTimer: () -> Unit,
    onCloseTimer: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var horizontalPosition by rememberSaveable { mutableStateOf(1f) }
    var verticalPosition by rememberSaveable { mutableStateOf(0.5f) }
    val closeTimer by rememberUpdatedState(onCloseTimer)
    val hasNonCountdownMode = sleepTimerAtQueueEnd || sleepTimerStopAfterTrack
    val showBadge = visible && (hasNonCountdownMode || sleepTimerRemainingMs != null)
    AnimatedVisibility(
        visible = showBadge,
        enter = fadeIn(tween(250)) + scaleIn(tween(250)),
        exit = fadeOut(tween(250)) + scaleOut(tween(250)),
        modifier = modifier.fillMaxSize(),
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val density = LocalDensity.current
            val haptic = LocalHapticFeedback.current

            val remainingMs = sleepTimerRemainingMs ?: 0L
            val badgeText = when {
                sleepTimerStopAfterTrack -> stringResource(R.string.earhaven_timer_stop_after_track_badge)
                sleepTimerAtQueueEnd -> stringResource(R.string.earhaven_timer_queue_badge)
                else -> formatSleepTimerRemaining(remainingMs)
            }
            val hasHours = remainingMs >= 3_600_000L
            val textStyle = MaterialTheme.typography.labelLarge.copy(
                fontWeight = FontWeight.SemiBold,
                fontFeatureSettings = "tnum",
            )
            val textMeasurer = rememberTextMeasurer()
            val sample = if (hasNonCountdownMode) badgeText else if (hasHours) "8:88:88" else "88:88"
            val labelSize = remember(textMeasurer, sample, textStyle) {
                textMeasurer.measure(sample, style = textStyle, softWrap = false, maxLines = 1).size
            }
            val textWidth = with(density) {
                labelSize.width.toDp()
            }
            val badgeWidth = minOf(maxWidth, textWidth + 64.dp)
            val badgeHeight = minOf(maxHeight, maxOf(48.dp, with(density) { labelSize.height.toDp() } + 16.dp))
            val badgeWidthPx = with(density) { badgeWidth.toPx() }
            val badgeHeightPx = with(density) { badgeHeight.toPx() }
            val screenWidthPx = with(density) { maxWidth.toPx() }
            val screenHeightPx = with(density) { maxHeight.toPx() }

            val minMarginX = minOf(with(density) { 14.dp.toPx() }, (screenWidthPx - badgeWidthPx).coerceAtLeast(0f) / 2f)
            val maxMarginX = (screenWidthPx - badgeWidthPx - minMarginX).coerceAtLeast(minMarginX)
            val minMarginY = minOf(with(density) { 60.dp.toPx() }, (screenHeightPx - badgeHeightPx).coerceAtLeast(0f))
            val maxMarginY = (screenHeightPx - badgeHeightPx - with(density) { 110.dp.toPx() }).coerceAtLeast(minMarginY)
            val travelX = maxMarginX - minMarginX
            val travelY = maxMarginY - minMarginY

            var isDragging by remember { mutableStateOf(false) }
            var hoveringClose by remember { mutableStateOf(false) }

            // Drag-to-close target: bottom-center above mini-player/nav.
            // Shown only while dragging; dropping the pill on it cancels timer.
            val closeSizeDp = 52.dp
            val closeSizePx = with(density) { closeSizeDp.toPx() }
            val closeCenterX = screenWidthPx / 2f
            val closeCenterY = (screenHeightPx - with(density) { 190.dp.toPx() })
                .coerceIn(minMarginY, (screenHeightPx - closeSizePx / 2f).coerceAtLeast(minMarginY))
            val closeHitRadiusPx = with(density) { 72.dp.toPx() }
            val closeScale by animateFloatAsState(
                targetValue = if (hoveringClose) 1.18f else 1f,
                animationSpec = tween(150),
                label = "sleepTimerCloseScale",
            )

            val progressFraction = if (sleepTimerDurationMs != null && sleepTimerDurationMs > 0L) {
                (remainingMs.toFloat() / sleepTimerDurationMs.toFloat()).coerceIn(0f, 1f)
            } else 0f
            val animatedProgress by animateFloatAsState(
                targetValue = progressFraction,
                animationSpec = tween(durationMillis = 300, easing = FastOutSlowInEasing),
                label = "sleepTimerProgress",
            )
            val timerLabel = stringResource(R.string.menu_sleep_timer)
            val openLabel = stringResource(R.string.earhaven_timer_open)
            val cancelLabel = stringResource(R.string.earhaven_timer_cancel)
            val actionLabel = if (hasNonCountdownMode) openLabel else stringResource(R.string.earhaven_timer_change)
            val modeLabel = when {
                sleepTimerStopAfterTrack -> stringResource(R.string.earhaven_timer_stop_after_track_active)
                sleepTimerAtQueueEnd -> stringResource(R.string.earhaven_timer_queue_active)
                else -> stringResource(R.string.earhaven_timer_remaining, badgeText)
            }
            val badgeShape = RoundedCornerShape(100)
            val press = remember { MutableInteractionSource() }

            SleepTimerGlassSurface(
                shape = badgeShape,
                modifier = Modifier
                    .absoluteOffset {
                        IntOffset(
                            (minMarginX + horizontalPosition * travelX).roundToInt(),
                            (minMarginY + verticalPosition * travelY).roundToInt(),
                        )
                    }
                    .size(width = badgeWidth, height = badgeHeight)
                    .expressivePressScale(press)
                    .semantics {
                        contentDescription = timerLabel
                        stateDescription = modeLabel
                        customActions = listOf(CustomAccessibilityAction(cancelLabel) {
                            closeTimer()
                            true
                        })
                    }
                    .combinedClickable(
                        enabled = showBadge,
                        interactionSource = press,
                        indication = null,
                        role = Role.Button,
                        onClickLabel = actionLabel,
                        onLongClickLabel = openLabel.takeUnless { hasNonCountdownMode },
                        onLongClick = onOpenTimer.takeUnless { hasNonCountdownMode },
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.GestureEnd)
                            if (hasNonCountdownMode) onOpenTimer() else onCycleTimer()
                        },
                    )
                    .pointerInput(minMarginX, minMarginY, travelX, travelY, badgeWidthPx, badgeHeightPx, closeCenterX, closeCenterY, closeHitRadiusPx, haptic) {
                        detectDragGestures(
                            onDragStart = { isDragging = true },
                            onDragEnd = {
                                isDragging = false
                                if (hoveringClose) {
                                    hoveringClose = false
                                    haptic.performHapticFeedback(HapticFeedbackType.GestureEnd)
                                    closeTimer()
                                }
                            },
                            onDragCancel = {
                                isDragging = false
                                hoveringClose = false
                            },
                            onDrag = { change, dragAmount ->
                                change.consume()
                                if (travelX > 0f) {
                                    horizontalPosition = (horizontalPosition + dragAmount.x / travelX).coerceIn(0f, 1f)
                                }
                                if (travelY > 0f) {
                                    verticalPosition = (verticalPosition + dragAmount.y / travelY).coerceIn(0f, 1f)
                                }
                                val centerX = minMarginX + horizontalPosition * travelX + badgeWidthPx / 2f
                                val centerY = minMarginY + verticalPosition * travelY + badgeHeightPx / 2f
                                val hovering = kotlin.math.hypot(centerX - closeCenterX, centerY - closeCenterY) <= closeHitRadiusPx
                                if (hovering && !hoveringClose) {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                }
                                hoveringClose = hovering
                            },
                        )
                    },
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(start = 7.dp, end = 15.dp),
                ) {
                    Box(
                        modifier = Modifier.size(34.dp).clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (!hasNonCountdownMode) {
                            CircularProgressIndicator(
                                progress = { animatedProgress },
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(2.dp)
                                    .clearAndSetSemantics {},
                                color = MaterialTheme.colorScheme.onPrimary,
                                trackColor = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.25f),
                                strokeWidth = 1.5.dp,
                                strokeCap = StrokeCap.Round,
                            )
                        }
                        Icon(
                            imageVector = Icons.Filled.Bedtime,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                    Text(
                        text = badgeText,
                        style = textStyle,
                        modifier = Modifier.clearAndSetSemantics {},
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        softWrap = false,
                    )
                }
            }

            // Drag-to-close target: appears only while dragging.
            // Drop the pill here to cancel the sleep timer.
            AnimatedVisibility(
                visible = isDragging,
                enter = fadeIn(tween(180)) + scaleIn(tween(180)),
                exit = fadeOut(tween(180)) + scaleOut(tween(180)),
            ) {
                Box(
                    modifier = Modifier
                        .absoluteOffset {
                            IntOffset(
                                (closeCenterX - closeSizePx / 2f).roundToInt(),
                                (closeCenterY - closeSizePx / 2f).roundToInt(),
                            )
                        }
                        .size(closeSizeDp)
                        .graphicsLayer {
                            scaleX = closeScale
                            scaleY = closeScale
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Surface(
                        shape = CircleShape,
                        color = if (hoveringClose) MaterialTheme.colorScheme.errorContainer
                        else MaterialTheme.colorScheme.surfaceContainerHigh,
                        shadowElevation = if (hoveringClose) 6.dp else 3.dp,
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Close,
                                contentDescription = null,
                                tint = if (hoveringClose) MaterialTheme.colorScheme.onErrorContainer
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(26.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}
