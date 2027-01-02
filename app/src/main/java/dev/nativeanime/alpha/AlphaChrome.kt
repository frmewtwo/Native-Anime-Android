package dev.nativeanime.alpha

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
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
import androidx.compose.foundation.layout.wrapContentWidth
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
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.unit.sp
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
private val navigationShape = RoundedCornerShape(32.dp)
private val navigationActiveItemShape = RoundedCornerShape(26.dp)
private val navigationInactiveItemShape = RoundedCornerShape(24.dp)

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

@OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun AlphaNavigation(
    selected: CatalogTab,
    select: (CatalogTab) -> Unit,
    modifier: Modifier = Modifier,
    motion: Boolean = true,
    onMeasuredHeight: (Int) -> Unit = {},
) {
    val palette = LocalStillPalette.current
    val themeConfig = LocalStillThemeConfig.current
    val hapticsEnabled = LocalStillHapticsEnabled.current
    val density = LocalDensity.current
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val effectiveMotion = motion && LocalStillMotionEnabled.current && themeConfig.expressiveMotion
    val tabCount = CatalogTab.entries.size

    var dragging by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableStateOf<Float?>(null) }
    val indicatorFraction = remember { Animatable(selected.ordinal.toFloat()) }
    var pillHeightPx by remember { mutableIntStateOf(with(density) { 52.dp.roundToPx() }) }

    val currentSelected by rememberUpdatedState(selected)
    val currentSelect by rememberUpdatedState(select)
    val currentEffectiveMotion by rememberUpdatedState(effectiveMotion)
    val currentHapticsEnabled by rememberUpdatedState(hapticsEnabled)

    val navSpring = remember { spring<Float>(dampingRatio = 0.78f, stiffness = 480f) }

    fun performTickHaptic() {
        if (currentHapticsEnabled) {
            haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
        }
    }

    LaunchedEffect(selected, effectiveMotion) {
        if (!dragging && dragFraction == null) {
            val target = selected.ordinal.toFloat()
            if (indicatorFraction.targetValue != target || !indicatorFraction.isRunning) {
                if (effectiveMotion) {
                    indicatorFraction.animateTo(target, navSpring)
                } else {
                    indicatorFraction.snapTo(target)
                }
            }
        }
    }

    val containerColor = if (palette.isDark) {
        MaterialTheme.colorScheme.surfaceContainerHigh
    } else {
        MaterialTheme.colorScheme.surfaceContainer
    }
    val pillScale by animateFloatAsState(
        targetValue = if (dragging && effectiveMotion) 1.03f else 1f,
        animationSpec = if (effectiveMotion) MaterialTheme.motionScheme.fastSpatialSpec() else tween(0),
        label = "Navigation pill drag scale",
    )

    BoxWithConstraints(
        modifier = modifier
            .widthIn(min = 264.dp, max = 328.dp)
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .onSizeChanged { onMeasuredHeight(it.height) }
            .graphicsLayer {
                scaleX = pillScale
                scaleY = pillScale
            }
            .shadow(
                elevation = 14.dp,
                shape = navigationShape,
                clip = false,
                ambientColor = Color.Black.copy(alpha = if (palette.isDark) 0.28f else 0.14f),
                spotColor = Color.Black.copy(alpha = if (palette.isDark) 0.34f else 0.18f),
            )
            .clip(navigationShape)
            .background(containerColor, navigationShape)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, navigationShape)
            .padding(horizontal = 6.dp, vertical = 6.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        val innerGap = 4.dp
        val cellWidth = (maxWidth - innerGap * (tabCount - 1)) / tabCount
        val stepPx = with(density) { (cellWidth + innerGap).toPx() }.coerceAtLeast(1f)
        val currentStepPx by rememberUpdatedState(stepPx)
        val activeFraction = dragFraction ?: indicatorFraction.value

        // Single gliding accent pill driven by one crisp spring (zero sibling width fighting).
        Box(
            Modifier
                .offset { IntOffset((activeFraction * stepPx).roundToInt(), 0) }
                .width(cellWidth)
                .heightIn(min = with(density) { pillHeightPx.toDp() })
                .clip(navigationActiveItemShape)
                .background(palette.accent, navigationActiveItemShape),
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
                .onSizeChanged { pillHeightPx = it.height }
                .selectableGroup()
                .pointerInput(tabCount) {
                    val velocityTracker = VelocityTracker()
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val touchSlop = viewConfiguration.touchSlop
                        lateinit var slop: PointerInputChange
                        var currentFraction = dragFraction ?: indicatorFraction.value

                        try {
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id }
                                if (change == null || !change.pressed || change.isConsumed) {
                                    return@awaitEachGesture
                                }
                                val dx = change.position.x - down.position.x
                                val dy = change.position.y - down.position.y
                                if (abs(dy) > touchSlop && abs(dy) > abs(dx)) {
                                    return@awaitEachGesture
                                }
                                if (abs(dx) > touchSlop && abs(dx) >= abs(dy)) {
                                    change.consume()
                                    slop = change
                                    break
                                }
                            }

                            dragging = true
                            val baseFraction = dragFraction ?: indicatorFraction.value
                            scope.launch(start = CoroutineStart.UNDISPATCHED) { indicatorFraction.stop() }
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
                                indicatorFraction.snapTo(currentFraction)
                                dragFraction = null
                                if (currentEffectiveMotion) {
                                    indicatorFraction.animateTo(target, navSpring)
                                } else {
                                    indicatorFraction.snapTo(target)
                                }
                            }
                            // Defer onSelected commit until pointer-up so tabs do not recompose mid-scrub.
                            if (!cancelled && targetTab != currentSelected) {
                                performTickHaptic()
                                currentSelect(targetTab)
                            }
                        } catch (e: CancellationException) {
                            dragging = false
                            val restore = currentSelected.ordinal.toFloat()
                            val releaseFraction = dragFraction ?: indicatorFraction.value
                            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                                indicatorFraction.snapTo(releaseFraction)
                                dragFraction = null
                                if (currentEffectiveMotion) {
                                    indicatorFraction.animateTo(restore, navSpring)
                                } else {
                                    indicatorFraction.snapTo(restore)
                                }
                            }
                            throw e
                        } finally {
                            dragging = false
                        }
                    }
                },
            horizontalArrangement = Arrangement.spacedBy(innerGap),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val labelEffectsSpec = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
            CatalogTab.entries.forEach { tab ->
                val expansion = (1f - abs(activeFraction - tab.ordinal)).coerceIn(0f, 1f)
                val tint = lerp(palette.navInactiveInk, palette.onAccent, expansion)
                val isSelected = selected == tab
                val labelTargetAlpha = if (expansion > 0.35f) ((expansion - 0.35f) / 0.65f).coerceIn(0f, 1f) else 0f
                val animatedLabelAlpha by animateFloatAsState(
                    targetValue = labelTargetAlpha,
                    animationSpec = if (effectiveMotion) labelEffectsSpec else tween(0),
                    label = "Nav label alpha",
                )
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 52.dp)
                        .clip(navigationInactiveItemShape)
                        .selectable(
                            selected = isSelected,
                            role = Role.Tab,
                            onClick = {
                                if (!isSelected) {
                                    performTickHaptic()
                                    select(tab)
                                }
                            },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 10.dp),
                    ) {
                        StillIcon(
                            icon = tab.icon,
                            tint = tint,
                            modifier = Modifier
                                .size(21.dp)
                                .graphicsLayer {
                                    val s = 1f + expansion * 0.06f
                                    scaleX = s
                                    scaleY = s
                                },
                            filled = expansion > 0.5f,
                        )
                        Box(
                            modifier = Modifier
                                .wrapContentWidth(align = Alignment.Start, unbounded = true)
                                .graphicsLayer { alpha = animatedLabelAlpha },
                        ) {
                            if (expansion > 0.30f) {
                                BasicText(
                                    text = tab.label,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Clip,
                                    style = TextStyle(
                                        color = tint,
                                        fontFamily = StillTitleFont,
                                        fontSize = 12.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        lineHeight = 16.sp,
                                    ),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
