package dev.nativeanime.alpha

import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.Gravity
import android.view.WindowManager
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import java.util.function.Consumer
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch

internal val LocalAlphaSheetDismiss = compositionLocalOf<(() -> Unit)?> { null }

@Composable
internal fun AlphaSheet(
    onDismiss: () -> Unit,
    blur: Boolean = LocalStillThemeConfig.current.blurEnabled,
    content: @Composable ColumnScope.() -> Unit,
) {
    val palette = LocalStillPalette.current
    val themeConfig = LocalStillThemeConfig.current
    val motion = LocalStillMotionEnabled.current && themeConfig.expressiveMotion
    val effectiveBlur = blur && themeConfig.blurEnabled

    val density = LocalDensity.current
    val configuration = LocalConfiguration.current
    val scope = rememberCoroutineScope()
    val cornerRadius = 28.dp
    val corner = with(density) { cornerRadius.toPx() }
    val blurRadiusPx = with(density) { (18f * themeConfig.blurIntensity.coerceIn(0.4f, 1.4f)).dp.roundToPx() }
    val fallbackHeightPx = with(density) { 360.dp.toPx() }
    var sheetHeightPx by remember { mutableFloatStateOf(fallbackHeightPx) }
    val maxThresholdPx = with(density) { 110.dp.toPx() }
    val dismissThresholdPx = minOf(maxThresholdPx, (sheetHeightPx * 0.28f).coerceAtLeast(with(density) { 64.dp.toPx() }))

    val offsetY = remember { Animatable(if (motion) with(density) { 72.dp.toPx() } else 0f) }
    var dismissing by remember { mutableStateOf(false) }
    val currentOnDismiss by rememberUpdatedState(onDismiss)

    fun animateDismiss() {
        if (dismissing) return
        dismissing = true
        scope.launch {
            if (motion) {
                val targetY = sheetHeightPx.coerceAtLeast(fallbackHeightPx)
                offsetY.animateTo(
                    targetValue = targetY,
                    animationSpec = StillMotion.effectsFast,
                )
            }
            currentOnDismiss()
        }
    }

    fun settleOrDismiss(velocityY: Float) {
        if (dismissing) return
        if (offsetY.value > dismissThresholdPx || velocityY > 1100f) {
            animateDismiss()
        } else {
            scope.launch {
                if (motion) {
                    offsetY.animateTo(
                        targetValue = 0f,
                        animationSpec = StillMotion.spatialDefault,
                    )
                } else {
                    offsetY.snapTo(0f)
                }
            }
        }
    }

    LaunchedEffect(motion) {
        if (!dismissing) {
            if (motion) {
                offsetY.animateTo(
                    targetValue = 0f,
                    animationSpec = StillMotion.spatialDefault,
                )
            } else {
                offsetY.snapTo(0f)
            }
        }
    }

    val nestedScrollConnection = remember(dismissThresholdPx, motion) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (dismissing || source != NestedScrollSource.UserInput) return Offset.Zero
                val current = offsetY.value
                if (current > 0f && available.y < 0f) {
                    val consumedY = available.y.coerceAtLeast(-current)
                    scope.launch(start = CoroutineStart.UNDISPATCHED) {
                        offsetY.snapTo((current + consumedY).coerceAtLeast(0f))
                    }
                    return Offset(0f, consumedY)
                }
                return Offset.Zero
            }

            override fun onPostScroll(
                consumed: Offset,
                available: Offset,
                source: NestedScrollSource,
            ): Offset {
                if (dismissing || source != NestedScrollSource.UserInput) return Offset.Zero
                if (available.y > 0f) {
                    val next = (offsetY.value + available.y).coerceAtLeast(0f)
                    scope.launch(start = CoroutineStart.UNDISPATCHED) {
                        offsetY.snapTo(next)
                    }
                    return Offset(0f, available.y)
                }
                return Offset.Zero
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                if (offsetY.value > 0f) {
                    settleOrDismiss(available.y)
                    return available
                }
                return Velocity.Zero
            }

            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                if (offsetY.value > 0f) {
                    settleOrDismiss(available.y)
                    return available
                }
                return Velocity.Zero
            }
        }
    }

    Dialog(
        onDismissRequest = { animateDismiss() },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        val view = LocalView.current
        val maxSheetWidthPx = with(density) { 580.dp.roundToPx() }
        val screenWidthPx = with(density) { configuration.screenWidthDp.dp.roundToPx() }
        val dialogWidthPx = minOf(screenWidthPx, maxSheetWidthPx)

        var blurAvailable by remember(view) {
            mutableStateOf(
                if (Build.VERSION.SDK_INT >= 31) {
                    view.context.getSystemService(WindowManager::class.java)?.isCrossWindowBlurEnabled == true
                } else {
                    false
                },
            )
        }

        DisposableEffect(view) {
            val window = (view.parent as? DialogWindowProvider)?.window
            val manager = view.context.getSystemService(WindowManager::class.java)
            window?.setGravity(Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
            window?.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            @Suppress("DEPRECATION")
            window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)

            val listener = Consumer<Boolean> { enabled -> blurAvailable = enabled }
            if (Build.VERSION.SDK_INT >= 31 && manager != null) {
                blurAvailable = manager.isCrossWindowBlurEnabled
                manager.addCrossWindowBlurEnabledListener(listener)
            }
            onDispose {
                if (Build.VERSION.SDK_INT >= 31) {
                    manager?.removeCrossWindowBlurEnabledListener(listener)
                    window?.setBackgroundBlurRadius(0)
                }
            }
        }

        val windowBackground = remember(view) { GradientDrawable() }
        val dimAmount = if (palette.isDark) 0.50f else 0.34f
        val useBlur = effectiveBlur && blurAvailable && Build.VERSION.SDK_INT >= 31
        val targetBgColor = if (useBlur) palette.sheetBg.toArgb() else android.graphics.Color.TRANSPARENT
        val targetBlurRadius = if (useBlur) blurRadiusPx else 0

        androidx.compose.runtime.LaunchedEffect(view, dialogWidthPx) {
            val window = (view.parent as? DialogWindowProvider)?.window ?: return@LaunchedEffect
            window.setLayout(dialogWidthPx, WindowManager.LayoutParams.WRAP_CONTENT)
        }
        androidx.compose.runtime.LaunchedEffect(view, dimAmount) {
            val window = (view.parent as? DialogWindowProvider)?.window ?: return@LaunchedEffect
            window.setDimAmount(dimAmount)
        }
        androidx.compose.runtime.LaunchedEffect(view, corner, targetBgColor) {
            val window = (view.parent as? DialogWindowProvider)?.window ?: return@LaunchedEffect
            windowBackground.cornerRadii = floatArrayOf(corner, corner, corner, corner, 0f, 0f, 0f, 0f)
            windowBackground.setColor(targetBgColor)
            window.setBackgroundDrawable(windowBackground)
        }
        androidx.compose.runtime.LaunchedEffect(view, targetBlurRadius) {
            if (Build.VERSION.SDK_INT >= 31) {
                val window = (view.parent as? DialogWindowProvider)?.window ?: return@LaunchedEffect
                window.setBackgroundBlurRadius(targetBlurRadius)
            }
        }

        val velocityTracker = remember { VelocityTracker() }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .navigationBarsPadding()
                .displayCutoutPadding()
                .graphicsLayer {
                    translationY = offsetY.value.coerceAtLeast(0f)
                },
            contentAlignment = Alignment.BottomCenter,
        ) {
            val sheetShape = RoundedCornerShape(topStart = cornerRadius, topEnd = cornerRadius)
            // The window paints the tint for cross-window blur. Compose paints the tonal fallback.
            val sheetBackground = if (useBlur) Modifier else Modifier.background(palette.sheetFallbackBg.copy(alpha = 1f))
            Column(
                modifier = Modifier
                    .widthIn(max = 580.dp)
                    .fillMaxWidth()
                    .clip(sheetShape)
                    .then(sheetBackground)
                    .onSizeChanged { sheetHeightPx = it.height.toFloat() }
                    .nestedScroll(nestedScrollConnection)
                    .pointerInput(dismissThresholdPx, motion) {
                        detectVerticalDragGestures(
                            onDragStart = {
                                if (!dismissing) {
                                    velocityTracker.resetTracking()
                                    scope.launch(start = CoroutineStart.UNDISPATCHED) { offsetY.stop() }
                                }
                            },
                            onDragCancel = { settleOrDismiss(0f) },
                            onDragEnd = {
                                val vy = velocityTracker.calculateVelocity().y
                                settleOrDismiss(vy)
                            },
                            onVerticalDrag = { change, dragAmount ->
                                if (!dismissing && (dragAmount > 0f || offsetY.value > 0f)) {
                                    change.consume()
                                    velocityTracker.addPosition(change.uptimeMillis, change.position)
                                    val next = (offsetY.value + dragAmount).coerceAtLeast(0f)
                                    scope.launch(start = CoroutineStart.UNDISPATCHED) { offsetY.snapTo(next) }
                                }
                            },
                        )
                    }
                    .padding(start = 20.dp, end = 20.dp, bottom = 20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 10.dp, bottom = 6.dp)
                        .semantics { contentDescription = "Drag down to dismiss" },
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        Modifier
                            .width(40.dp)
                            .height(4.dp)
                            .background(palette.sheetHandle, RoundedCornerShape(2.dp)),
                    )
                }
                CompositionLocalProvider(LocalAlphaSheetDismiss provides ::animateDismiss) {
                    content()
                }
            }
        }
    }
}
