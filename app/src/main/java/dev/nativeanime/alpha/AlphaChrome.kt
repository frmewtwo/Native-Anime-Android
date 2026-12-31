package dev.nativeanime.alpha

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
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
import dev.chrisbanes.haze.HazeState
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch

internal val alphaBackground = StillPalette.DefaultDark.background
internal val alphaPanel = StillPalette.DefaultDark.surfaceHigh
internal val alphaInk = StillPalette.DefaultDark.ink
internal val alphaMuted = StillPalette.DefaultDark.muted
internal val alphaAccent = StillPalette.DefaultDark.accent
internal val alphaOnAccent = StillPalette.DefaultDark.onAccent
private val navigationShape = RoundedCornerShape(38.dp)
private val navigationActiveItemShape = RoundedCornerShape(24.dp)
private val navigationInactiveItemShape = RoundedCornerShape(18.dp)

internal enum class CatalogTab(val label: String, val icon: AlphaIcon) {
    Home("Home", AlphaIcon.Home),
    Search("Search", AlphaIcon.Search),
    Settings("Settings", AlphaIcon.Settings),
}

/**
 * Computes the destination tab index on drag release or cancellation using velocity and position.
 */
internal fun snapNavigationTab(
    currentFraction: Float,
    velocityX: Float,
    tabCount: Int,
    selectedIndex: Int,
    cancelled: Boolean = false,
    velocityThreshold: Float = 450f,
): Int {
    val maxIndex = (tabCount - 1).coerceAtLeast(0)
    if (cancelled) return selectedIndex.coerceIn(0, maxIndex)
    return when {
        velocityX > velocityThreshold -> (floor(currentFraction.toDouble()).toInt() + 1).coerceIn(0, maxIndex)
        velocityX < -velocityThreshold -> (ceil(currentFraction.toDouble()).toInt() - 1).coerceIn(0, maxIndex)
        else -> currentFraction.roundToInt().coerceIn(0, maxIndex)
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
): Int = snapNavigationTab(
    currentFraction = currentFraction,
    velocityX = velocityX,
    tabCount = tabCount,
    selectedIndex = currentFraction.roundToInt(),
    cancelled = false,
    velocityThreshold = velocityThreshold,
)

@Composable
internal fun AlphaNavigation(
    selected: CatalogTab,
    select: (CatalogTab) -> Unit,
    modifier: Modifier = Modifier,
    motion: Boolean = true,
    hazeState: HazeState? = null,
    blur: Boolean = true,
    onMeasuredHeight: (Int) -> Unit = {},
) {
    val palette = LocalStillPalette.current
    val themeConfig = LocalStillThemeConfig.current
    val hapticsEnabled = LocalStillHapticsEnabled.current
    val density = LocalDensity.current
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val effectiveMotion = motion && LocalStillMotionEnabled.current && themeConfig.expressiveMotion
    val effectiveBlur = blur && themeConfig.blurEnabled
    val tabCount = CatalogTab.entries.size

    var pressed by remember { mutableStateOf(false) }
    var dragging by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableStateOf<Float?>(null) }
    var pillHeightPx by remember { mutableIntStateOf(with(density) { 46.dp.roundToPx() }) }
    val fraction = remember { Animatable(selected.ordinal.toFloat()) }

    val currentSelected by rememberUpdatedState(selected)
    val currentSelect by rememberUpdatedState(select)
    val currentEffectiveMotion by rememberUpdatedState(effectiveMotion)
    val currentHapticsEnabled by rememberUpdatedState(hapticsEnabled)

    fun performTickHaptic() {
        if (currentHapticsEnabled) {
            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        }
    }

    LaunchedEffect(selected, effectiveMotion) {
        if (!dragging && dragFraction == null) {
            val target = selected.ordinal.toFloat()
            if (fraction.targetValue != target || !fraction.isRunning) {
                if (effectiveMotion) {
                    fraction.animateTo(
                        targetValue = target,
                        animationSpec = StillMotion.navPillSpring,
                    )
                } else {
                    fraction.snapTo(target)
                }
            }
        }
    }

    val pillScale by animateFloatAsState(
        targetValue = if ((pressed || dragging) && effectiveMotion) 1.04f else 1f,
        animationSpec = if (effectiveMotion) StillMotion.spatialFast else tween(0),
        label = "Navigation pill press and drag scale",
    )

    val blurSupported = isHazeBlurSupported(effectiveBlur)
    val blurStyle = rememberStillNavigationBlurStyle(
        blurSupported = blurSupported,
        palette = palette,
        intensity = themeConfig.blurIntensity,
    )

    BoxWithConstraints(
        modifier = modifier
            .widthIn(min = 264.dp, max = 360.dp)
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .onSizeChanged { onMeasuredHeight(it.height) }
            .shadow(
                elevation = if (palette.isDark) 4.dp else 6.dp,
                shape = RoundedCornerShape(999.dp),
                clip = false,
                ambientColor = Color.Black.copy(alpha = 0.22f),
                spotColor = Color.Black.copy(alpha = 0.28f),
            )
            .clip(RoundedCornerShape(999.dp))
            .stillBackdropBlur(
                hazeState = null,
                blurEnabled = false,
                blurStyle = blurStyle,
                fallbackColor = palette.navCapsuleFallbackBg,
                shape = RoundedCornerShape(999.dp),
            )
            .padding(6.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        val spacing = 4.dp
        val cellWidth = (maxWidth - spacing * (tabCount - 1)) / tabCount
        val stepPx = with(density) { (cellWidth + spacing).toPx() }.coerceAtLeast(1f)
        val currentStepPx by rememberUpdatedState(stepPx)
        val activeFraction = dragFraction ?: fraction.value

        Box(
            Modifier
                .offset { IntOffset((activeFraction * stepPx).roundToInt(), 0) }
                .graphicsLayer {
                    scaleX = pillScale
                    scaleY = pillScale
                }
                .width(cellWidth)
                .heightIn(min = with(density) { pillHeightPx.toDp() })
                .clip(RoundedCornerShape(999.dp))
                .then(
                    Modifier.stillBackdropBlur(
                        hazeState = null,
                        blurEnabled = false,
                        blurStyle = blurStyle,
                        fallbackColor = androidx.compose.material3.MaterialTheme.colorScheme.primaryContainer,
                        shape = RoundedCornerShape(999.dp),
                    ),
                ),
        )

        Row(
            Modifier
                .fillMaxWidth()
                .onSizeChanged { pillHeightPx = it.height }
                .selectableGroup()
                .pointerInput(tabCount) {
                    val velocityTracker = VelocityTracker()
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        pressed = true
                        val touchSlop = viewConfiguration.touchSlop
                        lateinit var slop: PointerInputChange
                        var currentFraction = dragFraction ?: fraction.value

                        try {
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id }
                                if (change == null || !change.pressed || change.isConsumed) {
                                    pressed = false
                                    return@awaitEachGesture
                                }
                                val dx = change.position.x - down.position.x
                                val dy = change.position.y - down.position.y
                                if (abs(dy) > touchSlop && abs(dy) > abs(dx)) {
                                    pressed = false
                                    return@awaitEachGesture
                                }
                                if (abs(dx) > touchSlop && abs(dx) >= abs(dy)) {
                                    change.consume()
                                    slop = change
                                    break
                                }
                            }

                            dragging = true
                            val baseFraction = dragFraction ?: fraction.value
                            scope.launch(start = CoroutineStart.UNDISPATCHED) { fraction.stop() }
                            velocityTracker.resetTracking()
                            velocityTracker.addPosition(slop.uptimeMillis, slop.position)
                            currentFraction = (baseFraction + (slop.position.x - down.position.x) / currentStepPx)
                                .coerceIn(0f, (tabCount - 1).toFloat())
                            dragFraction = currentFraction
                            var lastHapticIndex = currentFraction.roundToInt().coerceIn(0, tabCount - 1)
                            performTickHaptic()

                            var cancelled = false
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id }
                                if (change == null) {
                                    cancelled = true
                                    break
                                }
                                if (!change.pressed) {
                                    if (change.isConsumed) cancelled = true
                                    break
                                }
                                val dx = change.positionChange().x
                                if (dx != 0f) {
                                    change.consume()
                                    velocityTracker.addPosition(change.uptimeMillis, change.position)
                                    currentFraction = (currentFraction + dx / currentStepPx)
                                        .coerceIn(0f, (tabCount - 1).toFloat())
                                    dragFraction = currentFraction
                                    val nearest = currentFraction.roundToInt().coerceIn(0, tabCount - 1)
                                    if (nearest != lastHapticIndex) {
                                        lastHapticIndex = nearest
                                        performTickHaptic()
                                    }
                                }
                            }

                            pressed = false
                            dragging = false
                            val vx = velocityTracker.calculateVelocity().x
                            val targetIndex = snapNavigationTab(
                                currentFraction = currentFraction,
                                velocityX = vx,
                                tabCount = tabCount,
                                selectedIndex = currentSelected.ordinal,
                                cancelled = cancelled,
                            )
                            val targetTab = CatalogTab.entries[targetIndex]
                            val target = targetIndex.toFloat()
                            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                                fraction.snapTo(currentFraction)
                                dragFraction = null
                                if (currentEffectiveMotion) {
                                    fraction.animateTo(target, StillMotion.navPillSpring)
                                } else {
                                    fraction.snapTo(target)
                                }
                            }
                            if (!cancelled && targetTab != currentSelected) {
                                performTickHaptic()
                                currentSelect(targetTab)
                            }
                        } catch (e: CancellationException) {
                            pressed = false
                            if (dragging) {
                                dragging = false
                                val restore = currentSelected.ordinal.toFloat()
                                val releaseFraction = dragFraction ?: fraction.value
                                scope.launch(start = CoroutineStart.UNDISPATCHED) {
                                    fraction.snapTo(releaseFraction)
                                    dragFraction = null
                                    if (currentEffectiveMotion) {
                                        fraction.animateTo(restore, StillMotion.navPillSpring)
                                    } else {
                                        fraction.snapTo(restore)
                                    }
                                }
                            }
                            throw e
                        } finally {
                            pressed = false
                            dragging = false
                        }
                    }
                },
            horizontalArrangement = Arrangement.spacedBy(spacing),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val activeInk = androidx.compose.material3.MaterialTheme.colorScheme.onPrimaryContainer
            CatalogTab.entries.forEach { tab ->
                val proximity = (1f - abs(activeFraction - tab.ordinal)).coerceIn(0f, 1f)
                val tint = lerp(palette.navInactiveInk, activeInk, proximity)
                val isSelected = selected == tab
                Column(
                    Modifier
                        .weight(1f)
                        .heightIn(min = 52.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .selectable(
                            selected = isSelected,
                            role = Role.Tab,
                            onClick = {
                                if (!isSelected) {
                                    performTickHaptic()
                                    select(tab)
                                }
                            },
                        )
                        .padding(horizontal = 6.dp, vertical = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically),
                ) {
                    val iconScale = if (effectiveMotion) 1f + (proximity * 0.08f) else 1f
                    StillIcon(
                        tab.icon,
                        tint,
                        Modifier
                            .size(20.dp)
                            .graphicsLayer {
                                scaleX = iconScale
                                scaleY = iconScale
                            },
                        filled = proximity > 0.5f,
                    )
                    BasicText(
                        tab.label,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                        style = TextStyle(
                            color = tint,
                            fontFamily = StillTitleFont,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            lineHeight = 12.sp,
                        ),
                    )
                }
            }
        }
    }
}
