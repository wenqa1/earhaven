package com.lastwave.app.ui.common

import android.os.Build
import android.view.WindowManager
import androidx.annotation.RequiresApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindowProvider
import com.lastwave.app.ui.theme.LocalLiquidGlassBackdrop
import com.lastwave.app.ui.theme.isLiquidGlassBackdropSupported
import java.util.function.Consumer

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LiquidGlassBottomSheet(
    onDismissRequest: () -> Unit,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerHigh,
    sheetState: SheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    shape: Shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
    contentWindowInsets: @Composable () -> WindowInsets = { BottomSheetDefaults.windowInsets },
    dragHandle: @Composable () -> Unit = { BottomSheetDefaults.DragHandle() },
    glassEnabled: Boolean = true,
    content: @Composable ColumnScope.(glass: Boolean) -> Unit,
) {
    val glass = glassEnabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
        isLiquidGlassBackdropSupported() && isWindowBlurEnabled()
    val dark = containerColor.luminance() < 0.5f

    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        sheetState = sheetState,
        shape = shape,
        containerColor = if (glass) containerColor.copy(alpha = if (dark) 0.86f else 0.82f) else containerColor,
        contentColor = MaterialTheme.colorScheme.onSurface,
        scrimColor = if (glass) Color.Black.copy(alpha = 0.18f) else BottomSheetDefaults.ScrimColor,
        contentWindowInsets = contentWindowInsets,
        dragHandle = {
            if (glass) {
                Box(
                    Modifier.fillMaxWidth().background(
                        Brush.verticalGradient(
                            0f to Color.White.copy(alpha = if (dark) 0.20f else 0.70f),
                            0.35f to Color.White.copy(alpha = if (dark) 0.05f else 0.18f),
                            1f to Color.Transparent,
                        ),
                    ),
                    contentAlignment = Alignment.Center,
                ) {
                    dragHandle()
                }
            } else {
                dragHandle()
            }
        },
    ) {
        if (glass && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) SheetWindowBlur()
        // The dialog uses the physical display density and a separate blur source.
        CompositionLocalProvider(LocalLiquidGlassBackdrop provides null) {
            content(glass)
        }
    }
}

@RequiresApi(Build.VERSION_CODES.S)
@Composable
private fun isWindowBlurEnabled(): Boolean {
    val context = LocalContext.current
    val manager = remember(context) { context.getSystemService(WindowManager::class.java) } ?: return false
    var enabled by remember(manager) { mutableStateOf(manager.isCrossWindowBlurEnabled) }
    DisposableEffect(manager) {
        val listener = Consumer<Boolean> { enabled = it }
        manager.addCrossWindowBlurEnabledListener(context.mainExecutor, listener)
        onDispose { manager.removeCrossWindowBlurEnabledListener(listener) }
    }
    return enabled
}

// Material's sheet hosts its content in a dialog window with its own drawing layer.
@RequiresApi(Build.VERSION_CODES.S)
@Composable
private fun SheetWindowBlur() {
    val view = LocalView.current
    val radius = with(LocalDensity.current) { 10.dp.roundToPx() }
    DisposableEffect(view, radius) {
        val window = generateSequence(view.parent) { it.parent }
            .filterIsInstance<DialogWindowProvider>().firstOrNull()?.window
            ?: return@DisposableEffect onDispose {}
        val flag = WindowManager.LayoutParams.FLAG_BLUR_BEHIND
        val previousFlag = window.attributes.flags and flag
        val previousRadius = window.attributes.blurBehindRadius
        window.attributes = window.attributes.apply {
            flags = flags or flag
            blurBehindRadius = radius
        }
        onDispose {
            window.attributes = window.attributes.apply {
                flags = (flags and flag.inv()) or previousFlag
                blurBehindRadius = previousRadius
            }
        }
    }
}
