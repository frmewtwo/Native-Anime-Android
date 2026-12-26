package dev.nativeanime.alpha

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LoadingIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableLongState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlinx.coroutines.delay

@Immutable
internal data class PlayerEpisodeItem(
    val key: String,
    val title: String,
    val isFixture: Boolean = false,
)

private val PlayerInk = Color(0xFFF2F4F1)
private val PlayerMuted = Color(0xFFD1DBDF)
private val PlayerButtonFill = Color(0xB8101719)
private val PlayerCenterFill = Color(0xB5141C20)
private val PlayerPlayFill = Color(0xFFE1EEF2)
private val PlayerPlayInk = Color(0xFF172B35)
private val PlayerBadgeFill = Color(0xC9182124)
private val PlayerFeedbackFill = Color(0xEE1E292F)
private val PlayerSurface = Color(0xFF2B373B)
private val PlayerDivider = Color(0xFF343B3E)

private enum class PlayerGlyphKind {
    Pause,
    Rewind,
    Forward,
    Captions,
    Audio,
    Previous,
    Next,
    Lock,
    Unlock,
    Fullscreen,
    Check,
}

@Composable
private fun PlayerGlyph(
    kind: PlayerGlyphKind,
    tint: Color,
    modifier: Modifier = Modifier,
    strokeWidth: Float = 1.9f,
) {
    Canvas(modifier) {
        val sx = size.width / 24f
        val sy = size.height / 24f
        val factor = minOf(sx, sy)
        val stroke = Stroke(width = strokeWidth, cap = StrokeCap.Round, join = StrokeJoin.Round)
        scale(factor, factor, pivot = Offset.Zero) {
            when (kind) {
                PlayerGlyphKind.Pause -> {
                    val barStroke = Stroke(width = 3.2f, cap = StrokeCap.Round)
                    drawLine(tint, Offset(8f, 5f), Offset(8f, 19f), strokeWidth = barStroke.width, cap = StrokeCap.Round)
                    drawLine(tint, Offset(16f, 5f), Offset(16f, 19f), strokeWidth = barStroke.width, cap = StrokeCap.Round)
                }

                PlayerGlyphKind.Rewind -> {
                    drawArc(
                        color = tint,
                        startAngle = 186f,
                        sweepAngle = 305f,
                        useCenter = false,
                        topLeft = Offset(3f, 3f),
                        size = Size(18f, 18f),
                        style = stroke,
                    )
                    drawLine(tint, Offset(3f, 4f), Offset(3f, 11f), strokeWidth = strokeWidth, cap = StrokeCap.Round)
                    drawLine(tint, Offset(3f, 11f), Offset(10f, 11f), strokeWidth = strokeWidth, cap = StrokeCap.Round)
                }

                PlayerGlyphKind.Forward -> {
                    drawArc(
                        color = tint,
                        startAngle = 354f,
                        sweepAngle = -305f,
                        useCenter = false,
                        topLeft = Offset(3f, 3f),
                        size = Size(18f, 18f),
                        style = stroke,
                    )
                    drawLine(tint, Offset(21f, 4f), Offset(21f, 11f), strokeWidth = strokeWidth, cap = StrokeCap.Round)
                    drawLine(tint, Offset(21f, 11f), Offset(14f, 11f), strokeWidth = strokeWidth, cap = StrokeCap.Round)
                }

                PlayerGlyphKind.Captions -> {
                    drawRoundRect(
                        color = tint,
                        topLeft = Offset(3f, 5f),
                        size = Size(18f, 14f),
                        cornerRadius = CornerRadius(3f, 3f),
                        style = stroke,
                    )
                    drawArc(
                        color = tint,
                        startAngle = 45f,
                        sweepAngle = 270f,
                        useCenter = false,
                        topLeft = Offset(6.8f, 9.8f),
                        size = Size(4.4f, 4.4f),
                        style = stroke,
                    )
                    drawArc(
                        color = tint,
                        startAngle = 45f,
                        sweepAngle = 270f,
                        useCenter = false,
                        topLeft = Offset(12.8f, 9.8f),
                        size = Size(4.4f, 4.4f),
                        style = stroke,
                    )
                }

                PlayerGlyphKind.Audio -> {
                    val speaker = Path().apply {
                        moveTo(4f, 9f)
                        lineTo(8f, 9f)
                        lineTo(13f, 5f)
                        lineTo(13f, 19f)
                        lineTo(8f, 15f)
                        lineTo(4f, 15f)
                        close()
                    }
                    drawPath(speaker, tint, style = stroke)
                    drawArc(
                        color = tint,
                        startAngle = -45f,
                        sweepAngle = 90f,
                        useCenter = false,
                        topLeft = Offset(9.5f, 8.5f),
                        size = Size(7f, 7f),
                        style = stroke,
                    )
                    drawArc(
                        color = tint,
                        startAngle = -45f,
                        sweepAngle = 90f,
                        useCenter = false,
                        topLeft = Offset(6.5f, 5.5f),
                        size = Size(13f, 13f),
                        style = stroke,
                    )
                }

                PlayerGlyphKind.Next -> {
                    val triangle = Path().apply {
                        moveTo(6f, 5f)
                        lineTo(15.5f, 12f)
                        lineTo(6f, 19f)
                        close()
                    }
                    drawPath(triangle, tint, style = stroke)
                    drawLine(tint, Offset(19f, 5f), Offset(19f, 19f), strokeWidth = strokeWidth, cap = StrokeCap.Round)
                }

                PlayerGlyphKind.Previous -> {
                    val triangle = Path().apply {
                        moveTo(18f, 5f)
                        lineTo(8.5f, 12f)
                        lineTo(18f, 19f)
                        close()
                    }
                    drawPath(triangle, tint, style = stroke)
                    drawLine(tint, Offset(5f, 5f), Offset(5f, 19f), strokeWidth = strokeWidth, cap = StrokeCap.Round)
                }

                PlayerGlyphKind.Lock -> {
                    drawRoundRect(
                        color = tint,
                        topLeft = Offset(5f, 10f),
                        size = Size(14f, 11f),
                        cornerRadius = CornerRadius(2.5f, 2.5f),
                        style = stroke,
                    )
                    drawArc(
                        color = tint,
                        startAngle = 180f,
                        sweepAngle = 180f,
                        useCenter = false,
                        topLeft = Offset(8f, 3f),
                        size = Size(8f, 8f),
                        style = stroke,
                    )
                    drawLine(tint, Offset(8f, 7f), Offset(8f, 10f), strokeWidth = strokeWidth, cap = StrokeCap.Round)
                    drawLine(tint, Offset(16f, 7f), Offset(16f, 10f), strokeWidth = strokeWidth, cap = StrokeCap.Round)
                }

                PlayerGlyphKind.Unlock -> {
                    drawRoundRect(
                        color = tint,
                        topLeft = Offset(5f, 10f),
                        size = Size(14f, 11f),
                        cornerRadius = CornerRadius(2.5f, 2.5f),
                        style = stroke,
                    )
                    drawArc(
                        color = tint,
                        startAngle = 180f,
                        sweepAngle = 165f,
                        useCenter = false,
                        topLeft = Offset(8f, 3f),
                        size = Size(8f, 8f),
                        style = stroke,
                    )
                    drawLine(tint, Offset(8f, 7f), Offset(8f, 10f), strokeWidth = strokeWidth, cap = StrokeCap.Round)
                }

                PlayerGlyphKind.Fullscreen -> {
                    val corners = Path().apply {
                        moveTo(4f, 9f); lineTo(4f, 4f); lineTo(9f, 4f)
                        moveTo(15f, 4f); lineTo(20f, 4f); lineTo(20f, 9f)
                        moveTo(20f, 15f); lineTo(20f, 20f); lineTo(15f, 20f)
                        moveTo(9f, 20f); lineTo(4f, 20f); lineTo(4f, 15f)
                    }
                    drawPath(corners, tint, style = stroke)
                }

                PlayerGlyphKind.Check -> {
                    val check = Path().apply {
                        moveTo(5f, 12.5f)
                        lineTo(9.5f, 17f)
                        lineTo(19f, 7f)
                    }
                    drawPath(check, tint, style = stroke)
                }
            }
        }
    }
}

@kotlin.OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PlayerControlsOverlay(
    transport: PlayerTransport,
    episodes: List<PlayerEpisodeItem>,
    currentIndex: Int,
    timelineKey: Any,
    controlsVisible: Boolean,
    locked: Boolean,
    isFullscreen: Boolean,
    sideGesturesEnabled: Boolean,
    feedbackMessage: String?,
    feedbackNonce: Int,
    onToggleControls: () -> Unit,
    onUserInteraction: () -> Unit,
    onScrubbingChanged: (Boolean) -> Unit,
    onAdjustBrightness: (Float) -> Unit,
    onAdjustVolume: (Float) -> Unit,
    onFeedback: (String) -> Unit,
    onBack: () -> Unit,
    onOpenTracks: (PlayerTrackKind) -> Unit,
    onOpenOptions: () -> Unit,
    onOpenEpisodes: () -> Unit,
    onToggleLock: () -> Unit,
    onToggleFullscreen: () -> Unit,
    onSelectEpisode: (Int) -> Unit,
) {
    val snapshot = transport.snapshot
    val episode = episodes[currentIndex]
    val hasPrevious = currentIndex > 0
    val hasNext = currentIndex < episodes.lastIndex
    var visibleFeedback by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(feedbackMessage, feedbackNonce) {
        if (feedbackMessage == null) {
            visibleFeedback = null
            return@LaunchedEffect
        }
        visibleFeedback = feedbackMessage
        delay(1200L)
        visibleFeedback = null
    }

    val edgeInsetPx = with(LocalDensity.current) { 24.dp.toPx() }
    val touchSlopPx = with(LocalDensity.current) { 12.dp.toPx() }
    val chromeVisible = controlsVisible && !locked

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(locked, sideGesturesEnabled, snapshot.seekable) {
                detectTapGestures(
                    onTap = {
                        if (locked) onFeedback("Player locked") else onToggleControls()
                    },
                    onDoubleTap = { offset ->
                        if (locked) {
                            onFeedback("Player locked")
                            return@detectTapGestures
                        }
                        if (!sideGesturesEnabled || !snapshot.seekable) {
                            onToggleControls()
                            return@detectTapGestures
                        }
                        val width = size.width.toFloat()
                        if (offset.x < edgeInsetPx || offset.x > width - edgeInsetPx) return@detectTapGestures
                        when {
                            offset.x < width * 0.4f -> {
                                onUserInteraction()
                                transport.seekBy(-10_000L)
                                onFeedback("-10s · ${formatPlayerTime(transport.positionMs.longValue)}")
                            }
                            offset.x > width * 0.6f -> {
                                onUserInteraction()
                                transport.seekBy(10_000L)
                                onFeedback("+10s · ${formatPlayerTime(transport.positionMs.longValue)}")
                            }
                            else -> transport.togglePlayPause()
                        }
                    },
                )
            }
            .pointerInput(locked, sideGesturesEnabled) {
                if (locked || !sideGesturesEnabled) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = true)
                    val width = size.width.toFloat()
                    val height = size.height.toFloat().coerceAtLeast(1f)
                    val startX = down.position.x
                    val onLeft = startX in edgeInsetPx..(width * 0.35f)
                    val onRight = startX in (width * 0.65f)..(width - edgeInsetPx)
                    if (!onLeft && !onRight) return@awaitEachGesture
                    var totalDx = 0f
                    var totalDy = 0f
                    var active = false
                    var lastY = down.position.y
                    var accumulatedVolume = 0f
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed) break
                        val dy = lastY - change.position.y
                        val dx = change.position.x - down.position.x
                        totalDx = dx
                        totalDy += dy
                        lastY = change.position.y
                        if (!active) {
                            if (abs(totalDx) > touchSlopPx && abs(totalDx) >= abs(totalDy)) break
                            if (abs(totalDy) > touchSlopPx && abs(totalDy) > abs(totalDx)) {
                                active = true
                            }
                        }
                        if (active) {
                            change.consume()
                            val delta = dy / (height * 0.65f)
                            if (onLeft) {
                                onAdjustBrightness(delta)
                            } else {
                                accumulatedVolume += delta
                                if (abs(accumulatedVolume) >= 0.06f) {
                                    onAdjustVolume(accumulatedVolume)
                                    accumulatedVolume = 0f
                                }
                            }
                        }
                    }
                }
            },
    ) {
        val compact = maxWidth < 560.dp
        val narrow = maxWidth < 360.dp
        val edgePadding: Dp = when {
            narrow -> 10.dp
            compact -> 14.dp
            else -> 22.dp
        }

        if (chromeVisible) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            0f to Color(0xAA000000),
                            0.30f to Color.Transparent,
                            0.60f to Color.Transparent,
                            1f to Color(0xCC000000),
                        ),
                    ),
            )
        }

        Box(
            Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .padding(horizontal = edgePadding, vertical = if (compact) 10.dp else 8.dp),
        ) {
            // Top bar: round back, title, captions, options (hidden when locked or chrome hidden).
            if (chromeVisible) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .align(Alignment.TopCenter),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        RoundIconButton(
                            description = "Back",
                            onClick = onBack,
                        ) {
                            AlphaGlyph(AlphaIcon.Back, PlayerInk, Modifier.size(22.dp))
                        }

                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            BasicText(
                                text = episode.title,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = TextStyle(
                                    color = PlayerInk,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.SemiBold,
                                ),
                            )
                            val subtitle = "Episode ${currentIndex + 1} of ${episodes.size}"
                            BasicText(
                                text = subtitle,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = TextStyle(color = PlayerMuted, fontSize = 12.sp),
                            )
                        }

                        RoundIconButton(
                            description = "Captions",
                            onClick = { onOpenTracks(PlayerTrackKind.Text) },
                        ) {
                            PlayerGlyph(PlayerGlyphKind.Captions, PlayerInk, Modifier.size(22.dp))
                        }

                        RoundIconButton(
                            description = "Options",
                            onClick = onOpenOptions,
                        ) {
                            AlphaGlyph(AlphaIcon.Settings, PlayerInk, Modifier.size(22.dp))
                        }
                    }

                    // Restrict technical/smoke badges strictly to QA fixture episodes.
                    if (episode.isFixture && (snapshot.firstFrameRendered || snapshot.captionReceived)) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            if (snapshot.firstFrameRendered) PlayerStatusBadge("Video ready")
                            if (snapshot.captionReceived) PlayerStatusBadge("Caption received")
                        }
                    }
                }
            }

            // Center state message (loading/ended/error) or rewind / play / forward controls.
            Box(
                Modifier
                    .fillMaxWidth()
                    .align(Alignment.Center),
                contentAlignment = Alignment.Center,
            ) {
                when {
                    snapshot.errorMessage != null -> {
                        Column(
                            modifier = Modifier
                                .background(PlayerBadgeFill, RoundedCornerShape(16.dp))
                                .padding(horizontal = 18.dp, vertical = 14.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            BasicText(
                                text = snapshot.errorMessage,
                                style = TextStyle(color = PlayerInk, fontSize = 14.sp, textAlign = TextAlign.Center),
                            )
                            SheetPillButton(text = "Retry", selected = true) { transport.retry() }
                        }
                    }

                    chromeVisible -> {
                        val playInteraction = remember { MutableInteractionSource() }
                        val motion = LocalStillMotionEnabled.current
                        val playCorner by animateDpAsState(
                            targetValue = if (snapshot.isPlaying) 22.dp else 36.dp,
                            animationSpec = if (motion) StillMotion.dpSpatial else tween(0),
                            label = "Play pause corner morph",
                        )
                        val isBuffering = snapshot.state == PlayerPlaybackState.Buffering
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            if (!snapshot.firstFrameRendered) {
                                val message = if (snapshot.state == PlayerPlaybackState.Ended) {
                                    "Episode ended"
                                } else {
                                    "Loading video…"
                                }
                                PlayerStatusBadge(message)
                            }

                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(if (compact) 28.dp else 64.dp),
                            ) {
                                SeekStepButton(
                                    label = "Back 10s",
                                    glyph = PlayerGlyphKind.Rewind,
                                    enabled = snapshot.seekable,
                                    onClick = {
                                        if (snapshot.seekable) {
                                            onUserInteraction()
                                            transport.seekBy(-10_000L)
                                            onFeedback("-10s · ${formatPlayerTime(transport.positionMs.longValue)}")
                                        }
                                    },
                                )

                                Box(
                                    modifier = Modifier
                                        .size(72.dp)
                                        .stillSpringPress(playInteraction, pressedScale = 0.90f)
                                        .clip(RoundedCornerShape(playCorner))
                                        .background(StillColors.accent)
                                        .clickable(
                                            interactionSource = playInteraction,
                                            indication = null,
                                            role = Role.Button,
                                        ) {
                                            onUserInteraction()
                                            transport.togglePlayPause()
                                        }
                                        .semantics {
                                            contentDescription = if (snapshot.isPlaying) "Pause" else "Play"
                                        },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    when {
                                        isBuffering && snapshot.firstFrameRendered -> {
                                            @OptIn(ExperimentalMaterial3ExpressiveApi::class)
                                            LoadingIndicator(
                                                modifier = Modifier.size(32.dp),
                                                color = StillColors.onAccent,
                                            )
                                        }
                                        snapshot.isPlaying -> {
                                            PlayerGlyph(PlayerGlyphKind.Pause, StillColors.onAccent, Modifier.size(28.dp))
                                        }
                                        else -> {
                                            AlphaGlyph(AlphaIcon.Play, StillColors.onAccent, Modifier.size(28.dp))
                                        }
                                    }
                                }

                                SeekStepButton(
                                    label = "Ahead 10s",
                                    glyph = PlayerGlyphKind.Forward,
                                    enabled = snapshot.seekable,
                                    onClick = {
                                        if (snapshot.seekable) {
                                            onUserInteraction()
                                            transport.seekBy(10_000L)
                                            onFeedback("+10s · ${formatPlayerTime(transport.positionMs.longValue)}")
                                        }
                                    },
                                )
                            }
                        }
                    }

                    !snapshot.firstFrameRendered && !locked -> {
                        val message = if (snapshot.state == PlayerPlaybackState.Ended) {
                            "Episode ended"
                        } else {
                            "Loading video…"
                        }
                        PlayerStatusBadge(message)
                    }
                }
            }

            // Ephemeral feedback pill positioned cleanly between center and bottom controls.
            val activeFeedback = visibleFeedback
            if (activeFeedback != null) {
                Box(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = if (locked) 68.dp else 128.dp)
                        .background(PlayerFeedbackFill, RoundedCornerShape(20.dp))
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                ) {
                    BasicText(
                        text = activeFeedback,
                        style = TextStyle(color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Medium),
                    )
                }
            }

            // Bottom timeline + tools row (or lock-only button when locked).
            if (locked) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .align(Alignment.BottomStart),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ToolButton(
                        label = "Unlock",
                        description = "Unlock player",
                        compact = !compact,
                        onClick = {
                            onToggleLock()
                            onFeedback("Unlocked")
                        },
                        icon = { PlayerGlyph(PlayerGlyphKind.Unlock, alphaAccent, Modifier.size(20.dp)) },
                    )
                }
            } else if (controlsVisible) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .align(Alignment.BottomCenter),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    key(timelineKey) {
                        PlayerTimeline(
                            positionMs = transport.positionMs,
                            bufferedPositionMs = transport.bufferedPositionMs,
                            durationMs = snapshot.durationMs,
                            seekable = snapshot.seekable,
                            isPlaying = snapshot.isPlaying && snapshot.state == PlayerPlaybackState.Ready,
                            onScrubbingChanged = onScrubbingChanged,
                            onSeek = { target ->
                                onUserInteraction()
                                transport.seekTo(target)
                                onFeedback("Seek to ${formatPlayerTime(target)}")
                            },
                        )
                    }

                    val onPreviousClick: () -> Unit = {
                        if (hasPrevious) {
                            onSelectEpisode(currentIndex - 1)
                        } else {
                            onFeedback("No adjacent episode")
                        }
                    }
                    val onNextClick: () -> Unit = {
                        if (hasNext) {
                            onSelectEpisode(currentIndex + 1)
                        } else {
                            onFeedback("No adjacent episode")
                        }
                    }

                    if (compact) {
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CompactToolButton(
                                label = "Lock",
                                description = "Lock player",
                                modifier = Modifier.weight(1f),
                                onClick = {
                                    onToggleLock()
                                    onFeedback("Player locked")
                                },
                                icon = { PlayerGlyph(PlayerGlyphKind.Lock, PlayerInk, Modifier.size(18.dp)) },
                            )
                            CompactToolButton(
                                label = formatPlaybackSpeed(snapshot.speed),
                                description = "Playback speed",
                                modifier = Modifier.weight(1f),
                                onClick = onOpenOptions,
                            )
                            CompactToolButton(
                                label = "Previous",
                                enabled = hasPrevious,
                                modifier = Modifier.weight(1f),
                                onClick = onPreviousClick,
                                icon = { PlayerGlyph(PlayerGlyphKind.Previous, PlayerInk, Modifier.size(18.dp)) },
                            )
                            CompactToolButton(
                                label = "Next",
                                enabled = hasNext,
                                modifier = Modifier.weight(1f),
                                onClick = onNextClick,
                                icon = { PlayerGlyph(PlayerGlyphKind.Next, PlayerInk, Modifier.size(18.dp)) },
                            )
                            CompactToolButton(
                                label = "Audio",
                                modifier = Modifier.weight(1f),
                                onClick = { onOpenTracks(PlayerTrackKind.Audio) },
                                icon = { PlayerGlyph(PlayerGlyphKind.Audio, PlayerInk, Modifier.size(18.dp)) },
                            )
                            CompactToolButton(
                                label = "Episodes",
                                modifier = Modifier.weight(1f),
                                onClick = onOpenEpisodes,
                                icon = { AlphaGlyph(AlphaIcon.List, PlayerInk, Modifier.size(18.dp)) },
                            )
                            CompactToolButton(
                                label = if (isFullscreen) "Exit" else "Full",
                                description = if (isFullscreen) "Exit fullscreen" else "Fullscreen",
                                modifier = Modifier.weight(1f),
                                onClick = onToggleFullscreen,
                                icon = { PlayerGlyph(PlayerGlyphKind.Fullscreen, PlayerInk, Modifier.size(18.dp)) },
                            )
                        }
                    } else {
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            ToolButton(
                                label = "Lock",
                                description = "Lock player",
                                compact = false,
                                onClick = {
                                    onToggleLock()
                                    onFeedback("Player locked")
                                },
                                icon = { PlayerGlyph(PlayerGlyphKind.Lock, PlayerInk, Modifier.size(20.dp)) },
                            )
                            ToolButton(
                                label = formatPlaybackSpeed(snapshot.speed),
                                description = "Playback speed",
                                compact = false,
                                onClick = onOpenOptions,
                            )
                            ToolButton(
                                label = "Previous",
                                enabled = hasPrevious,
                                compact = false,
                                onClick = onPreviousClick,
                                icon = { PlayerGlyph(PlayerGlyphKind.Previous, PlayerInk, Modifier.size(20.dp)) },
                            )
                            ToolButton(
                                label = "Next",
                                enabled = hasNext,
                                compact = false,
                                onClick = onNextClick,
                                icon = { PlayerGlyph(PlayerGlyphKind.Next, PlayerInk, Modifier.size(20.dp)) },
                            )
                            Spacer(Modifier.weight(1f))
                            ToolButton(
                                label = "Audio",
                                compact = false,
                                onClick = { onOpenTracks(PlayerTrackKind.Audio) },
                                icon = { PlayerGlyph(PlayerGlyphKind.Audio, PlayerInk, Modifier.size(20.dp)) },
                            )
                            ToolButton(
                                label = "Episodes",
                                compact = false,
                                onClick = onOpenEpisodes,
                                icon = { AlphaGlyph(AlphaIcon.List, PlayerInk, Modifier.size(20.dp)) },
                            )
                            ToolButton(
                                label = if (isFullscreen) "Exit" else "Fullscreen",
                                description = if (isFullscreen) "Exit fullscreen" else "Fullscreen",
                                compact = false,
                                onClick = onToggleFullscreen,
                                icon = { PlayerGlyph(PlayerGlyphKind.Fullscreen, PlayerInk, Modifier.size(20.dp)) },
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Isolated leaf composable for 4 Hz position & buffer updates with a single-geometry
 * expressive wavy played-progress track. Reading [positionMs] or [bufferedPositionMs]
 * never recomposes the player overlay or video surface.
 */
@Composable
private fun PlayerTimeline(
    positionMs: MutableLongState,
    bufferedPositionMs: MutableLongState,
    durationMs: Long,
    seekable: Boolean,
    isPlaying: Boolean,
    onScrubbingChanged: (Boolean) -> Unit,
    onSeek: (Long) -> Unit,
) {
    val motion = LocalStillMotionEnabled.current
    var scrubbing by remember { mutableStateOf<Float?>(null) }
    var showRemaining by remember { mutableStateOf(false) }
    var trackWidthPx by remember { mutableIntStateOf(1) }
    val enabled = seekable && durationMs > 0L
    val range = maxOf(1L, durationMs).toFloat()
    val displayed = (scrubbing ?: positionMs.longValue.toFloat()).coerceIn(0f, range)
    val playedFraction = if (durationMs > 0L) (displayed / range).coerceIn(0f, 1f) else 0f
    val bufferedFraction = if (durationMs > 0L) (bufferedPositionMs.longValue.toFloat() / range).coerceIn(0f, 1f) else 0f
    val animateWave = isPlaying && motion && scrubbing == null && enabled

    val phase = if (animateWave) {
        val transition = rememberInfiniteTransition(label = "Timeline wave")
        transition.animateFloat(
            initialValue = 0f,
            targetValue = (2.0 * PI).toFloat(),
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1500, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "Timeline wave phase",
        ).value
    } else {
        0f
    }
    val waveAmpFactor by animateFloatAsState(
        targetValue = if (animateWave) 1f else 0f,
        animationSpec = if (motion) tween(260) else tween(0),
        label = "Timeline wave amplitude",
    )
    val thumbWidth by animateDpAsState(
        targetValue = if (scrubbing != null) 6.dp else 4.dp,
        animationSpec = if (motion) StillMotion.dpSpatial else tween(0),
        label = "Timeline thumb width",
    )
    val thumbHeight by animateDpAsState(
        targetValue = if (scrubbing != null) 22.dp else 16.dp,
        animationSpec = if (motion) StillMotion.dpSpatial else tween(0),
        label = "Timeline thumb height",
    )

    val wavePath = remember { Path() }
    val remainingText = if (showRemaining && durationMs > 0L) {
        "-" + formatPlayerTime((durationMs - displayed.toLong()).coerceAtLeast(0L))
    } else if (durationMs > 0L) {
        formatPlayerTime(durationMs)
    } else {
        "--:--"
    }

    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(11.dp),
    ) {
        BasicText(
            text = formatPlayerTime(displayed.toLong()),
            modifier = Modifier.clearAndSetSemantics {
                contentDescription = "Playback position " + formatPlayerTime(displayed.toLong())
            },
            style = TextStyle(
                color = PlayerInk,
                fontSize = 12.sp,
                fontWeight = if (scrubbing != null) FontWeight.SemiBold else FontWeight.Medium,
                fontFeatureSettings = "tnum",
            ),
        )
        Box(
            modifier = Modifier
                .weight(1f)
                .height(34.dp)
                .onSizeChanged { trackWidthPx = it.width.coerceAtLeast(1) }
                .semantics {
                    progressBarRangeInfo = ProgressBarRangeInfo(playedFraction, 0f..1f)
                    if (enabled) {
                        setProgress { target ->
                            onSeek((target.coerceIn(0f, 1f) * durationMs).toLong())
                            true
                        }
                    }
                }
                .pointerInput(enabled, durationMs, trackWidthPx) {
                    if (!enabled) return@pointerInput
                    detectTapGestures { offset ->
                        val fraction = (offset.x / trackWidthPx.toFloat()).coerceIn(0f, 1f)
                        onSeek((fraction * durationMs).toLong())
                    }
                }
                .pointerInput(enabled, durationMs, trackWidthPx) {
                    if (!enabled) return@pointerInput
                    detectHorizontalDragGestures(
                        onDragStart = { offset ->
                            onScrubbingChanged(true)
                            val fraction = (offset.x / trackWidthPx.toFloat()).coerceIn(0f, 1f)
                            scrubbing = fraction * range
                        },
                        onDragCancel = {
                            scrubbing = null
                            onScrubbingChanged(false)
                        },
                        onDragEnd = {
                            scrubbing?.let { onSeek(it.toLong()) }
                            scrubbing = null
                            onScrubbingChanged(false)
                        },
                        onHorizontalDrag = { change, _ ->
                            change.consume()
                            val fraction = (change.position.x / trackWidthPx.toFloat()).coerceIn(0f, 1f)
                            scrubbing = fraction * range
                        },
                    )
                },
            contentAlignment = Alignment.Center,
        ) {
            Canvas(Modifier.fillMaxWidth().height(28.dp)) {
                val trackH = 4.dp.toPx()
                val cy = size.height / 2f
                val corner = CornerRadius(trackH / 2f, trackH / 2f)
                val w = size.width
                val thumbX = (w * playedFraction).coerceIn(0f, w)
                val gap = if (enabled) 5.dp.toPx() else 0f

                // Unplayed base track
                val inactiveColor = if (enabled) Color(0x47EDF1F1) else Color(0x2EAEB8BB)
                val inactiveStart = (thumbX + gap).coerceAtMost(w)
                if (w - inactiveStart > 0f) {
                    drawRoundRect(
                        color = inactiveColor,
                        topLeft = Offset(inactiveStart, cy - trackH / 2f),
                        size = Size(w - inactiveStart, trackH),
                        cornerRadius = corner,
                    )
                }

                // Buffered track aligned to exact same centerline
                val bufferedX = (w * bufferedFraction).coerceIn(0f, w)
                if (bufferedX > inactiveStart) {
                    drawRoundRect(
                        color = Color(0x6ED1E6E2),
                        topLeft = Offset(inactiveStart, cy - trackH / 2f),
                        size = Size(bufferedX - inactiveStart, trackH),
                        cornerRadius = corner,
                    )
                }

                // Played wavy track (smoothly flattens when paused / scrubbing / reduced motion)
                val playedEnd = (thumbX - gap).coerceAtLeast(0f)
                if (playedEnd > 0f) {
                    val activeColor = if (enabled) StillColors.accent else Color(0x66AEB8BB)
                    val amp = 2.6.dp.toPx() * waveAmpFactor
                    if (amp < 0.25f) {
                        drawRoundRect(
                            color = activeColor,
                            topLeft = Offset(0f, cy - trackH / 2f),
                            size = Size(playedEnd, trackH),
                            cornerRadius = corner,
                        )
                    } else {
                        wavePath.reset()
                        val wavelength = 24.dp.toPx()
                        val step = 3.dp.toPx()
                        var x = 0f
                        while (x <= playedEnd) {
                            val taper = ((playedEnd - x) / 10.dp.toPx()).coerceIn(0f, 1f)
                            val y = cy + sin((x / wavelength) * (2.0 * PI) - phase).toFloat() * amp * taper
                            if (x == 0f) wavePath.moveTo(x, y) else wavePath.lineTo(x, y)
                            x += step
                        }
                        wavePath.lineTo(playedEnd, cy)
                        drawPath(
                            path = wavePath,
                            color = activeColor,
                            style = Stroke(width = trackH, cap = StrokeCap.Round, join = StrokeJoin.Round),
                        )
                    }
                }

                // Expressive vertical pill thumb
                val tw = thumbWidth.toPx()
                val th = thumbHeight.toPx()
                drawRoundRect(
                    color = if (enabled) StillColors.accent else Color(0x88AEB8BB),
                    topLeft = Offset((thumbX - tw / 2f).coerceIn(0f, (w - tw).coerceAtLeast(0f)), cy - th / 2f),
                    size = Size(tw, th),
                    cornerRadius = CornerRadius(tw / 2f, tw / 2f),
                )
            }
        }
        BasicText(
            text = remainingText,
            modifier = Modifier
                .clip(RoundedCornerShape(6.dp))
                .clickable(enabled = durationMs > 0L) { showRemaining = !showRemaining }
                .padding(horizontal = 2.dp, vertical = 2.dp),
            style = TextStyle(
                color = PlayerMuted,
                fontSize = 12.sp,
                fontFeatureSettings = "tnum",
            ),
        )
    }
}

@Composable
private fun RoundIconButton(
    description: String,
    onClick: () -> Unit,
    content: @Composable () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    Box(
        modifier = Modifier
            .size(48.dp)
            .stillSpringPress(interaction, pressedScale = 0.90f)
            .clip(CircleShape)
            .background(PlayerButtonFill)
            .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        content()
    }
}

@Composable
private fun SeekStepButton(
    label: String,
    glyph: PlayerGlyphKind,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    Column(
        modifier = Modifier
            .alpha(if (enabled) 1f else 0.42f)
            .stillSpringPress(interaction, pressedScale = 0.90f)
            .clip(RoundedCornerShape(16.dp))
            .clickable(interactionSource = interaction, indication = null, role = Role.Button, enabled = enabled, onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box(
            modifier = Modifier
                .size(52.dp)
                .clip(CircleShape)
                .background(PlayerCenterFill),
            contentAlignment = Alignment.Center,
        ) {
            PlayerGlyph(glyph, PlayerInk, Modifier.size(26.dp))
            BasicText(
                text = "10",
                modifier = Modifier.clearAndSetSemantics {}.padding(top = 2.dp),
                style = TextStyle(
                    color = PlayerInk,
                    fontSize = 9.sp,
                    fontWeight = FontWeight.SemiBold,
                ),
            )
        }
        BasicText(
            text = label,
            maxLines = 1,
            softWrap = false,
            style = TextStyle(
                color = PlayerInk,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
            ),
        )
    }
}

@Composable
private fun CompactToolButton(
    label: String,
    modifier: Modifier = Modifier,
    description: String? = null,
    enabled: Boolean = true,
    onClick: () -> Unit,
    icon: (@Composable () -> Unit)? = null,
) {
    val interaction = remember { MutableInteractionSource() }
    Column(
        modifier = modifier
            .heightIn(min = 48.dp)
            .alpha(if (enabled) 1f else 0.42f)
            .stillSpringPress(interaction, pressedScale = 0.92f)
            .clip(RoundedCornerShape(12.dp))
            .clickable(interactionSource = interaction, indication = null, role = Role.Button, enabled = enabled, onClick = onClick)
            .then(
                if (description != null) Modifier.semantics { contentDescription = description }
                else Modifier,
            )
            .padding(horizontal = 2.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
    ) {
        icon?.invoke()
        BasicText(
            text = label,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            style = TextStyle(
                color = PlayerInk,
                fontSize = if (icon == null) 13.sp else 10.sp,
                fontWeight = if (icon == null) FontWeight.SemiBold else FontWeight.Medium,
                textAlign = TextAlign.Center,
            ),
        )
    }
}

@Composable
private fun ToolButton(
    label: String,
    compact: Boolean,
    description: String? = null,
    enabled: Boolean = true,
    onClick: () -> Unit,
    icon: (@Composable () -> Unit)? = null,
) {
    val interaction = remember { MutableInteractionSource() }
    Row(
        modifier = Modifier
            .widthIn(min = 48.dp)
            .heightIn(min = 48.dp)
            .alpha(if (enabled) 1f else 0.42f)
            .stillSpringPress(interaction, pressedScale = 0.94f)
            .clip(RoundedCornerShape(14.dp))
            .clickable(interactionSource = interaction, indication = null, role = Role.Button, enabled = enabled, onClick = onClick)
            .then(
                if (description != null) Modifier.semantics { contentDescription = description }
                else Modifier,
            )
            .padding(horizontal = if (compact) 6.dp else 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
    ) {
        icon?.invoke()
        BasicText(
            text = label,
            maxLines = 1,
            softWrap = false,
            style = TextStyle(
                color = PlayerInk,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
            ),
        )
    }
}

@Composable
private fun PlayerStatusBadge(text: String) {
    Box(
        Modifier
            .background(PlayerBadgeFill, RoundedCornerShape(7.dp))
            .padding(horizontal = 9.dp, vertical = 5.dp),
    ) {
        BasicText(
            text = text,
            style = TextStyle(color = Color(0xFFD8E4E7), fontSize = 11.sp),
        )
    }
}

@Composable
private fun SheetHeader(title: String, onDismiss: () -> Unit) {
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        BasicText(
            text = title,
            modifier = Modifier.weight(1f),
            style = TextStyle(color = PlayerInk, fontSize = 22.sp, fontWeight = FontWeight.SemiBold),
        )
        RoundIconButton(description = "Close", onClick = onDismiss) {
            AlphaGlyph(AlphaIcon.Close, PlayerInk, Modifier.size(20.dp))
        }
    }
}

@Composable
private fun SheetPillButton(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val background = if (selected) alphaAccent else PlayerSurface
    val tint = if (selected) alphaOnAccent else PlayerInk
    Box(
        modifier = Modifier
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(background)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { this.selected = selected }
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) {
        BasicText(
            text = text,
            style = TextStyle(color = tint, fontSize = 14.sp, fontWeight = FontWeight.SemiBold),
        )
    }
}

@kotlin.OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PlayerOptionsSheet(
    speed: Float,
    fitMode: PlayerFitMode,
    onSelectSpeed: (Float) -> Unit,
    onSelectFit: (PlayerFitMode) -> Unit,
    onDismiss: () -> Unit,
) {
    AlphaSheet(onDismiss = onDismiss, blur = false) {
        SheetHeader("Playback options", onDismiss)
        Column(
            Modifier
                .fillMaxWidth()
                .heightIn(max = 360.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            BasicText(
                text = "Speed",
                style = TextStyle(color = PlayerMuted, fontSize = 13.sp, fontWeight = FontWeight.SemiBold),
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                PLAYBACK_SPEEDS.forEach { rate ->
                    SheetPillButton(
                        text = formatPlaybackSpeed(rate),
                        selected = speed == rate,
                        onClick = { onSelectSpeed(rate) },
                    )
                }
            }

            BasicText(
                text = "Screen fit",
                style = TextStyle(color = PlayerMuted, fontSize = 13.sp, fontWeight = FontWeight.SemiBold),
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                PlayerFitMode.entries.forEach { mode ->
                    SheetPillButton(
                        text = mode.label,
                        selected = fitMode == mode,
                        onClick = { onSelectFit(mode) },
                    )
                }
            }
        }
    }
}

@Composable
internal fun PlayerTracksSheet(
    activeKind: PlayerTrackKind,
    snapshot: PlayerPlaybackSnapshot,
    onSelectKind: (PlayerTrackKind) -> Unit,
    onSelectTrack: (PlayerTrackOption) -> Unit,
    onDisableText: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlphaSheet(onDismiss = onDismiss, blur = false) {
        SheetHeader("Audio and subtitles", onDismiss)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PlayerTrackKind.entries.forEach { kind ->
                SheetPillButton(
                    text = kind.label,
                    selected = activeKind == kind,
                    onClick = { onSelectKind(kind) },
                )
            }
        }
        Column(
            Modifier
                .fillMaxWidth()
                .heightIn(max = 320.dp)
                .verticalScroll(rememberScrollState()),
        ) {
            when (activeKind) {
                PlayerTrackKind.Text -> {
                    TrackOptionRow(
                        label = "Off",
                        detail = "Hide subtitles",
                        selected = snapshot.textDisabled,
                        onClick = onDisableText,
                    )
                    if (snapshot.textTracks.isEmpty()) {
                        BasicText(
                            text = "No subtitle tracks available.",
                            modifier = Modifier.padding(vertical = 12.dp),
                            style = TextStyle(color = PlayerMuted, fontSize = 14.sp),
                        )
                    } else {
                        snapshot.textTracks.forEach { option ->
                            TrackOptionRow(
                                label = option.label,
                                detail = option.language?.takeIf { !it.equals(option.label, ignoreCase = true) },
                                selected = option.selected,
                                onClick = { onSelectTrack(option) },
                            )
                        }
                    }
                }

                PlayerTrackKind.Audio -> {
                    if (snapshot.audioTracks.isEmpty()) {
                        BasicText(
                            text = "No audio tracks available.",
                            modifier = Modifier.padding(vertical = 12.dp),
                            style = TextStyle(color = PlayerMuted, fontSize = 14.sp),
                        )
                    } else {
                        snapshot.audioTracks.forEach { option ->
                            TrackOptionRow(
                                label = option.label,
                                detail = option.language?.takeIf { !it.equals(option.label, ignoreCase = true) },
                                selected = option.selected,
                                onClick = { onSelectTrack(option) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TrackOptionRow(
    label: String,
    detail: String?,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
                .clickable(role = Role.Button, onClick = onClick)
                .semantics { this.selected = selected }
                .padding(vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                BasicText(
                    text = label,
                    style = TextStyle(
                        color = if (selected) alphaAccent else PlayerInk,
                        fontSize = 15.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    ),
                )
                if (detail != null) {
                    BasicText(
                        text = detail,
                        style = TextStyle(color = PlayerMuted, fontSize = 12.sp),
                    )
                }
            }
            if (selected) {
                PlayerGlyph(PlayerGlyphKind.Check, alphaAccent, Modifier.size(20.dp))
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(PlayerDivider))
    }
}

@Composable
internal fun PlayerEpisodesSheet(
    episodes: List<PlayerEpisodeItem>,
    currentIndex: Int,
    onSelectEpisode: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val ranges = remember(episodes.size) { buildEpisodeRanges(episodes.size) }
    var selectedRange by remember(episodes.size, currentIndex) {
        mutableIntStateOf((currentIndex / EPISODE_RANGE_SIZE).coerceIn(0, (ranges.size - 1).coerceAtLeast(0)))
    }
    val visibleIndices = remember(episodes.size, ranges, selectedRange) {
        if (ranges.isNotEmpty()) {
            val safe = ranges[selectedRange.coerceIn(0, ranges.lastIndex)]
            (safe.first - 1) until safe.last
        } else {
            episodes.indices
        }
    }
    AlphaSheet(onDismiss = onDismiss, blur = false) {
        SheetHeader("Episodes", onDismiss)
        if (ranges.isNotEmpty()) {
            EpisodeRangeSelector(
                ranges = ranges,
                selectedIndex = selectedRange.coerceIn(0, ranges.lastIndex),
                onSelect = { selectedRange = it },
            )
        }
        Column(
            Modifier
                .fillMaxWidth()
                .heightIn(max = 380.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            for (idx in visibleIndices) {
                val item = episodes.getOrNull(idx) ?: continue
                EpisodeBrowserRow(
                    item = BrowserEpisodeItem(
                        key = item.key,
                        number = idx + 1,
                        title = item.title,
                        isCurrent = idx == currentIndex,
                        isFixture = item.isFixture,
                    ),
                    onClick = { onSelectEpisode(idx) },
                )
            }
        }
    }
}
