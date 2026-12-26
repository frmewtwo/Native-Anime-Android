package dev.nativeanime.alpha

import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.Gravity
import android.view.WindowManager
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import java.util.function.Consumer
import kotlinx.coroutines.launch

@Composable
internal fun AlphaSheet(
    onDismiss: () -> Unit,
    blur: Boolean,
    content: @Composable ColumnScope.() -> Unit,
) {
    val motion = LocalStillMotionEnabled.current
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        val view = LocalView.current
        val density = LocalDensity.current
        val scope = rememberCoroutineScope()
        val corner = with(density) { 26.dp.toPx() }
        val radius = with(density) { 18.dp.roundToPx() }
        val dismissThresholdPx = with(density) { 110.dp.toPx() }
        val offsetY = remember { Animatable(if (motion) with(density) { 64.dp.toPx() } else 0f) }

        LaunchedEffect(motion) {
            if (motion) {
                offsetY.animateTo(
                    targetValue = 0f,
                    animationSpec = spring(dampingRatio = 0.82f, stiffness = Spring.StiffnessMediumLow),
                )
            } else {
                offsetY.snapTo(0f)
            }
        }

        @Suppress("DEPRECATION")
        DisposableEffect(view, blur, corner, radius) {
            val window = (view.parent as? DialogWindowProvider)?.window
            val manager = view.context.getSystemService(WindowManager::class.java)
            window?.setGravity(Gravity.BOTTOM)
            window?.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            window?.setDimAmount(0.48f)
            window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)

            fun applyBackground(available: Boolean) {
                val useBlur = blur && available && Build.VERSION.SDK_INT >= 31
                val surface = GradientDrawable().apply {
                    cornerRadii = floatArrayOf(corner, corner, corner, corner, 0f, 0f, 0f, 0f)
                    setColor(if (useBlur) 0xD61C2428.toInt() else 0xFF1F272B.toInt())
                }
                window?.setBackgroundDrawable(surface)
                if (Build.VERSION.SDK_INT >= 31) window?.setBackgroundBlurRadius(if (useBlur) radius else 0)
            }
            val listener = Consumer<Boolean>(::applyBackground)
            if (Build.VERSION.SDK_INT >= 31 && blur && window != null && manager != null) {
                applyBackground(manager.isCrossWindowBlurEnabled)
                manager.addCrossWindowBlurEnabledListener(listener)
            } else {
                applyBackground(false)
            }
            onDispose {
                if (Build.VERSION.SDK_INT >= 31 && blur && window != null) {
                    manager?.removeCrossWindowBlurEnabledListener(listener)
                    window.setBackgroundBlurRadius(0)
                }
            }
        }

        val velocityTracker = remember { VelocityTracker() }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .navigationBarsPadding()
                .displayCutoutPadding()
                .graphicsLayer { translationY = offsetY.value.coerceAtLeast(0f) },
            contentAlignment = Alignment.BottomCenter,
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 580.dp)
                    .fillMaxWidth()
                    .padding(start = 20.dp, end = 20.dp, bottom = 20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .pointerInput(dismissThresholdPx, motion) {
                            detectVerticalDragGestures(
                                onDragStart = {
                                    velocityTracker.resetTracking()
                                    scope.launch { offsetY.stop() }
                                },
                                onDragCancel = {
                                    scope.launch {
                                        if (motion) {
                                            offsetY.animateTo(
                                                0f,
                                                spring(dampingRatio = 0.8f, stiffness = Spring.StiffnessMedium),
                                            )
                                        } else {
                                            offsetY.snapTo(0f)
                                        }
                                    }
                                },
                                onDragEnd = {
                                    val vy = velocityTracker.calculateVelocity().y
                                    if (offsetY.value > dismissThresholdPx || vy > 1200f) {
                                        onDismiss()
                                    } else {
                                        scope.launch {
                                            if (motion) {
                                                offsetY.animateTo(
                                                    0f,
                                                    spring(dampingRatio = 0.8f, stiffness = Spring.StiffnessMedium),
                                                )
                                            } else {
                                                offsetY.snapTo(0f)
                                            }
                                        }
                                    }
                                },
                                onVerticalDrag = { change, dragAmount ->
                                    if (dragAmount > 0f || offsetY.value > 0f) {
                                        change.consume()
                                        velocityTracker.addPosition(change.uptimeMillis, change.position)
                                        val next = (offsetY.value + dragAmount).coerceAtLeast(0f)
                                        scope.launch { offsetY.snapTo(next) }
                                    }
                                },
                            )
                        }
                        .padding(top = 10.dp, bottom = 6.dp)
                        .semantics { contentDescription = "Drag down to dismiss" },
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        Modifier
                            .width(40.dp)
                            .height(4.dp)
                            .background(Color(0xFF5A686D), RoundedCornerShape(2.dp)),
                    )
                }
                content()
            }
        }
    }
}
