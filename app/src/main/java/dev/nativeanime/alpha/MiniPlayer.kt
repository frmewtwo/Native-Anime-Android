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
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.ui.layout.onSizeChanged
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
import kotlinx.coroutines.launch

/**
 * Full YouTube-style lifecycle state machine for STILL's coordinated player presentation.
 * There is always exactly one authoritative [PlaybackSession] across all states.
 */
internal enum class PlayerPresentationMode {
    Closed,
    Expanded,
    Minimizing,
    Mini,
    Dragging,
    Expanding,
    Dismissing,
    ;

    val isMiniOrTransitioning: Boolean
        get() = this != Closed && this != Expanded

    val reservesCatalogSpace: Boolean
        get() = this == Mini || this == Minimizing || this == Dismissing || this == Dragging
}

@Immutable
internal data class MiniPlayerGeometrySnapshot(
    val rootWidthPx: Float,
    val rootHeightPx: Float,
    val miniCardBounds: Rect,
    val miniVideoBounds: Rect,
)

/**
 * Pure, JVM-testable transition and gesture physics helpers for the mini-player.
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
     * Returns true when a release during an expanded-to-mini drag should settle to [PlayerPresentationMode.Mini].
     */
    fun shouldSettleToMini(
        progress: Float,
        velocityY: Float,
        progressThreshold: Float = 0.72f,
        velocityThresholdPxPerSec: Float = 950f,
    ): Boolean = when {
        velocityY > velocityThresholdPxPerSec -> true
        velocityY < -velocityThresholdPxPerSec -> false
        else -> progress < progressThreshold
    }

    /**
     * Returns true when a release on the mini-player card should dismiss playback.
     */
    fun shouldDismissMini(
        offsetX: Float,
        offsetY: Float,
        cardWidthPx: Float,
        velocityX: Float,
        velocityY: Float,
        horizontalFractionThreshold: Float = 0.36f,
        downwardThresholdPx: Float = 140f,
        velocityThresholdPxPerSec: Float = 1000f,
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
}

/**
 * Coordinates smooth, interruptible transitions across Expanded, Minimizing, Mini,
 * Dragging, Expanding, Dismissing, and Closed states without duplicating players.
 */
@Stable
internal class MiniPlayerController {
    var mode by mutableStateOf(PlayerPresentationMode.Closed)
        private set

    // 1f = fully expanded player, 0f = docked mini-player.
    val expandProgress = Animatable(1f)
    val dismissOffsetX = Animatable(0f)
    val dismissOffsetY = Animatable(0f)
    val dismissAlpha = Animatable(1f)

    // Measured in root window coordinates by CatalogBody's MiniPlayerSlot placeholder.
    var measuredMiniCardBounds by mutableStateOf<Rect?>(null)
    var measuredMiniVideoBounds by mutableStateOf<Rect?>(null)
    var measuredMiniHeightPx by mutableIntStateOf(0)

    // Monotonic token guarantees rapid/interrupted transitions never invoke stale callbacks.
    private var transitionToken = 0

    fun onSessionOpened(scope: CoroutineScope, motionEnabled: Boolean) {
        val token = ++transitionToken
        mode = PlayerPresentationMode.Expanded
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            dismissOffsetX.snapTo(0f)
            dismissOffsetY.snapTo(0f)
            dismissAlpha.snapTo(1f)
            if (motionEnabled && expandProgress.value < 0.99f) {
                mode = PlayerPresentationMode.Expanding
                expandProgress.animateTo(1f, StillMotion.miniPlayerSpring)
                if (token == transitionToken) mode = PlayerPresentationMode.Expanded
            } else {
                expandProgress.snapTo(1f)
            }
        }
    }

    fun onSessionClosedExternally(scope: CoroutineScope) {
        ++transitionToken
        mode = PlayerPresentationMode.Closed
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            expandProgress.snapTo(1f)
            dismissOffsetX.snapTo(0f)
            dismissOffsetY.snapTo(0f)
            dismissAlpha.snapTo(1f)
        }
    }

    fun minimize(
        scope: CoroutineScope,
        motionEnabled: Boolean,
        initialVelocity: Float = 0f,
        onMinimized: () -> Unit = {},
    ) {
        if (mode == PlayerPresentationMode.Closed || mode == PlayerPresentationMode.Dismissing) return
        val token = ++transitionToken
        mode = PlayerPresentationMode.Minimizing
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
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
                mode = PlayerPresentationMode.Mini
                onMinimized()
            }
        }
    }

    fun expand(
        scope: CoroutineScope,
        motionEnabled: Boolean,
        initialVelocity: Float = 0f,
        onExpanding: () -> Unit = {},
    ) {
        if (mode == PlayerPresentationMode.Closed || mode == PlayerPresentationMode.Dismissing) return
        val token = ++transitionToken
        mode = PlayerPresentationMode.Expanding
        onExpanding()
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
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
                mode = PlayerPresentationMode.Expanded
            }
        }
    }

    fun beginDrag(scope: CoroutineScope) {
        if (mode == PlayerPresentationMode.Closed || mode == PlayerPresentationMode.Dismissing) return
        ++transitionToken
        mode = PlayerPresentationMode.Dragging
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            expandProgress.stop()
            dismissOffsetX.stop()
            dismissOffsetY.stop()
            dismissAlpha.stop()
        }
    }

    fun dragExpandProgressTo(scope: CoroutineScope, progress: Float) {
        if (mode != PlayerPresentationMode.Dragging) return
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            expandProgress.snapTo(progress.coerceIn(0f, 1f))
        }
    }

    fun endExpandDrag(
        scope: CoroutineScope,
        motionEnabled: Boolean,
        velocityY: Float,
        onMinimized: () -> Unit = {},
        onExpanded: () -> Unit = {},
    ) {
        if (mode != PlayerPresentationMode.Dragging) return
        val progress = expandProgress.value
        val normalizedVel = (-velocityY / 1000f).coerceIn(-6f, 6f)
        if (MiniPlayerPhysics.shouldSettleToMini(progress, velocityY)) {
            minimize(scope, motionEnabled, initialVelocity = normalizedVel, onMinimized = onMinimized)
        } else {
            expand(scope, motionEnabled, initialVelocity = normalizedVel, onExpanding = onExpanded)
        }
    }

    fun dragDismissTo(scope: CoroutineScope, dx: Float, dy: Float, cardWidthPx: Float) {
        if (mode != PlayerPresentationMode.Dragging) return
        val safeWidth = cardWidthPx.coerceAtLeast(180f)
        val distanceRatio = maxOf(abs(dx) / safeWidth, dy.coerceAtLeast(0f) / 260f).coerceIn(0f, 1f)
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            dismissOffsetX.snapTo(dx)
            dismissOffsetY.snapTo(dy.coerceAtLeast(0f))
            dismissAlpha.snapTo(1f - distanceRatio * 0.45f)
        }
    }

    fun settleOrDismissMini(
        scope: CoroutineScope,
        motionEnabled: Boolean,
        cardWidthPx: Float,
        velocityX: Float,
        velocityY: Float,
        onDismissFinished: () -> Unit,
    ) {
        if (mode == PlayerPresentationMode.Dismissing || mode == PlayerPresentationMode.Closed) return
        val shouldDismiss = MiniPlayerPhysics.shouldDismissMini(
            offsetX = dismissOffsetX.value,
            offsetY = dismissOffsetY.value,
            cardWidthPx = cardWidthPx,
            velocityX = velocityX,
            velocityY = velocityY,
        )
        if (shouldDismiss) {
            val targetX = when {
                abs(dismissOffsetX.value) > 24f || abs(velocityX) > 350f -> {
                    val dir = if (abs(velocityX) > 200f) {
                        if (velocityX >= 0f) 1f else -1f
                    } else if (dismissOffsetX.value >= 0f) 1f else -1f
                    dir * (cardWidthPx.coerceAtLeast(320f) * 1.15f)
                }
                else -> 0f
            }
            val targetY = if (targetX == 0f) 220f else dismissOffsetY.value
            dismiss(scope, motionEnabled, targetX, targetY, velocityX, velocityY, onDismissFinished)
        } else {
            val token = ++transitionToken
            mode = PlayerPresentationMode.Mini
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                if (motionEnabled) {
                    launch { dismissOffsetX.animateTo(0f, StillMotion.miniPlayerSpring, initialVelocity = velocityX) }
                    launch { dismissOffsetY.animateTo(0f, StillMotion.miniPlayerSpring, initialVelocity = velocityY) }
                    dismissAlpha.animateTo(1f, StillMotion.effectsFast)
                } else {
                    dismissOffsetX.snapTo(0f)
                    dismissOffsetY.snapTo(0f)
                    dismissAlpha.snapTo(1f)
                }
                if (token == transitionToken) mode = PlayerPresentationMode.Mini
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
        if (mode == PlayerPresentationMode.Dismissing || mode == PlayerPresentationMode.Closed) return
        val token = ++transitionToken
        mode = PlayerPresentationMode.Dismissing
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            if (motionEnabled) {
                val tx = if (targetX != 0f) {
                    launch { dismissOffsetX.animateTo(targetX, tween(210), initialVelocity = initialVelocityX) }
                } else null
                val ty = launch { dismissOffsetY.animateTo(targetY, tween(210), initialVelocity = initialVelocityY) }
                dismissAlpha.animateTo(0f, tween(180))
                tx?.join()
                ty.join()
            } else {
                dismissAlpha.snapTo(0f)
            }
            if (token == transitionToken) {
                mode = PlayerPresentationMode.Closed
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
internal val MiniPlayerHorizontalMargin = 12.dp
internal val MiniPlayerVerticalGap = 8.dp
internal val MiniPlayerCornerRadius = 20.dp

/**
 * STILL's YouTube-style floating mini-player card chrome rendered above the navigation capsule.
 * The live video host morphs directly into [videoSlot] using measured root coordinates.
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
    modifier: Modifier = Modifier,
    alpha: Float = 1f,
    videoPlaceholder: @Composable () -> Unit = {},
) {
    val palette = LocalStillPalette.current
    val motion = LocalStillMotionEnabled.current
    val haptics = rememberStillHaptics()
    val scope = rememberCoroutineScope()
    var cardWidthPx by remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
    val shape = RoundedCornerShape(MiniPlayerCornerRadius)

    val swipeModifier = Modifier.pointerInput(motion) {
        val touchSlop = viewConfiguration.touchSlop
        val tracker = VelocityTracker()
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            var dragMode = 0 // 0 = undecided, 1 = dismiss (x/down), 2 = expand (up)
            var totalDx = 0f
            var totalDy = 0f
            while (true) {
                val event = awaitPointerEvent()
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                if (!change.pressed) {
                    if (dragMode == 1) {
                        val vel = tracker.calculateVelocity()
                        controller.settleOrDismissMini(
                            scope = scope,
                            motionEnabled = motion,
                            cardWidthPx = cardWidthPx,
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
                            onExpanded = onExpand,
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
                        controller.beginDrag(scope)
                        tracker.resetTracking()
                        tracker.addPosition(change.uptimeMillis, change.position)
                    } else if (totalDy > touchSlop && abs(totalDy) > abs(totalDx)) {
                        dragMode = 1
                        controller.beginDrag(scope)
                        tracker.resetTracking()
                        tracker.addPosition(change.uptimeMillis, change.position)
                    } else if (totalDy < -touchSlop && abs(totalDy) > abs(totalDx)) {
                        dragMode = 2
                        controller.beginDrag(scope)
                        tracker.resetTracking()
                        tracker.addPosition(change.uptimeMillis, change.position)
                    }
                }
                if (dragMode == 1) {
                    change.consume()
                    tracker.addPosition(change.uptimeMillis, change.position)
                    controller.dragDismissTo(scope, totalDx, totalDy, cardWidthPx)
                } else if (dragMode == 2) {
                    change.consume()
                    tracker.addPosition(change.uptimeMillis, change.position)
                    val progress = MiniPlayerPhysics.computeExpandProgressAfterDrag(0f, totalDy, 480f)
                    controller.dragExpandProgressTo(scope, progress)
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
                this.alpha = alpha * controller.dismissAlpha.value
                translationX = controller.dismissOffsetX.value
                translationY = controller.dismissOffsetY.value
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
                .padding(start = 5.dp, end = 4.dp, top = 5.dp, bottom = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                modifier = Modifier
                    .width(MiniPlayerVideoWidth)
                    .height(MiniPlayerVideoHeight)
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color.Black),
                contentAlignment = Alignment.Center,
            ) {
                videoPlaceholder()
            }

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
                                    targetY = 40f,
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
