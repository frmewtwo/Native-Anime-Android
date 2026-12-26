package dev.nativeanime.alpha

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

internal val alphaBackground = StillColors.background
internal val alphaPanel = StillColors.surfaceHigh
internal val alphaInk = StillColors.ink
internal val alphaMuted = StillColors.muted
internal val alphaAccent = StillColors.accent
internal val alphaOnAccent = StillColors.onAccent
private val navigationShape = RoundedCornerShape(percent = 50)

internal enum class AlphaIcon(val path: String, val filled: Boolean = false) {
    Brand("M8 3C4 3 2 8 2 13s2 8 5 8 5-4 5-9S12 3 8 3zm9 0c-3 0-5 4-5 9s1 9 5 9 5-5 5-10-2-8-5-8z", true),
    Home("M4 10.5L12 4l8 6.5V19a1.8 1.8 0 0 1-1.8 1.8h-3.7v-5.6h-5v5.6H5.8A1.8 1.8 0 0 1 4 19z"),
    Search("M11 5a6 6 0 1 1 0 12 6 6 0 0 1 0-12zm4.4 10.4L20 20"),
    Settings("M12 8.7a3.3 3.3 0 1 0 0 6.6 3.3 3.3 0 0 0 0-6.6zM12 3v2.3M12 18.7V21M3 12h2.3M18.7 12H21M5.6 5.6l1.7 1.7M16.7 16.7l1.7 1.7M18.4 5.6l-1.7 1.7M7.3 16.7l-1.7 1.7"),
    Back("M14.5 6L8.5 12l6 6"),
    Right("M9.5 6.5L15 12l-5.5 5.5"),
    Close("M7 7l10 10M17 7L7 17"),
    Play("M8.5 5.8v12.4L18.5 12z", true),
    Info("M12 4a8 8 0 1 1 0 16 8 8 0 0 1 0-16zm0 7v4.5m0-7.2h.01"),
    Sliders("M4 7h6m4 0h6M4 12h11m4 0h1M4 17h3m4 0h9M12 5.2v3.6M17 10.2v3.6M9 15.2v3.6"),
    Captions("M4 6h16a1.6 1.6 0 0 1 1.6 1.6v8.8A1.6 1.6 0 0 1 20 18H4a1.6 1.6 0 0 1-1.6-1.6V7.6A1.6 1.6 0 0 1 4 6zm3.2 5.2h3.4m2.8 0h3.4m-9.6 3.2h6.2"),
    Layers("M12 4L3.5 8.5 12 13l8.5-4.5zM3.5 12.8L12 17.3l8.5-4.5M3.5 16.8L12 21.3l8.5-4.5"),
    Palette("M12 4a8 8 0 1 0 0 16h1.2a2 2 0 0 0 1.4-3.4 2 2 0 0 1 1.4-3.4H18a3 3 0 0 0 3-3A6.5 6.5 0 0 0 12 4zm-3.8 6.5h.01M10.5 7.6h.01M14 7.6h.01"),
    Storage("M4.5 5.5h15a1 1 0 0 1 1 1v3.5a1 1 0 0 1-1 1h-15a1 1 0 0 1-1-1V6.5a1 1 0 0 1 1-1zm0 7.5h15a1 1 0 0 1 1 1v3.5a1 1 0 0 1-1 1h-15a1 1 0 0 1-1-1V14a1 1 0 0 1 1-1zm3-4.8h.01M7.5 15.8h.01"),
    List("M9 6.5h11M9 12h11M9 17.5h11M4.8 6.5h.01M4.8 12h.01M4.8 17.5h.01"),
}

internal enum class CatalogTab(val label: String, val icon: AlphaIcon) {
    Home("Home", AlphaIcon.Home),
    Search("Search", AlphaIcon.Search),
    Settings("Settings", AlphaIcon.Settings),
}

@Composable
internal fun AlphaGlyph(
    icon: AlphaIcon,
    tint: Color,
    modifier: Modifier = Modifier,
    stroke: Float = 1.9f,
) {
    val path = remember(icon) { PathParser().parsePathString(icon.path).toPath() }
    Canvas(modifier) {
        val factor = size.minDimension / 24f
        scale(factor, factor, pivot = Offset.Zero) {
            if (icon.filled) {
                drawPath(path, tint)
            } else {
                drawPath(path, tint, style = Stroke(stroke, cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
        }
    }
}

/**
 * Resolves the target tab index after an interactive horizontal drag release.
 */
internal fun resolveSnappedTabIndex(
    currentFraction: Float,
    velocityX: Float,
    tabCount: Int,
    velocityThreshold: Float = 450f,
): Int {
    val maxIndex = (tabCount - 1).coerceAtLeast(0)
    val base = currentFraction.roundToInt().coerceIn(0, maxIndex)
    return when {
        velocityX > velocityThreshold -> (currentFraction.toInt() + 1).coerceIn(0, maxIndex)
        velocityX < -velocityThreshold -> currentFraction.toInt().coerceIn(0, maxIndex)
        else -> base
    }
}

@Composable
internal fun AlphaNavigation(
    selected: CatalogTab,
    select: (CatalogTab) -> Unit,
    modifier: Modifier = Modifier,
    motion: Boolean = true,
    backdrop: Modifier = Modifier,
    frosted: Boolean = false,
    onMeasuredHeight: (Int) -> Unit = {},
) {
    val density = LocalDensity.current
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val effectiveMotion = motion && LocalStillMotionEnabled.current
    val tabCount = CatalogTab.entries.size

    var dragging by remember { mutableStateOf(false) }
    var lastHapticIndex by remember { mutableIntStateOf(selected.ordinal) }
    var pillHeightPx by remember { mutableIntStateOf(with(density) { 48.dp.roundToPx() }) }
    val fraction = remember { Animatable(selected.ordinal.toFloat()) }
    var dragFraction by remember { mutableFloatStateOf(selected.ordinal.toFloat()) }

    LaunchedEffect(selected, effectiveMotion) {
        if (!dragging) {
            val target = selected.ordinal.toFloat()
            if (effectiveMotion) {
                fraction.animateTo(
                    targetValue = target,
                    animationSpec = spring(dampingRatio = 0.72f, stiffness = Spring.StiffnessMediumLow),
                )
            } else {
                fraction.snapTo(target)
            }
            lastHapticIndex = selected.ordinal
        }
    }

    val pillScale by animateFloatAsState(
        targetValue = if (dragging) 1.045f else 1f,
        animationSpec = if (effectiveMotion) StillMotion.spatialFast else tween(0),
        label = "Navigation pill drag scale",
    )

    // Restrained smoked glass without bright upper edge highlight or hard border.
    val glassFill = if (frosted) Color(0xA6151F23) else Color(0xEB1D272B)
    val activeFraction = if (dragging) dragFraction else fraction.value

    BoxWithConstraints(
        modifier = modifier
            .widthIn(min = 264.dp, max = 384.dp)
            .fillMaxWidth(0.88f)
            .heightIn(min = 56.dp)
            .onSizeChanged { onMeasuredHeight(it.height) }
            .then(backdrop)
            .clip(navigationShape)
            .background(glassFill, navigationShape)
            .padding(5.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        val spacing = 4.dp
        val cellWidth = (maxWidth - spacing * (tabCount - 1)) / tabCount
        val stepPx = with(density) { (cellWidth + spacing).toPx() }.coerceAtLeast(1f)
        val velocityTracker = remember { VelocityTracker() }

        Box(
            Modifier
                .offset { IntOffset((activeFraction * stepPx).roundToInt(), 0) }
                .graphicsLayer {
                    scaleX = pillScale
                    scaleY = pillScale
                }
                .width(cellWidth)
                .heightIn(min = with(density) { pillHeightPx.toDp() })
                .background(StillColors.accent, navigationShape),
        )

        Row(
            Modifier
                .fillMaxWidth()
                .onSizeChanged { pillHeightPx = it.height }
                .selectableGroup()
                .pointerInput(tabCount, stepPx, selected, effectiveMotion) {
                    detectHorizontalDragGestures(
                        onDragStart = {
                            dragging = true
                            dragFraction = fraction.value
                            lastHapticIndex = dragFraction.roundToInt().coerceIn(0, tabCount - 1)
                            velocityTracker.resetTracking()
                            scope.launch { fraction.stop() }
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        },
                        onDragCancel = {
                            dragging = false
                            val restore = selected.ordinal.toFloat()
                            scope.launch {
                                if (effectiveMotion) {
                                    fraction.snapTo(dragFraction)
                                    fraction.animateTo(
                                        restore,
                                        spring(dampingRatio = 0.72f, stiffness = Spring.StiffnessMediumLow),
                                    )
                                } else {
                                    fraction.snapTo(restore)
                                }
                            }
                        },
                        onDragEnd = {
                            val vx = velocityTracker.calculateVelocity().x
                            val targetIndex = resolveSnappedTabIndex(dragFraction, vx, tabCount)
                            val targetTab = CatalogTab.entries[targetIndex]
                            dragging = false
                            scope.launch {
                                fraction.snapTo(dragFraction)
                                if (effectiveMotion) {
                                    fraction.animateTo(
                                        targetIndex.toFloat(),
                                        spring(dampingRatio = 0.72f, stiffness = Spring.StiffnessMediumLow),
                                    )
                                } else {
                                    fraction.snapTo(targetIndex.toFloat())
                                }
                            }
                            if (targetTab != selected) {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                select(targetTab)
                            }
                        },
                        onHorizontalDrag = { change, dragAmount ->
                            change.consume()
                            velocityTracker.addPosition(change.uptimeMillis, change.position)
                            dragFraction = (dragFraction + dragAmount / stepPx).coerceIn(0f, (tabCount - 1).toFloat())
                            val nearest = dragFraction.roundToInt().coerceIn(0, tabCount - 1)
                            if (nearest != lastHapticIndex) {
                                lastHapticIndex = nearest
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            }
                        },
                    )
                },
            horizontalArrangement = Arrangement.spacedBy(spacing),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CatalogTab.entries.forEach { tab ->
                val proximity = (1f - abs(activeFraction - tab.ordinal)).coerceIn(0f, 1f)
                val tint = lerp(Color(0xFFC8D5D8), StillColors.onAccent, proximity)
                val isSelected = selected == tab
                Row(
                    Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .clip(navigationShape)
                        .selectable(
                            selected = isSelected,
                            role = Role.Tab,
                            onClick = {
                                if (!isSelected) {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    select(tab)
                                }
                            },
                        )
                        .padding(horizontal = 6.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AlphaGlyph(tab.icon, tint, Modifier.size(19.dp), if (proximity > 0.5f) 2.2f else 1.85f)
                    BasicText(
                        tab.label,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = TextStyle(
                            color = tint,
                            fontSize = 13.sp,
                            fontWeight = if (proximity > 0.5f) FontWeight.SemiBold else FontWeight.Medium,
                        ),
                    )
                }
            }
        }
    }
}
