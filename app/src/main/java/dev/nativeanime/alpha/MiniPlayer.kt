package dev.nativeanime.alpha

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.MutableLongState
import androidx.compose.runtime.Stable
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
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.unit.sp
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Explicit presentation destinations for STILL's single authoritative [PlaybackSession].
 * Dragging and transition animations are tracked independently from destination so active
 * pointer gestures are never torn down mid-interaction.
 */
internal enum class PlayerDestination {
    Closed,
    Mini,
    ExpandedPortrait,
    ExpandedLandscape,
    ;

    val isExpanded: Boolean
        get() = this == ExpandedPortrait || this == ExpandedLandscape

    val reservesCatalogSpace: Boolean
        get() = this == Mini
}

@Immutable
internal data class MiniPlayerGeometrySnapshot(
    val rootWidthPx: Float,
    val rootHeightPx: Float,
    val miniCardBounds: Rect,
    val miniVideoBounds: Rect,
)

/**
 * Pure, JVM-testable geometry, inset, and gesture physics helpers for the mini-player.
 */
internal object MiniPlayerPhysics {
    fun computeExpandProgressAfterDrag(
        startProgress: Float,
        deltaY: Float,
        dragRangePx: Float,
    ): Float {
        val safeRange = dragRangePx.coerceAtLeast(120f)
        return (startProgress - deltaY / safeRange).coerceIn(0f, 1f)
    }

    /**
     * Returns true when releasing an expanded/mini vertical drag should settle to [PlayerDestination.Mini].
     */
    fun shouldSettleToMini(
        progress: Float,
        velocityY: Float,
        progressThreshold: Float = 0.68f,
        velocityThresholdPxPerSec: Float = 900f,
    ): Boolean = when {
        velocityY > velocityThresholdPxPerSec -> true
        velocityY < -velocityThresholdPxPerSec -> false
        else -> progress < progressThreshold
    }

    /**
     * Returns true when releasing a mini-player dismiss drag should close playback.
     */
    fun shouldDismissMini(
        offsetX: Float,
        offsetY: Float,
        cardWidthPx: Float,
        velocityX: Float,
        velocityY: Float,
        horizontalFractionThreshold: Float = 0.34f,
        downwardThresholdPx: Float = 120f,
        velocityThresholdPxPerSec: Float = 950f,
    ): Boolean {
        val safeWidth = cardWidthPx.coerceAtLeast(180f)
        return when {
            abs(velocityX) > velocityThresholdPxPerSec -> true
            velocityY > velocityThresholdPxPerSec -> true
            abs(offsetX) > safeWidth * horizontalFractionThreshold -> true
            offsetY > downwardThresholdPx -> true
            else -> false
        }
    }

    fun normalizeVelocity(velocityPxPerSec: Float, travelPx: Float): Float {
        val safeTravel = travelPx.coerceAtLeast(180f)
        return (-velocityPxPerSec / safeTravel).coerceIn(-6f, 6f)
    }

    fun interpolateRect(from: Rect, to: Rect, fraction: Float): Rect {
        val t = fraction.coerceIn(0f, 1f)
        return Rect(
            left = from.left + (to.left - from.left) * t,
            top = from.top + (to.top - from.top) * t,
            right = from.right + (to.right - from.right) * t,
            bottom = from.bottom + (to.bottom - from.bottom) * t,
        )
    }

    fun interpolateRadius(mini: Dp, expanded: Dp, fraction: Float): Dp =
        lerp(mini, expanded, fraction.coerceIn(0f, 1f))

    /**
     * Guards against stale pre-rotation bounds by verifying the measured mini-player rect fits
     * reasonably inside the current window, otherwise computing a deterministic fallback rect.
     */
    fun resolveMiniCardBounds(
        measured: Rect?,
        rootWidthPx: Float,
        rootHeightPx: Float,
        horizontalMarginPx: Float,
        cardHeightPx: Float,
        bottomClearancePx: Float,
    ): Rect {
        val valid = measured != null &&
            measured.width >= 160f &&
            measured.height >= 40f &&
            measured.left >= -4f &&
            measured.top >= 0f &&
            measured.right <= rootWidthPx + 4f &&
            measured.bottom <= rootHeightPx + 4f
        if (valid) return measured
        val left = horizontalMarginPx.coerceAtLeast(0f)
        val right = (rootWidthPx - horizontalMarginPx).coerceAtLeast(left + 160f)
        val bottom = (rootHeightPx - bottomClearancePx).coerceAtLeast(cardHeightPx)
        return Rect(
            left = left,
            top = bottom - cardHeightPx,
            right = right,
            bottom = bottom,
        )
    }

    fun resolveMiniVideoBounds(
        cardBounds: Rect,
        measuredVideo: Rect?,
        insetPx: Float,
        videoWidthPx: Float,
        videoHeightPx: Float,
    ): Rect {
        val valid = measuredVideo != null &&
            measuredVideo.width >= 48f &&
            measuredVideo.height >= 28f &&
            measuredVideo.left >= cardBounds.left - 4f &&
            measuredVideo.right <= cardBounds.right + 4f &&
            measuredVideo.top >= cardBounds.top - 4f &&
            measuredVideo.bottom <= cardBounds.bottom + 4f
        if (valid) return measuredVideo
        val left = cardBounds.left + insetPx
        val top = cardBounds.top + ((cardBounds.height - videoHeightPx) * 0.5f).coerceAtLeast(0f)
        return Rect(
            left = left,
            top = top,
            right = (left + videoWidthPx).coerceAtMost(cardBounds.right),
            bottom = (top + videoHeightPx).coerceAtMost(cardBounds.bottom),
        )
    }

    fun computeDefaultPortraitVideoRect(
        rootWidthPx: Float,
        leftInsetPx: Float,
        rightInsetPx: Float,
        topInsetPx: Float,
        horizontalPaddingPx: Float,
        verticalPaddingPx: Float,
        headerHeightPx: Float,
        sectionSpacingPx: Float,
    ): Rect {
        val left = leftInsetPx + horizontalPaddingPx
        val right = (rootWidthPx - rightInsetPx - horizontalPaddingPx).coerceAtLeast(left + 160f)
        val width = right - left
        val height = width * (9f / 16f)
        val top = topInsetPx + verticalPaddingPx + headerHeightPx + sectionSpacingPx
        return Rect(left = left, top = top, right = right, bottom = top + height)
    }
}

/**
 * Coordinates smooth, interruptible transitions between [PlayerDestination.Closed],
 * [PlayerDestination.Mini], [PlayerDestination.ExpandedPortrait], and
 * [PlayerDestination.ExpandedLandscape] with a single authoritative transition job.
 */
@Stable
internal class MiniPlayerController {
    var destination by mutableStateOf(PlayerDestination.Closed)
        private set

    var isDragging by mutableStateOf(false)
        private set

    var isTransitioning by mutableStateOf(false)
        private set

    var isDismissing by mutableStateOf(false)
        private set

    // 1f = fully expanded player, 0f = docked mini-player.
    val expandProgress = Animatable(1f)
    val dismissOffsetX = Animatable(0f)
    val dismissOffsetY = Animatable(0f)
    val dismissAlpha = Animatable(1f)

    // Synchronous drag state avoids spawning a coroutine per pointer-move event.
    private var dragExpandProgress by mutableFloatStateOf(1f)
    private var dragDismissX by mutableFloatStateOf(0f)
    private var dragDismissY by mutableFloatStateOf(0f)
    private var dragDismissAlpha by mutableFloatStateOf(1f)

    val effectiveExpandProgress: Float
        get() = (if (isDragging) dragExpandProgress else expandProgress.value).coerceIn(0f, 1f)

    val effectiveDismissX: Float
        get() = if (isDragging) dragDismissX else dismissOffsetX.value

    val effectiveDismissY: Float
        get() = if (isDragging) dragDismissY else dismissOffsetY.value

    val effectiveDismissAlpha: Float
        get() = (if (isDragging) dragDismissAlpha else dismissAlpha.value).coerceIn(0f, 1f)

    /**
     * Immediately true once user intent selects expanded playback (including while expanding),
     * ensuring Home stops receiving input and floating navigation yields immediately.
     */
    val ownsFullScreen: Boolean
        get() = destination.isExpanded && !isDismissing

    val reservesCatalogSpace: Boolean
        get() = !isDismissing && destination == PlayerDestination.Mini

    // Measured in root window coordinates.
    var measuredMiniCardBounds by mutableStateOf<Rect?>(null)
    var measuredMiniVideoBounds by mutableStateOf<Rect?>(null)
    var measuredExpandedVideoBounds by mutableStateOf<Rect?>(null)
    var measuredMiniHeightPx by mutableIntStateOf(0)

    private var transitionJob: Job? = null
    private var transitionToken = 0

    private fun nextToken(): Int {
        transitionJob?.cancel()
        transitionJob = null
        return ++transitionToken
    }

    fun onSessionOpened(
        scope: CoroutineScope,
        initialDestination: PlayerDestination,
        motionEnabled: Boolean,
    ) {
        val target = if (initialDestination.isExpanded) initialDestination else PlayerDestination.ExpandedPortrait
        val token = nextToken()
        isDragging = false
        isDismissing = false
        destination = target
        dragDismissX = 0f
        dragDismissY = 0f
        dragDismissAlpha = 1f
        dragExpandProgress = 1f
        isTransitioning = motionEnabled && expandProgress.value < 0.99f
        transitionJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            dismissOffsetX.snapTo(0f)
            dismissOffsetY.snapTo(0f)
            dismissAlpha.snapTo(1f)
            if (isTransitioning) {
                expandProgress.animateTo(1f, StillMotion.miniPlayerSpring)
            } else {
                expandProgress.snapTo(1f)
            }
            if (token == transitionToken) {
                isTransitioning = false
            }
        }
    }

    fun onSessionClosedExternally(scope: CoroutineScope) {
        nextToken()
        destination = PlayerDestination.Closed
        isDragging = false
        isTransitioning = false
        isDismissing = false
        dragExpandProgress = 1f
        dragDismissX = 0f
        dragDismissY = 0f
        dragDismissAlpha = 1f
        transitionJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            expandProgress.snapTo(1f)
            dismissOffsetX.snapTo(0f)
            dismissOffsetY.snapTo(0f)
            dismissAlpha.snapTo(1f)
        }
    }

    fun setOrientationDestination(isLandscape: Boolean) {
        if (!destination.isExpanded || isDismissing) return
        destination = if (isLandscape) {
            PlayerDestination.ExpandedLandscape
        } else {
            PlayerDestination.ExpandedPortrait
        }
    }

    fun minimize(
        scope: CoroutineScope,
        motionEnabled: Boolean,
        initialVelocity: Float = 0f,
        onStartMinimize: () -> Unit = {},
        onSettled: () -> Unit = {},
    ) {
        if (destination == PlayerDestination.Closed || isDismissing) return
        val startProgress = effectiveExpandProgress
        val token = nextToken()
        isDragging = false
        destination = PlayerDestination.Mini
        isTransitioning = motionEnabled
        dragExpandProgress = startProgress
        dragDismissX = 0f
        dragDismissY = 0f
        dragDismissAlpha = 1f
        onStartMinimize()
        transitionJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            expandProgress.snapTo(startProgress)
            dismissOffsetX.snapTo(0f)
            dismissOffsetY.snapTo(0f)
            dismissAlpha.snapTo(1f)
            if (motionEnabled) {
                expandProgress.animateTo(
                    targetValue = 0f,
                    animationSpec = StillMotion.miniPlayerSpring,
                    initialVelocity = initialVelocity,
                )
            } else {
                expandProgress.snapTo(0f)
            }
            if (token == transitionToken) {
                isTransitioning = false
                onSettled()
            }
        }
    }

    /**
     * Always expands playback into [PlayerDestination.ExpandedPortrait], never restoring a
     * previous landscape fullscreen orientation.
     */
    fun expandToPortrait(
        scope: CoroutineScope,
        motionEnabled: Boolean,
        initialVelocity: Float = 0f,
        onStartExpand: () -> Unit = {},
        onSettled: () -> Unit = {},
    ) {
        if (destination == PlayerDestination.Closed || isDismissing) return
        val startProgress = effectiveExpandProgress
        val token = nextToken()
        isDragging = false
        destination = PlayerDestination.ExpandedPortrait
        isTransitioning = motionEnabled
        dragExpandProgress = startProgress
        dragDismissX = 0f
        dragDismissY = 0f
        dragDismissAlpha = 1f
        onStartExpand()
        transitionJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            expandProgress.snapTo(startProgress)
            dismissOffsetX.snapTo(0f)
            dismissOffsetY.snapTo(0f)
            dismissAlpha.snapTo(1f)
            if (motionEnabled) {
                expandProgress.animateTo(
                    targetValue = 1f,
                    animationSpec = StillMotion.miniPlayerSpring,
                    initialVelocity = initialVelocity,
                )
            } else {
                expandProgress.snapTo(1f)
            }
            if (token == transitionToken) {
                isTransitioning = false
                onSettled()
            }
        }
    }

    fun beginDrag() {
        if (destination == PlayerDestination.Closed || isDismissing) return
        nextToken()
        dragExpandProgress = expandProgress.value
        dragDismissX = dismissOffsetX.value
        dragDismissY = dismissOffsetY.value
        dragDismissAlpha = dismissAlpha.value
        isDragging = true
        isTransitioning = false
    }

    fun dragExpandProgressTo(progress: Float) {
        if (!isDragging) return
        dragExpandProgress = progress.coerceIn(0f, 1f)
    }

    fun endExpandDrag(
        scope: CoroutineScope,
        motionEnabled: Boolean,
        velocityY: Float,
        travelPx: Float,
        onMinimizeStart: () -> Unit = {},
        onExpandStart: () -> Unit = {},
    ) {
        if (!isDragging) return
        val progress = dragExpandProgress
        val normalizedVel = MiniPlayerPhysics.normalizeVelocity(velocityY, travelPx)
        if (MiniPlayerPhysics.shouldSettleToMini(progress, velocityY)) {
            minimize(
                scope = scope,
                motionEnabled = motionEnabled,
                initialVelocity = normalizedVel,
                onStartMinimize = onMinimizeStart,
            )
        } else {
            expandToPortrait(
                scope = scope,
                motionEnabled = motionEnabled,
                initialVelocity = normalizedVel,
                onStartExpand = onExpandStart,
            )
        }
    }

    fun dragDismissTo(dx: Float, dy: Float, cardWidthPx: Float, downwardDismissPx: Float) {
        if (!isDragging) return
        val safeWidth = cardWidthPx.coerceAtLeast(180f)
        val safeDown = downwardDismissPx.coerceAtLeast(120f)
        val clampedY = dy.coerceAtLeast(0f)
        val distanceRatio = maxOf(abs(dx) / safeWidth, clampedY / (safeDown * 1.8f)).coerceIn(0f, 1f)
        dragDismissX = dx
        dragDismissY = clampedY
        dragDismissAlpha = 1f - distanceRatio * 0.45f
    }

    fun cancelDrag(scope: CoroutineScope, motionEnabled: Boolean) {
        if (!isDragging) return
        if (destination == PlayerDestination.Mini) {
            settleOrDismissMini(
                scope = scope,
                motionEnabled = motionEnabled,
                cardWidthPx = 320f,
                downwardDismissPx = 120f,
                velocityX = 0f,
                velocityY = 0f,
                onDismissFinished = {},
            )
        } else {
            val targetProgress = dragExpandProgress
            val token = nextToken()
            isDragging = false
            isTransitioning = motionEnabled
            transitionJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
                expandProgress.snapTo(targetProgress)
                if (motionEnabled) {
                    expandProgress.animateTo(1f, StillMotion.miniPlayerSpring)
                } else {
                    expandProgress.snapTo(1f)
                }
                if (token == transitionToken) isTransitioning = false
            }
        }
    }

    fun settleOrDismissMini(
        scope: CoroutineScope,
        motionEnabled: Boolean,
        cardWidthPx: Float,
        downwardDismissPx: Float,
        velocityX: Float,
        velocityY: Float,
        onDismissFinished: () -> Unit,
    ) {
        if (isDismissing || destination == PlayerDestination.Closed) return
        val startX = effectiveDismissX
        val startY = effectiveDismissY
        val startAlpha = effectiveDismissAlpha
        val shouldDismiss = MiniPlayerPhysics.shouldDismissMini(
            offsetX = startX,
            offsetY = startY,
            cardWidthPx = cardWidthPx,
            velocityX = velocityX,
            velocityY = velocityY,
            downwardThresholdPx = downwardDismissPx,
        )
        if (shouldDismiss) {
            val targetX = when {
                abs(startX) > cardWidthPx * 0.08f || abs(velocityX) > 350f -> {
                    val dir = if (abs(velocityX) > 200f) {
                        if (velocityX >= 0f) 1f else -1f
                    } else if (startX >= 0f) 1f else -1f
                    dir * (cardWidthPx.coerceAtLeast(320f) * 1.15f)
                }
                else -> 0f
            }
            val targetY = if (targetX == 0f) downwardDismissPx * 1.8f else startY
            dismiss(
                scope = scope,
                motionEnabled = motionEnabled,
                targetX = targetX,
                targetY = targetY,
                initialVelocityX = velocityX,
                initialVelocityY = velocityY,
                onDismissFinished = onDismissFinished,
            )
        } else {
            val token = nextToken()
            isDragging = false
            isTransitioning = motionEnabled
            transitionJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
                dismissOffsetX.snapTo(startX)
                dismissOffsetY.snapTo(startY)
                dismissAlpha.snapTo(startAlpha)
                if (motionEnabled) {
                    val xJob = launch { dismissOffsetX.animateTo(0f, StillMotion.miniPlayerSpring, initialVelocity = velocityX) }
                    val yJob = launch { dismissOffsetY.animateTo(0f, StillMotion.miniPlayerSpring, initialVelocity = velocityY) }
                    dismissAlpha.animateTo(1f, StillMotion.effectsFast)
                    xJob.join()
                    yJob.join()
                } else {
                    dismissOffsetX.snapTo(0f)
                    dismissOffsetY.snapTo(0f)
                    dismissAlpha.snapTo(1f)
                }
                if (token == transitionToken) {
                    dragDismissX = 0f
                    dragDismissY = 0f
                    dragDismissAlpha = 1f
                    isTransitioning = false
                }
            }
        }
    }

    fun dismiss(
        scope: CoroutineScope,
        motionEnabled: Boolean,
        targetX: Float = 0f,
        targetY: Float = 160f,
        initialVelocityX: Float = 0f,
        initialVelocityY: Float = 0f,
        onDismissFinished: () -> Unit,
    ) {
        if (isDismissing || destination == PlayerDestination.Closed) return
        val startX = effectiveDismissX
        val startY = effectiveDismissY
        val startAlpha = effectiveDismissAlpha
        val token = nextToken()
        isDragging = false
        isDismissing = true
        isTransitioning = motionEnabled
        transitionJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            dismissOffsetX.snapTo(startX)
            dismissOffsetY.snapTo(startY)
            dismissAlpha.snapTo(startAlpha)
            if (motionEnabled) {
                val spatialSpec = androidx.compose.animation.core.spring<Float>(
                    dampingRatio = 0.72f,
                    stiffness = 700f,
                )
                val effectsSpec = androidx.compose.animation.core.spring<Float>(
                    dampingRatio = androidx.compose.animation.core.Spring.DampingRatioNoBouncy,
                    stiffness = 3800f,
                )
                val tx = if (targetX != 0f) {
                    launch { dismissOffsetX.animateTo(targetX, spatialSpec, initialVelocity = initialVelocityX) }
                } else null
                val ty = launch { dismissOffsetY.animateTo(targetY, spatialSpec, initialVelocity = initialVelocityY) }
                dismissAlpha.animateTo(0f, effectsSpec)
                tx?.join()
                ty.join()
            } else {
                dismissAlpha.snapTo(0f)
            }
            if (token == transitionToken) {
                destination = PlayerDestination.Closed
                isDismissing = false
                isTransitioning = false
                dragExpandProgress = 1f
                dragDismissX = 0f
                dragDismissY = 0f
                dragDismissAlpha = 1f
                expandProgress.snapTo(1f)
                dismissOffsetX.snapTo(0f)
                dismissOffsetY.snapTo(0f)
                dismissAlpha.snapTo(1f)
                onDismissFinished()
            }
        }
    }
}

/**
 * Isolated bottom-edge progress bar for the mini-player card so 4 Hz playback ticks
 * only redraw this hairline strip rather than recomposing the whole card or catalog.
 */
@Composable
private fun MiniPlayerProgressBar(
    positionMs: MutableLongState,
    bufferedPositionMs: MutableLongState,
    durationMs: Long,
    accent: Color,
    trackColor: Color,
    modifier: Modifier = Modifier,
) {
    androidx.compose.foundation.Canvas(modifier.fillMaxWidth().height(3.dp)) {
        val w = size.width
        val h = size.height
        drawRect(color = trackColor, size = size)
        if (durationMs <= 0L) return@Canvas
        val range = durationMs.toFloat().coerceAtLeast(1f)
        val bufferedFraction = (bufferedPositionMs.longValue.toFloat() / range).coerceIn(0f, 1f)
        val playedFraction = (positionMs.longValue.toFloat() / range).coerceIn(0f, 1f)
        if (bufferedFraction > 0f) {
            drawRect(
                color = accent.copy(alpha = 0.34f),
                size = androidx.compose.ui.geometry.Size(w * bufferedFraction, h),
            )
        }
        if (playedFraction > 0f) {
            drawRect(
                color = accent,
                size = androidx.compose.ui.geometry.Size(w * playedFraction, h),
            )
        }
    }
}

internal val MiniPlayerCardHeight = 68.dp
internal val MiniPlayerVideoWidth = 104.dp
internal val MiniPlayerVideoHeight = 58.dp
internal val MiniPlayerVideoInset = 5.dp
internal val MiniPlayerVideoCornerRadius = 14.dp
internal val MiniPlayerHorizontalMargin = 12.dp
internal val MiniPlayerVerticalGap = 8.dp
internal val MiniPlayerCornerRadius = 20.dp

/**
 * STILL's YouTube-style floating mini-player card chrome rendered directly above navigation.
 * Does NOT host a second video composable — the single live video viewport slides directly into
 * the thumbnail slot measured via [onVideoSlotPositioned].
 */
@Composable
internal fun MiniPlayerCardChrome(
    title: String,
    episodeLabel: String,
    isPlaying: Boolean,
    isBuffering: Boolean,
    positionMs: MutableLongState,
    bufferedPositionMs: MutableLongState,
    durationMs: Long,
    controller: MiniPlayerController,
    onExpand: () -> Unit,
    onTogglePlayback: () -> Unit,
    onClose: () -> Unit,
    onVideoSlotPositioned: (Rect) -> Unit,
    dragTravelPx: Float,
    modifier: Modifier = Modifier,
    alpha: Float = 1f,
) {
    val palette = LocalStillPalette.current
    val motion = LocalStillMotionEnabled.current
    val haptics = rememberStillHaptics()
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val downwardDismissPx = with(density) { 88.dp.toPx() }
    var cardWidthPx by remember { mutableFloatStateOf(0f) }
    val shape = RoundedCornerShape(MiniPlayerCornerRadius)
    val controlsWidthPx = with(density) { 100.dp.toPx() }

    val swipeModifier = Modifier.pointerInput(motion, dragTravelPx, downwardDismissPx) {
        val touchSlop = viewConfiguration.touchSlop
        val tracker = VelocityTracker()
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            // Keep Play/Pause and Close clicks strictly isolated from card drag gestures.
            if (cardWidthPx > 0f && down.position.x > cardWidthPx - controlsWidthPx) {
                return@awaitEachGesture
            }
            var dragMode = 0 // 0 = undecided, 1 = dismiss (x/down), 2 = expand (up)
            var totalDx = 0f
            var totalDy = 0f
            while (true) {
                val event = awaitPointerEvent()
                val change = event.changes.firstOrNull { it.id == down.id }
                if (change == null) {
                    if (dragMode != 0) controller.cancelDrag(scope, motion)
                    break
                }
                if (!change.pressed) {
                    if (dragMode == 1) {
                        val vel = tracker.calculateVelocity()
                        controller.settleOrDismissMini(
                            scope = scope,
                            motionEnabled = motion,
                            cardWidthPx = cardWidthPx,
                            downwardDismissPx = downwardDismissPx,
                            velocityX = vel.x,
                            velocityY = vel.y,
                            onDismissFinished = onClose,
                        )
                    } else if (dragMode == 2) {
                        val vel = tracker.calculateVelocity()
                        controller.endExpandDrag(
                            scope = scope,
                            motionEnabled = motion,
                            velocityY = vel.y,
                            travelPx = dragTravelPx,
                            onExpandStart = onExpand,
                        )
                    }
                    break
                }
                val delta = change.positionChange()
                totalDx += delta.x
                totalDy += delta.y
                if (dragMode == 0) {
                    if (abs(totalDx) > touchSlop && abs(totalDx) > abs(totalDy) * 1.15f) {
                        dragMode = 1
                        controller.beginDrag()
                        tracker.resetTracking()
                        tracker.addPosition(change.uptimeMillis, change.position)
                    } else if (totalDy > touchSlop && abs(totalDy) > abs(totalDx)) {
                        dragMode = 1
                        controller.beginDrag()
                        tracker.resetTracking()
                        tracker.addPosition(change.uptimeMillis, change.position)
                    } else if (totalDy < -touchSlop && abs(totalDy) > abs(totalDx)) {
                        dragMode = 2
                        controller.beginDrag()
                        tracker.resetTracking()
                        tracker.addPosition(change.uptimeMillis, change.position)
                    }
                }
                if (dragMode == 1) {
                    change.consume()
                    tracker.addPosition(change.uptimeMillis, change.position)
                    controller.dragDismissTo(totalDx, totalDy, cardWidthPx, downwardDismissPx)
                } else if (dragMode == 2) {
                    change.consume()
                    tracker.addPosition(change.uptimeMillis, change.position)
                    val progress = MiniPlayerPhysics.computeExpandProgressAfterDrag(0f, totalDy, dragTravelPx)
                    controller.dragExpandProgressTo(progress)
                }
            }
        }
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(MiniPlayerCardHeight)
            .onSizeChanged { cardWidthPx = it.width.toFloat() }
            .graphicsLayer {
                this.alpha = alpha * controller.effectiveDismissAlpha
                translationX = controller.effectiveDismissX
                translationY = controller.effectiveDismissY
            }
            .shadow(
                elevation = if (palette.isDark) 10.dp else 8.dp,
                shape = shape,
                clip = false,
                ambientColor = Color.Black.copy(alpha = 0.34f),
                spotColor = Color.Black.copy(alpha = 0.38f),
            )
            .clip(shape)
            .background(palette.surfaceHigh.copy(alpha = 0.96f), shape)
            .border(0.75.dp, palette.borderStrong, shape)
            .then(swipeModifier)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                role = Role.Button,
                onClickLabel = "Expand player",
                onClick = {
                    haptics(StillHaptic.Tap)
                    onExpand()
                },
            ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(start = MiniPlayerVideoInset, end = 4.dp, top = MiniPlayerVideoInset, bottom = MiniPlayerVideoInset),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // Destination anchor for the single live video viewport (never hosts a second decoder/surface).
            Box(
                modifier = Modifier
                    .width(MiniPlayerVideoWidth)
                    .height(MiniPlayerVideoHeight)
                    .clip(RoundedCornerShape(MiniPlayerVideoCornerRadius))
                    .background(Color.Black.copy(alpha = 0.12f))
                    .onGloballyPositioned { coords ->
                        onVideoSlotPositioned(coords.boundsInRoot())
                    },
            )

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                BasicText(
                    text = title.ifBlank { "Now playing" },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = TextStyle(
                        fontFamily = StillTitleFont,
                        color = palette.ink,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = (-0.25).sp,
                    ),
                )
                BasicText(
                    text = if (isBuffering) "Buffering · $episodeLabel" else episodeLabel,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = TextStyle(
                        fontFamily = StillTitleFont,
                        color = palette.muted,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                    ),
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(0.dp),
            ) {
                val playInteraction = remember { MutableInteractionSource() }
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .stillSpringPress(playInteraction, pressedScale = 0.88f)
                        .clickable(
                            interactionSource = playInteraction,
                            indication = null,
                            role = Role.Button,
                            onClick = {
                                haptics(StillHaptic.Tap)
                                onTogglePlayback()
                            },
                        )
                        .semantics {
                            contentDescription = if (isPlaying) "Pause" else "Play"
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    AnimatedContent(
                        targetState = isPlaying,
                        transitionSpec = {
                            if (motion) {
                                (fadeIn(StillMotion.effectsFast) + scaleIn(initialScale = 0.82f)) togetherWith
                                    (fadeOut(StillMotion.effectsFast) + scaleOut(targetScale = 0.82f))
                            } else {
                                EnterTransition.None togetherWith ExitTransition.None
                            }
                        },
                        label = "Mini-player play pause",
                    ) { playing ->
                        StillIcon(
                            icon = if (playing) AlphaIcon.Pause else AlphaIcon.Play,
                            tint = palette.ink,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }

                val closeInteraction = remember { MutableInteractionSource() }
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .stillSpringPress(closeInteraction, pressedScale = 0.88f)
                        .clickable(
                            interactionSource = closeInteraction,
                            indication = null,
                            role = Role.Button,
                            onClick = {
                                haptics(StillHaptic.Stop)
                                controller.dismiss(
                                    scope = scope,
                                    motionEnabled = motion,
                                    targetX = cardWidthPx.coerceAtLeast(320f) * 0.9f,
                                    targetY = with(density) { 28.dp.toPx() },
                                    onDismissFinished = onClose,
                                )
                            },
                        )
                        .semantics { contentDescription = "Close mini-player" },
                    contentAlignment = Alignment.Center,
                ) {
                    StillIcon(AlphaIcon.Close, palette.muted, Modifier.size(20.dp))
                }
            }
        }

        MiniPlayerProgressBar(
            positionMs = positionMs,
            bufferedPositionMs = bufferedPositionMs,
            durationMs = durationMs,
            accent = palette.accent,
            trackColor = palette.borderStrong.copy(alpha = 0.45f),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth(),
        )
    }
}
