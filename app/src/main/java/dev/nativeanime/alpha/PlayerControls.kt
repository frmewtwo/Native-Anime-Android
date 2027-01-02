package dev.nativeanime.alpha

import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.material3.MaterialTheme
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LoadingIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableLongState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.onVisibilityChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.delay

// High-contrast video scrim tokens kept legible over bright or dark video frames.
private val PlayerInk = Color(0xFFF2F4F1)
private val PlayerMuted = Color(0xFFD1DBDF)
private val PlayerButtonFill = Color(0xB80F1619)
private val PlayerCenterFill = Color(0xB8121A1E)
private val PlayerBadgeFill = Color(0xCC161F23)
private val PlayerFeedbackFill = Color(0xEE1A2429)

private enum class PlayerSheetRoute {
    Options,
    Tracks,
    Quality,
    Engine,
    Episodes,
    SubtitleStyle,
    Speed,
    Fit,
}

internal data class SymmetricalHudInsets(
    val horizontalDp: Dp,
    val topDp: Dp,
    val bottomDp: Dp,
)

/**
 * Computes symmetrical horizontal safe-area margins for landscape player chrome so header,
 * timeline, bottom docks, and central transport cluster share the exact same centerline
 * even on devices with an asymmetric camera cutout.
 */
internal fun computeSymmetricalLandscapeHudInsets(
    leftInsetDp: Dp,
    rightInsetDp: Dp,
    topInsetDp: Dp,
    bottomInsetDp: Dp,
    baseEdgePaddingDp: Dp,
): SymmetricalHudInsets = SymmetricalHudInsets(
    horizontalDp = maxOf(leftInsetDp.coerceAtLeast(0.dp), rightInsetDp.coerceAtLeast(0.dp)) + baseEdgePaddingDp.coerceAtLeast(0.dp),
    topDp = topInsetDp.coerceAtLeast(0.dp),
    bottomDp = bottomInsetDp.coerceAtLeast(0.dp),
)

internal data class LandscapeViewportGeometry(
    val windowWidthDp: Dp,
    val windowHeightDp: Dp,
    val videoViewportWidthDp: Dp,
    val videoViewportHeightDp: Dp,
    val sidePanelWidthDp: Dp,
    val rawLeftInsetDp: Dp,
    val rawRightInsetDp: Dp,
    val topInsetDp: Dp,
    val bottomInsetDp: Dp,
    val hudStartPaddingDp: Dp,
    val hudEndPaddingDp: Dp,
    val hudWidthDp: Dp,
    val videoCenterXDp: Dp,
    val hudCenterXDp: Dp,
    val hasSidePanel: Boolean,
)

/**
 * Single authoritative coordinate model for landscape player layout.
 * - Fullscreen without a side panel uses symmetrical horizontal margins (`max(left, right) + baseEdgePadding`)
 *   so video viewport, transport cluster, loading indicator, header, timeline, and bottom docks share the
 *   exact same horizontal centerline regardless of which side holds the display cutout.
 * - When a side panel (such as Subtitle Studio) is open, geometry is recalculated for the usable video
 *   viewport rather than the combined video-plus-panel width.
 */
internal fun computeLandscapeViewportGeometry(
    windowWidthDp: Dp,
    windowHeightDp: Dp,
    leftInsetDp: Dp,
    rightInsetDp: Dp,
    topInsetDp: Dp,
    bottomInsetDp: Dp,
    baseEdgePaddingDp: Dp,
    sidePanelWidthDp: Dp = 0.dp,
): LandscapeViewportGeometry {
    val safeW = windowWidthDp.coerceAtLeast(1.dp)
    val safeH = windowHeightDp.coerceAtLeast(1.dp)
    val safeLeft = leftInsetDp.coerceAtLeast(0.dp)
    val safeRight = rightInsetDp.coerceAtLeast(0.dp)
    val safeTop = topInsetDp.coerceAtLeast(0.dp)
    val safeBottom = bottomInsetDp.coerceAtLeast(0.dp)
    val base = baseEdgePaddingDp.coerceAtLeast(0.dp)
    val panelW = sidePanelWidthDp.coerceAtLeast(0.dp).coerceAtMost((safeW - 1.dp).coerceAtLeast(0.dp))
    val hasPanel = panelW > 0.dp
    val videoW = if (hasPanel) (safeW - panelW).coerceAtLeast(1.dp) else safeW

    val hudStart: Dp
    val hudEnd: Dp
    if (hasPanel) {
        // Side panel covers the right edge, so only clear the left cutout/bar inset.
        hudStart = safeLeft + base
        hudEnd = base
    } else {
        val symmetrical = computeSymmetricalLandscapeHudInsets(
            leftInsetDp = safeLeft,
            rightInsetDp = safeRight,
            topInsetDp = safeTop,
            bottomInsetDp = safeBottom,
            baseEdgePaddingDp = base,
        )
        hudStart = symmetrical.horizontalDp
        hudEnd = symmetrical.horizontalDp
    }
    val hudW = (videoW - hudStart - hudEnd).coerceAtLeast(1.dp)
    val videoCenterX = videoW / 2f
    val hudCenterX = hudStart + hudW / 2f
    return LandscapeViewportGeometry(
        windowWidthDp = safeW,
        windowHeightDp = safeH,
        videoViewportWidthDp = videoW,
        videoViewportHeightDp = safeH,
        sidePanelWidthDp = panelW,
        rawLeftInsetDp = safeLeft,
        rawRightInsetDp = safeRight,
        topInsetDp = safeTop,
        bottomInsetDp = safeBottom,
        hudStartPaddingDp = hudStart,
        hudEndPaddingDp = hudEnd,
        hudWidthDp = hudW,
        videoCenterXDp = videoCenterX,
        hudCenterXDp = hudCenterX,
        hasSidePanel = hasPanel,
    )
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun PlayerControlsOverlay(
    transport: PlayerTransport,
    animeTitle: String,
    animeId: Long?,
    episodes: List<BrowserEpisodeItem>,
    currentIndex: Int,
    timelineKey: Any,
    controlsVisible: Boolean,
    locked: Boolean,
    isFullscreen: Boolean,
    fitMode: PlayerFitMode,
    seekIntervalSeconds: Int,
    doubleTapSeekEnabled: Boolean,
    brightnessGestureEnabled: Boolean,
    volumeGestureEnabled: Boolean,
    enginePreference: PlayerEnginePreference,
    mpvAvailable: Boolean,
    blur: Boolean,
    feedbackMessage: String?,
    feedbackNonce: Int,
    onToggleControls: () -> Unit,
    onUserInteraction: () -> Unit,
    onScrubbingChanged: (Boolean) -> Unit,
    onAdjustBrightness: (Float) -> Float,
    onAdjustVolume: (Float) -> Float,
    onFeedback: (String) -> Unit,
    onBack: () -> Unit,
    onSetFitMode: (PlayerFitMode) -> Unit,
    onSwitchEngine: (PlayerEngineKind) -> Unit,
    onToggleLock: () -> Unit,
    onToggleFullscreen: () -> Unit,
    onSelectEpisode: (Int) -> Unit,
    onSwitchToFallbackEngine: () -> Unit,
    onTogglePlayback: () -> Unit,
    pendingPlayRequested: Boolean,
    hasSources: Boolean,
    currentSource: ExtensionSourceOption?,
    sourceSheetOpen: Boolean,
    onModalChanged: (Boolean) -> Unit,
    onSubtitleClearanceChanged: (Int) -> Unit,
    onOpenSources: () -> Unit,
    onBuildDiagnostics: (() -> String)? = null,
    onMinimize: (() -> Unit)? = null,
    minimized: Boolean = false,
    externalVideoHost: Boolean = false,
    onVideoBoundsChanged: ((Rect) -> Unit)? = null,
    isMovie: Boolean = false,
    video: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val subtitleStyle = LocalStillPlaybackPreferences.current.subtitleStyle
    val preferences = remember(context.applicationContext) { StillPreferencesStore.get(context.applicationContext) }
    val palette = LocalStillPalette.current
    val hapticsEnabled = LocalStillHapticsEnabled.current
    val haptics = LocalHapticFeedback.current
    val effectiveMotion = LocalStillMotionEnabled.current

    val hudEnter = if (effectiveMotion) fadeIn(StillMotion.effectsFast) else EnterTransition.None
    val hudExit = if (effectiveMotion) fadeOut(StillMotion.effectsFast) else ExitTransition.None

    val snapshot = transport.snapshot
    val centerState = snapshot.centerState()
    val transportFade = animateFloatAsState(
        targetValue = if (centerState.showsTransport) 1f else 0f,
        animationSpec = if (effectiveMotion && centerState.showsTransport) StillMotion.effectsFast else snap(),
        label = "Playback transport readiness",
    )
    val episode = episodes[currentIndex]
    val hasPrevious = currentIndex > 0
    val hasNext = currentIndex < episodes.lastIndex
    val playRequested = snapshot.state != PlayerPlaybackState.Ended &&
        (snapshot.playRequested || pendingPlayRequested)
    val safeSeekSec = seekIntervalSeconds.coerceIn(5, 60)
    val seekDeltaMs = safeSeekSec * 1000L

    var activeSheet by remember { mutableStateOf<PlayerSheetRoute?>(null) }
    var styleReturnRoute by remember { mutableStateOf<PlayerSheetRoute?>(null) }
    var tracksKind by remember { mutableStateOf(PlayerTrackKind.Text) }

    PredictiveBackHandler(enabled = activeSheet != null) { progressFlow ->
        try {
            progressFlow.collect { /* StillSheet handles 1:1 predictive dismiss progress */ }
            activeSheet = null
        } catch (_: kotlinx.coroutines.CancellationException) {
            // Cancelled back gesture keeps active sheet open.
        }
    }

    var visibleFeedback by remember { mutableStateOf<String?>(null) }
    var lastFeedbackText by remember { mutableStateOf("") }
    LaunchedEffect(feedbackMessage, feedbackNonce) {
        if (feedbackMessage == null) {
            visibleFeedback = null
            return@LaunchedEffect
        }
        lastFeedbackText = feedbackMessage
        visibleFeedback = feedbackMessage
        delay(1250L)
        visibleFeedback = null
    }

    // Double-tap seek accumulation state.
    var seekSide by remember { mutableIntStateOf(0) }
    var accumulatedSeekSec by remember { mutableIntStateOf(0) }
    var seekSideNonce by remember { mutableIntStateOf(0) }
    LaunchedEffect(seekSideNonce) {
        if (seekSideNonce > 0) {
            delay(750L)
            seekSide = 0
            accumulatedSeekSec = 0
        }
    }

    // Vertical brightness / volume HUD bar state.
    var hudSide by remember { mutableIntStateOf(0) }
    var hudFraction by remember { mutableFloatStateOf(0.5f) }
    var hudNonce by remember { mutableIntStateOf(0) }
    LaunchedEffect(hudNonce) {
        if (hudNonce > 0) {
            delay(900L)
            hudSide = 0
        }
    }

    val edgeInsetPx = with(LocalDensity.current) { 24.dp.toPx() }
    val touchSlopPx = with(LocalDensity.current) { 12.dp.toPx() }
    val modalOpen = activeSheet != null || sourceSheetOpen
    LaunchedEffect(modalOpen) { onModalChanged(modalOpen) }
    val chromeVisible = controlsVisible && !locked && !modalOpen
    val initialLoading = centerState == PlayerCenterState.Resolving || centerState == PlayerCenterState.Preparing
    val headerVisible = chromeVisible || (initialLoading && !locked && !modalOpen)
    val isSmokeBuild = remember(context) { context.packageName.endsWith(".smoke") }

    val portrait = !isFullscreen
    val videoGestures = Modifier
        .pointerInput(locked, modalOpen, isFullscreen, doubleTapSeekEnabled, snapshot.seekable, safeSeekSec) {
            if (modalOpen) return@pointerInput
            detectTapGestures(
                onTap = {
                    if (locked) onFeedback("Player locked") else if (isFullscreen) onToggleControls() else onUserInteraction()
                },
                onDoubleTap = { offset ->
                    if (locked) {
                        onFeedback("Player locked")
                        return@detectTapGestures
                    }
                    if (!doubleTapSeekEnabled || !snapshot.seekable) {
                        if (isFullscreen) onToggleControls() else onUserInteraction()
                        return@detectTapGestures
                    }
                    val width = size.width.toFloat()
                    if (offset.x < edgeInsetPx || offset.x > width - edgeInsetPx) return@detectTapGestures
                    when {
                        offset.x < width * 0.4f -> {
                            onUserInteraction()
                            if (hapticsEnabled) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            transport.seekBy(-seekDeltaMs)
                            accumulatedSeekSec = if (seekSide == -1) accumulatedSeekSec + safeSeekSec else safeSeekSec
                            seekSide = -1
                            seekSideNonce++
                            onFeedback("-${accumulatedSeekSec}s · ${formatPlayerTime(transport.positionMs.longValue)}")
                        }
                        offset.x > width * 0.6f -> {
                            onUserInteraction()
                            if (hapticsEnabled) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            transport.seekBy(seekDeltaMs)
                            accumulatedSeekSec = if (seekSide == 1) accumulatedSeekSec + safeSeekSec else safeSeekSec
                            seekSide = 1
                            seekSideNonce++
                            onFeedback("+${accumulatedSeekSec}s · ${formatPlayerTime(transport.positionMs.longValue)}")
                        }
                        else -> {
                            onUserInteraction()
                            onTogglePlayback()
                        }
                    }
                },
            )
        }
        .pointerInput(locked, modalOpen, brightnessGestureEnabled, volumeGestureEnabled) {
            if (locked || modalOpen || (!brightnessGestureEnabled && !volumeGestureEnabled)) return@pointerInput
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = true)
                val width = size.width.toFloat()
                val height = size.height.toFloat().coerceAtLeast(1f)
                val startX = down.position.x
                val onLeft = brightnessGestureEnabled && startX in edgeInsetPx..(width * 0.35f)
                val onRight = volumeGestureEnabled && startX in (width * 0.65f)..(width - edgeInsetPx)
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
                            hudFraction = onAdjustBrightness(delta).coerceIn(0f, 1f)
                            hudSide = -1
                            hudNonce++
                        } else {
                            accumulatedVolume += delta
                            if (abs(accumulatedVolume) >= 0.05f) {
                                hudFraction = onAdjustVolume(accumulatedVolume).coerceIn(0f, 1f)
                                hudSide = 1
                                hudNonce++
                                accumulatedVolume = 0f
                            }
                        }
                    }
                }
            }
        }

    BoxWithConstraints(
        Modifier.fillMaxSize().background(
            when {
                externalVideoHost -> Color.Transparent
                portrait -> palette.background
                else -> Color.Black
            },
        ),
    ) {
        val compact = portrait || maxWidth < 560.dp
        val transportTop = (maxHeight * 0.25f).coerceAtLeast(64.dp)
        val edgePadding = if (compact) 12.dp else 18.dp
        val footerInset = if (portrait) 0.dp else 8.dp
        val density = LocalDensity.current
        val footerBottomPx = WindowInsets.safeDrawing.getBottom(density) +
            with(density) { (footerInset + 8.dp).roundToPx() }
        var footerHeightPx by remember { mutableIntStateOf(0) }
        SideEffect {
            onSubtitleClearanceChanged(
                if (isFullscreen && chromeVisible && footerHeightPx > 0) footerHeightPx + footerBottomPx else 0,
            )
        }

        fun open(route: PlayerSheetRoute) {
            onUserInteraction()
            activeSheet = route
        }

        val header: @Composable () -> Unit = {
            Column(
                Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    RoundIconButton(
                        description = if (onMinimize != null) "Minimize player" else "Back",
                        onClick = { onMinimize?.invoke() ?: onBack() },
                    ) {
                        StillIcon(
                            icon = if (onMinimize != null) AlphaIcon.ChevronDown else AlphaIcon.Back,
                            tint = PlayerInk,
                            modifier = Modifier.size(22.dp),
                        )
                    }

                    val displayEpNum = episode.number.takeIf { it > 0 } ?: (currentIndex + 1)
                    val headerLabels = remember(animeTitle, displayEpNum, episode.title, episodes.size, isMovie) {
                        EpisodeDisplayResolver.resolvePlayerHeaderLabels(
                            animeTitle = animeTitle,
                            episodeNumber = displayEpNum,
                            episodeTitle = episode.title,
                            totalEpisodes = episodes.size,
                            isMovie = isMovie,
                        )
                    }

                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        BasicText(
                            text = headerLabels.primaryTitle,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = TextStyle(
                                fontFamily = StillTitleFont,
                                color = if (isFullscreen) PlayerInk else palette.ink,
                                fontSize = 15.5.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = (-0.3).sp,
                            ),
                        )
                        BasicText(
                            text = headerLabels.secondaryTitle,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = TextStyle(
                                fontFamily = StillTitleFont,
                                color = if (isFullscreen) PlayerMuted else palette.muted,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                            ),
                        )
                    }

                    if (portrait && hasSources && currentSource != null) {
                        RoundIconButton(description = "Sources", onClick = onOpenSources) {
                            StillIcon(AlphaIcon.Layers, PlayerInk, Modifier.size(19.dp))
                        }
                    }
                }
            }
        }

        val centerStatus: @Composable BoxScope.() -> Unit = {
            if (!modalOpen && !locked) Box(Modifier.align(Alignment.Center), contentAlignment = Alignment.Center) {
                if (centerState == PlayerCenterState.Error) {
                    val offerMpvSwitch = (snapshot.fallbackAvailable || snapshot.isFallbackEligible) &&
                        mpvAvailable &&
                        snapshot.engine != PlayerEngineKind.LibMpv
                    Column(
                        modifier = Modifier
                            .widthIn(max = 380.dp)
                            .clip(RoundedCornerShape(18.dp))
                            .background(PlayerBadgeFill)
                            .padding(horizontal = 20.dp, vertical = 16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        StillIcon(AlphaIcon.Error, palette.error, Modifier.size(26.dp))
                        BasicText(
                            text = errorHeading(snapshot.errorKind),
                            style = TextStyle(
                                color = PlayerInk,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                                textAlign = TextAlign.Center,
                            ),
                        )
                        BasicText(
                            text = snapshot.errorMessage.orEmpty(),
                            style = TextStyle(color = PlayerMuted, fontSize = 13.sp, textAlign = TextAlign.Center),
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            SheetPillButton(text = "Retry", selected = true) { transport.retry() }
                            if (hasSources) {
                                SheetPillButton(text = "Change source", selected = false, onClick = onOpenSources)
                            }
                            if (offerMpvSwitch) {
                                SheetPillButton(text = "Try libmpv", selected = false, onClick = onSwitchToFallbackEngine)
                            }
                            val report = snapshot.diagnosticReport
                            if (!report.isNullOrBlank()) {
                                val errorContext = androidx.compose.ui.platform.LocalContext.current
                                SheetPillButton(text = "Copy diagnostics", selected = false) {
                                    val clipboard = errorContext.getSystemService(android.content.ClipboardManager::class.java)
                                    clipboard?.setPrimaryClip(android.content.ClipData.newPlainText("STILL playback diagnostics", report))
                                    onFeedback("Diagnostics copied")
                                }
                            }
                        }
                    }
                }
                if (initialLoading) {
                    PlayerStatusBadge(
                        text = if (centerState == PlayerCenterState.Resolving) "Resolving source"
                            else snapshot.loadingStage ?: "Preparing video",
                        showSpinner = true,
                    )
                }
            }
        }

        val frameOverlays: @Composable BoxScope.() -> Unit = {
            // Keep fixture diagnostics visible when normal controls auto-hide.
            if (isSmokeBuild && episode.isFixture) {
                val engine = snapshot.engine.label
                FlowRow(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .statusBarsPadding()
                        .padding(top = 92.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (snapshot.videoOutputReady) PlayerStatusBadge("$engine video output ready")
                    if (snapshot.firstFrameRendered) PlayerStatusBadge("$engine video ready")
                    if (snapshot.captionReceived) PlayerStatusBadge("$engine caption received")
                }
            }

            val hudSpatialFloat = MaterialTheme.motionScheme.fastSpatialSpec<Float>()
            val hudEffectsFloat = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
            // Double-tap seek ripple/pill overlays (-Ns left / +Ns right).
            AnimatedVisibility(
                visible = seekSide == -1,
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .padding(start = if (compact) 16.dp else 44.dp),
                enter = if (effectiveMotion) {
                    fadeIn(hudEffectsFloat) + scaleIn(
                        initialScale = 0.84f,
                        animationSpec = hudSpatialFloat,
                    )
                } else {
                    EnterTransition.None
                },
                exit = if (effectiveMotion) fadeOut(hudEffectsFloat) else ExitTransition.None,
            ) {
                SeekFeedbackPill(icon = AlphaIcon.Rewind, label = "-${accumulatedSeekSec}s")
            }

            AnimatedVisibility(
                visible = seekSide == 1,
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .padding(end = if (compact) 16.dp else 44.dp),
                enter = if (effectiveMotion) {
                    fadeIn(hudEffectsFloat) + scaleIn(
                        initialScale = 0.84f,
                        animationSpec = hudSpatialFloat,
                    )
                } else {
                    EnterTransition.None
                },
                exit = if (effectiveMotion) fadeOut(hudEffectsFloat) else ExitTransition.None,
            ) {
                SeekFeedbackPill(icon = AlphaIcon.Forward, label = "+${accumulatedSeekSec}s")
            }

            // Vertical Brightness (left) and Volume (right) HUD indicator bars.
            AnimatedVisibility(
                visible = hudSide == -1,
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .padding(start = 6.dp),
                enter = if (effectiveMotion) fadeIn(hudEffectsFloat) else EnterTransition.None,
                exit = if (effectiveMotion) fadeOut(hudEffectsFloat) else ExitTransition.None,
            ) {
                VerticalGestureHudBar(
                    icon = AlphaIcon.BrightnessHigh,
                    fraction = hudFraction,
                    label = "${(hudFraction * 100).roundToInt()}%",
                )
            }

            AnimatedVisibility(
                visible = hudSide == 1,
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .padding(end = 6.dp),
                enter = if (effectiveMotion) fadeIn(hudEffectsFloat) else EnterTransition.None,
                exit = if (effectiveMotion) fadeOut(hudEffectsFloat) else ExitTransition.None,
            ) {
                VerticalGestureHudBar(
                    icon = AlphaIcon.VolumeUp,
                    fraction = hudFraction,
                    label = "${(hudFraction * 100).roundToInt()}%",
                )
            }


            if (centerState == PlayerCenterState.Rebuffering && !modalOpen && hudSide == 0) {
                Box(Modifier.align(Alignment.TopCenter).padding(top = if (portrait) 10.dp else 64.dp)) {
                    PlayerStatusBadge("Buffering…", showSpinner = true)
                }
            }

            // Ephemeral feedback pill positioned cleanly between center and bottom controls.
            AnimatedVisibility(
                visible = visibleFeedback != null && hudSide == 0,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = if (portrait) 12.dp else if (locked) 68.dp else 132.dp),
                enter = if (effectiveMotion) {
                    fadeIn(hudEffectsFloat) + scaleIn(initialScale = 0.92f, animationSpec = hudSpatialFloat)
                } else {
                    EnterTransition.None
                },
                exit = if (effectiveMotion) fadeOut(hudEffectsFloat) else ExitTransition.None,
            ) {
                Box(
                    Modifier
                        .clip(RoundedCornerShape(20.dp))
                        .background(PlayerFeedbackFill)
                        .border(1.dp, Color(0x28FFFFFF), RoundedCornerShape(20.dp))
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                ) {
                    BasicText(
                        text = visibleFeedback ?: lastFeedbackText,
                        style = TextStyle(color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Medium),
                    )
                }
            }


        }

        val transportCluster: @Composable () -> Unit = {
            val playInteraction = remember { MutableInteractionSource() }
            val playSpring = if (effectiveMotion) StillMotion.dpMorph else tween<Dp>(0)
            val playWidth by animateDpAsState(
                if (playRequested) 76.dp else 66.dp, playSpring, label = "Play pause width",
            )
            val playHeight by animateDpAsState(
                if (playRequested) 62.dp else 66.dp, playSpring, label = "Play pause height",
            )
            val playCorner by animateDpAsState(
                if (playRequested) 22.dp else 33.dp, playSpring, label = "Play pause corner",
            )
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Box(
                        modifier = Modifier.size(54.dp).alpha(if (snapshot.seekable) 1f else 0.35f),
                        contentAlignment = Alignment.Center,
                    ) {
                        SeekStepButton(
                            label = "-${safeSeekSec}s",
                            description = "Rewind $safeSeekSec seconds",
                            icon = AlphaIcon.Rewind,
                            tonal = portrait,
                            onClick = {
                                if (!snapshot.seekable) return@SeekStepButton
                                onUserInteraction()
                                if (hapticsEnabled) {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                }
                                transport.seekBy(-seekDeltaMs)
                                onFeedback("-${safeSeekSec}s · ${formatPlayerTime(transport.positionMs.longValue)}")
                            },
                        )
                    }

                    Box(
                        Modifier.size(76.dp, 66.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(playWidth, playHeight)
                                .pressMorph(
                                    interactionSource = playInteraction,
                                    restingCorner = playCorner,
                                    pressedScale = 0.90f,
                                )
                                .clip(RoundedCornerShape(playCorner))
                                .background(palette.accent)
                                .clickable(
                                    interactionSource = playInteraction,
                                    indication = null,
                                    role = Role.Button,
                                ) {
                                    onUserInteraction()
                                    if (hapticsEnabled) {
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    }
                                    onTogglePlayback()
                                }
                                .semantics {
                                    contentDescription = if (playRequested) "Pause" else "Play"
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            AnimatedContent(
                                targetState = playRequested,
                                transitionSpec = {
                                    if (effectiveMotion) {
                                        (hudEnter + scaleIn(initialScale = 0.84f, animationSpec = StillMotion.spatialFast)) togetherWith
                                            (hudExit + scaleOut(targetScale = 0.84f, animationSpec = StillMotion.spatialFast))
                                    } else {
                                        EnterTransition.None togetherWith ExitTransition.None
                                    }
                                },
                                label = "Play pause",
                            ) { playing ->
                                StillIcon(
                                    icon = if (playing) AlphaIcon.Pause else AlphaIcon.Play,
                                    tint = palette.onAccent,
                                    modifier = Modifier.size(26.dp),
                                )
                            }
                        }
                    }

                    Box(
                        modifier = Modifier.size(54.dp).alpha(if (snapshot.seekable) 1f else 0.35f),
                        contentAlignment = Alignment.Center,
                    ) {
                        SeekStepButton(
                            label = "+${safeSeekSec}s",
                            description = "Forward $safeSeekSec seconds",
                            icon = AlphaIcon.Forward,
                            tonal = portrait,
                            onClick = {
                                if (!snapshot.seekable) return@SeekStepButton
                                onUserInteraction()
                                if (hapticsEnabled) {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                }
                                transport.seekBy(seekDeltaMs)
                                onFeedback("+${safeSeekSec}s · ${formatPlayerTime(transport.positionMs.longValue)}")
                            },
                        )
                    }
                }
            }
        }

        val timeline: @Composable () -> Unit = {
            key(timelineKey) {
                PlayerTimeline(
                    positionMs = transport.positionMs,
                    bufferedPositionMs = transport.bufferedPositionMs,
                    durationMs = snapshot.durationMs,
                    seekable = snapshot.seekable,
                    isPlaying = snapshot.isPlaying && snapshot.state == PlayerPlaybackState.Ready && !minimized,
                    controlsVisible = !minimized && !locked && !modalOpen && (portrait || chromeVisible),
                    tonal = portrait,
                    onScrubbingChanged = onScrubbingChanged,
                    onSeek = { target ->
                        onUserInteraction()
                        transport.seekTo(target)
                        onFeedback("Seek to ${formatPlayerTime(target)}")
                    },
                )
            }
        }

        val infoBadgePrefs = LocalStillPlaybackPreferences.current.playerInfoBadges
        val qualityBadge = snapshot.activeQualityLabel
            ?: snapshot.videoHeightPx.takeIf { it > 0 }?.let { "${it}p" }
        val audioBadge = snapshot.audioTracks.firstOrNull { it.selected }?.language?.uppercase(java.util.Locale.US)
            ?: if (episode.hasSub) "SUB" else if (episode.hasDub) "DUB" else null
        val engineBadge = when (snapshot.engine) {
            PlayerEngineKind.Media3 -> "Media3"
            PlayerEngineKind.LibMpv -> "MPV"
        }

        val unlock: @Composable () -> Unit = {
            StillIconButton(description = "Unlock player", onClick = {
                onToggleLock()
                onFeedback("Unlocked")
            }, border = false) {
                StillIcon(AlphaIcon.Unlock, palette.accent, Modifier.size(21.dp))
            }
        }

        if (portrait) {
            Column(
                Modifier.fillMaxSize().safeDrawingPadding()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                // Top bar outside video: Back/Minimize, compact title, Fullscreen icon.
                if (locked) {
                    Box(Modifier.fillMaxWidth().heightIn(min = 52.dp), contentAlignment = Alignment.CenterStart) {
                        unlock()
                    }
                } else {
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 52.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Box(Modifier.weight(1f)) { header() }
                        StillIconButton(
                            description = "Fullscreen",
                            onClick = onToggleFullscreen,
                            size = 48.dp,
                            border = false,
                            containerColor = palette.surfaceHigh,
                            haptic = true,
                        ) {
                            StillIcon(AlphaIcon.Fullscreen, palette.ink, Modifier.size(20.dp))
                        }
                    }
                }
                // Stable 16:9 rounded video frame with tap-to-toggle controls & seekbar overlay inside.
                Box(
                    Modifier
                        .fillMaxWidth()
                        .aspectRatio(16f / 9f)
                        .clip(RoundedCornerShape(22.dp))
                        .background(if (externalVideoHost) Color.Transparent else Color.Black)
                        .onGloballyPositioned { coords ->
                            if (!minimized) onVideoBoundsChanged?.invoke(coords.boundsInRoot())
                        },
                ) {
                    if (!externalVideoHost) video()
                    Box(
                        Modifier
                            .matchParentSize()
                            .pointerInput(locked, modalOpen, doubleTapSeekEnabled, snapshot.seekable, safeSeekSec) {
                                if (modalOpen) return@pointerInput
                                detectTapGestures(
                                    onTap = {
                                        if (locked) onFeedback("Player locked") else onToggleControls()
                                    },
                                    onDoubleTap = { offset ->
                                        if (locked) {
                                            onFeedback("Player locked")
                                            return@detectTapGestures
                                        }
                                        if (!doubleTapSeekEnabled || !snapshot.seekable) {
                                            onToggleControls()
                                            return@detectTapGestures
                                        }
                                        val width = size.width.toFloat()
                                        if (offset.x < edgeInsetPx || offset.x > width - edgeInsetPx) return@detectTapGestures
                                        when {
                                            offset.x < width * 0.42f -> {
                                                onUserInteraction()
                                                if (hapticsEnabled) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                transport.seekBy(-seekDeltaMs)
                                                accumulatedSeekSec = if (seekSide == -1) accumulatedSeekSec + safeSeekSec else safeSeekSec
                                                seekSide = -1
                                                seekSideNonce++
                                            }
                                            offset.x > width * 0.58f -> {
                                                onUserInteraction()
                                                if (hapticsEnabled) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                transport.seekBy(seekDeltaMs)
                                                accumulatedSeekSec = if (seekSide == 1) accumulatedSeekSec + safeSeekSec else safeSeekSec
                                                seekSide = 1
                                                seekSideNonce++
                                            }
                                            else -> onToggleControls()
                                        }
                                    },
                                )
                            },
                    )
                    androidx.compose.animation.AnimatedVisibility(
                        visible = chromeVisible && !minimized,
                        modifier = Modifier.matchParentSize(),
                        enter = hudEnter,
                        exit = hudExit,
                    ) {
                        Box(
                            Modifier
                                .fillMaxSize()
                                .background(
                                    Brush.verticalGradient(
                                        0f to Color(0x66000000),
                                        0.35f to Color(0x55000000),
                                        0.68f to Color(0x70000000),
                                        1f to Color(0xC0000000),
                                    ),
                                )
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                        ) {
                            if (centerState.showsTransport) {
                                Box(
                                    Modifier
                                        .align(Alignment.Center)
                                        .padding(bottom = 14.dp)
                                        .graphicsLayer {
                                            alpha = transportFade.value
                                            scaleX = 0.88f
                                            scaleY = 0.88f
                                        },
                                ) {
                                    transportCluster()
                                }
                            }
                            Box(
                                Modifier
                                    .align(Alignment.BottomCenter)
                                    .fillMaxWidth(),
                            ) {
                                key(timelineKey) {
                                    PlayerTimeline(
                                        positionMs = transport.positionMs,
                                        bufferedPositionMs = transport.bufferedPositionMs,
                                        durationMs = snapshot.durationMs,
                                        seekable = snapshot.seekable,
                                        isPlaying = snapshot.isPlaying && snapshot.state == PlayerPlaybackState.Ready && !minimized,
                                        controlsVisible = !minimized && !locked && !modalOpen && chromeVisible,
                                        tonal = false,
                                        onScrubbingChanged = onScrubbingChanged,
                                        onSeek = { target ->
                                            onUserInteraction()
                                            transport.seekTo(target)
                                            onFeedback("Seek to ${formatPlayerTime(target)}")
                                        },
                                    )
                                }
                            }
                        }
                    }
                    frameOverlays()
                    centerStatus()
                }
                if (!locked) {
                    // Episode title + compact metadata beneath video frame.
                    Column(
                        Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        BasicText(
                            text = episode.title.ifBlank { "Episode ${episode.number.takeIf { it > 0 } ?: (currentIndex + 1)}" },
                            style = TextStyle(
                                fontFamily = StillTitleFont,
                                color = palette.ink,
                                fontSize = 19.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = (-0.5).sp,
                            ),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        BasicText(
                            text = "$animeTitle · Episode ${episode.number.takeIf { it > 0 } ?: (currentIndex + 1)} of ${episodes.size}",
                            style = StillTextStyles.description.copy(color = palette.muted, fontSize = 12.5.sp),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        StillPlayerInfoBadgeGroup(
                            qualityLabel = qualityBadge,
                            codecLabel = snapshot.videoCodec,
                            audioLabel = audioBadge,
                            engineLabel = engineBadge,
                            providerName = episode.providerName,
                            prefs = infoBadgePrefs,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                    // Connected V6 portrait action row: Source | Audio | Subtitles | More
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val portraitActions = listOf(
                            Triple("Source", AlphaIcon.Layers) { onOpenSources() },
                            Triple("Audio", AlphaIcon.VolumeUp) {
                                tracksKind = PlayerTrackKind.Audio
                                open(PlayerSheetRoute.Tracks)
                            },
                            Triple("Subtitles", AlphaIcon.Captions) {
                                tracksKind = PlayerTrackKind.Text
                                open(PlayerSheetRoute.Tracks)
                            },
                            Triple("More", AlphaIcon.Tune) { open(PlayerSheetRoute.Options) },
                        )
                        portraitActions.forEachIndexed { idx, (label, icon, onClick) ->
                            StillConnectedDockButton(
                                label = label,
                                icon = icon,
                                index = idx,
                                count = portraitActions.size,
                                modifier = Modifier.weight(1f),
                                tonal = true,
                                fillSlotWidth = true,
                                onClick = onClick,
                            )
                        }
                    }
                    // Inline scrollable episode list.
                    BasicText(
                        text = if (episodes.size == 1) "1 episode" else "${episodes.size} episodes",
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
                        style = TextStyle(
                            fontFamily = StillTitleFont,
                            color = palette.muted,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                        ),
                    )
                    LazyColumn(
                        modifier = Modifier.fillMaxWidth().weight(1f),
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                        contentPadding = PaddingValues(bottom = 12.dp),
                    ) {
                        itemsIndexed(
                            episodes,
                            key = { idx, item -> item.key.ifBlank { "inline-ep-$idx" } },
                        ) { idx, item ->
                            EpisodeBrowserRow(
                                item = (if (item.number > 0) item else item.copy(number = idx + 1))
                                    .copy(isCurrent = idx == currentIndex),
                                onClick = { onSelectEpisode(idx) },
                                groupIndex = idx,
                                groupSize = episodes.size,
                            )
                        }
                    }
                }
            }
        } else {
            val layoutDirection = LocalLayoutDirection.current
            val safePadding = WindowInsets.safeDrawing.asPaddingValues()
            val cutoutPadding = WindowInsets.displayCutout.asPaddingValues()
            val navPadding = WindowInsets.navigationBars.asPaddingValues()
            val leftInsetDp = maxOf(
                safePadding.calculateLeftPadding(layoutDirection),
                cutoutPadding.calculateLeftPadding(layoutDirection),
                navPadding.calculateLeftPadding(layoutDirection),
            )
            val rightInsetDp = maxOf(
                safePadding.calculateRightPadding(layoutDirection),
                cutoutPadding.calculateRightPadding(layoutDirection),
                navPadding.calculateRightPadding(layoutDirection),
            )
            val topInsetDp = maxOf(
                safePadding.calculateTopPadding(),
                cutoutPadding.calculateTopPadding(),
            )
            val bottomInsetDp = maxOf(
                safePadding.calculateBottomPadding(),
                navPadding.calculateBottomPadding(),
            )
            val panelWidthDp = if (activeSheet == PlayerSheetRoute.SubtitleStyle) {
                playerSheetWidth(maxWidth)
            } else {
                0.dp
            }
            val geometry = computeLandscapeViewportGeometry(
                windowWidthDp = maxWidth,
                windowHeightDp = maxHeight,
                leftInsetDp = leftInsetDp,
                rightInsetDp = rightInsetDp,
                topInsetDp = topInsetDp,
                bottomInsetDp = bottomInsetDp,
                baseEdgePaddingDp = edgePadding,
                sidePanelWidthDp = panelWidthDp,
            )

            // Debug geometry telemetry (stripped automatically from release builds by R8 Log.d rule).
            var transportBounds by remember { mutableStateOf<Rect?>(null) }
            var playButtonBounds by remember { mutableStateOf<Rect?>(null) }
            var headerBounds by remember { mutableStateOf<Rect?>(null) }
            var footerBounds by remember { mutableStateOf<Rect?>(null) }
            var timelineBounds by remember { mutableStateOf<Rect?>(null) }
            LaunchedEffect(geometry, transportBounds, playButtonBounds, headerBounds, footerBounds, timelineBounds) {
                android.util.Log.d(
                    "StillHudGeometry",
                    "winCenter=${geometry.windowWidthDp / 2f} videoCenter=${geometry.videoCenterXDp} " +
                        "hudCenter=${geometry.hudCenterXDp} insetsL=${geometry.rawLeftInsetDp} insetsR=${geometry.rawRightInsetDp} " +
                        "hudPadStart=${geometry.hudStartPaddingDp} hudPadEnd=${geometry.hudEndPaddingDp} " +
                        "sidePanel=${geometry.sidePanelWidthDp} transport=$transportBounds play=$playButtonBounds " +
                        "header=$headerBounds footer=$footerBounds timeline=$timelineBounds",
                )
            }

            // Single authoritative landscape viewport box hosting video, gestures, center status, transport, and symmetrical HUD.
            Box(
                Modifier
                    .width(geometry.videoViewportWidthDp)
                    .fillMaxHeight()
                    .onGloballyPositioned { coords ->
                        if (!minimized) onVideoBoundsChanged?.invoke(coords.boundsInRoot())
                    },
            ) {
                if (!externalVideoHost) video()
                Box(Modifier.matchParentSize().then(videoGestures))
                AnimatedVisibility(
                    visible = chromeVisible && !minimized,
                    enter = hudEnter,
                    exit = hudExit,
                ) {
                    Box(
                        Modifier.fillMaxSize().background(
                            Brush.verticalGradient(
                                0f to Color(0xB8000000), 0.25f to Color.Transparent,
                                0.55f to Color.Transparent, 1f to Color(0xD4000000),
                            ),
                        ),
                    )
                }
                // Center loading indicator and transport cluster on the exact usable video viewport center.
                centerStatus()
                if (centerState.showsTransport) AnimatedVisibility(
                    visible = chromeVisible && !minimized,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .graphicsLayer { alpha = transportFade.value }
                        .onGloballyPositioned { transportBounds = it.boundsInRoot() },
                    enter = hudEnter,
                    exit = hudExit,
                ) {
                    Box(Modifier.onGloballyPositioned { playButtonBounds = it.boundsInRoot() }) {
                        transportCluster()
                    }
                }
                // Symmetrical HUD layer: NO duplicate safeDrawingPadding() call.
                Box(
                    Modifier
                        .fillMaxSize()
                        .padding(
                            start = geometry.hudStartPaddingDp,
                            end = geometry.hudEndPaddingDp,
                            top = geometry.topInsetDp,
                            bottom = geometry.bottomInsetDp,
                        ),
                ) {
                    frameOverlays()
                    if (locked) Box(Modifier.align(Alignment.BottomStart).padding(bottom = 8.dp)) { unlock() }
                    // Upper header: Minimize + title artwork + episode info at left; Source & Episodes kept separate at right.
                    AnimatedVisibility(
                        visible = headerVisible && !minimized,
                        modifier = Modifier
                            .fillMaxWidth()
                            .align(Alignment.TopCenter)
                            .padding(top = 7.dp)
                            .onGloballyPositioned { headerBounds = it.boundsInRoot() },
                        enter = hudEnter,
                        exit = hudExit,
                    ) {
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Box(Modifier.weight(1f)) { header() }
                            if (hasSources && currentSource != null) {
                                TopPillButton(
                                    icon = AlphaIcon.Layers,
                                    label = currentSource.providerName,
                                    description = "Sources",
                                    onClick = onOpenSources,
                                )
                            }
                            TopPillButton(
                                icon = AlphaIcon.List,
                                label = "Episodes",
                                description = "Episodes",
                                onClick = { open(PlayerSheetRoute.Episodes) },
                            )
                        }
                    }
                    // Bottom: playback metadata badges independently above the wavy seekbar + two balanced floating control groups.
                    AnimatedVisibility(
                        visible = chromeVisible && !minimized,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .padding(bottom = footerInset)
                            .onGloballyPositioned { footerBounds = it.boundsInRoot() },
                        enter = hudEnter,
                        exit = hudExit,
                    ) {
                        Column(
                            Modifier.fillMaxWidth().onSizeChanged { footerHeightPx = it.height },
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            // Independent metadata badge strip above the timeline.
                            StillPlayerInfoBadgeGroup(
                                qualityLabel = qualityBadge,
                                codecLabel = snapshot.videoCodec,
                                audioLabel = audioBadge,
                                engineLabel = engineBadge,
                                providerName = episode.providerName,
                                prefs = infoBadgePrefs,
                                modifier = Modifier.padding(start = 2.dp),
                            )
                            Box(Modifier.fillMaxWidth().onGloballyPositioned { timelineBounds = it.boundsInRoot() }) {
                                timeline()
                            }
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                // Bottom-left balanced group: Lock | Audio | Subtitles (content-aware bounded widths).
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    StillConnectedDockButton(
                                        label = "Lock",
                                        icon = AlphaIcon.Lock,
                                        index = 0,
                                        count = 3,
                                        fillSlotWidth = false,
                                        contentDescriptionText = "Lock player",
                                    ) {
                                        onToggleLock()
                                        onFeedback("Player locked")
                                    }
                                    StillConnectedDockButton(
                                        label = "Audio",
                                        icon = AlphaIcon.VolumeUp,
                                        index = 1,
                                        count = 3,
                                        fillSlotWidth = false,
                                        contentDescriptionText = "Audio tracks",
                                    ) {
                                        tracksKind = PlayerTrackKind.Audio
                                        open(PlayerSheetRoute.Tracks)
                                    }
                                    StillConnectedDockButton(
                                        label = "Subtitles",
                                        icon = AlphaIcon.Captions,
                                        index = 2,
                                        count = 3,
                                        fillSlotWidth = false,
                                        contentDescriptionText = "Subtitle tracks",
                                    ) {
                                        tracksKind = PlayerTrackKind.Text
                                        open(PlayerSheetRoute.Tracks)
                                    }
                                }
                                // Bottom-right balanced group: More | Exit | Next (primary mint, only when available).
                                val rightCount = if (hasNext) 3 else 2
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    StillConnectedDockButton(
                                        label = "More",
                                        icon = AlphaIcon.Tune,
                                        index = 0,
                                        count = rightCount,
                                        fillSlotWidth = false,
                                        contentDescriptionText = "More options",
                                    ) {
                                        open(PlayerSheetRoute.Options)
                                    }
                                    StillConnectedDockButton(
                                        label = "Exit",
                                        icon = AlphaIcon.FullscreenExit,
                                        index = 1,
                                        count = rightCount,
                                        fillSlotWidth = false,
                                        contentDescriptionText = "Exit fullscreen",
                                        onClick = onToggleFullscreen,
                                    )
                                    if (hasNext) {
                                        StillConnectedDockButton(
                                            label = "Next",
                                            icon = AlphaIcon.Next,
                                            index = 2,
                                            count = rightCount,
                                            accent = true,
                                            fillSlotWidth = false,
                                            contentDescriptionText = "Next episode",
                                        ) {
                                            onSelectEpisode(currentIndex + 1)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    when (activeSheet) {
        PlayerSheetRoute.Options -> {
            PlayerOptionsSheet(
                speed = snapshot.speed,
                fitMode = fitMode,
                snapshot = snapshot,
                enginePreference = enginePreference,
                mpvAvailable = mpvAvailable,
                blur = blur,
                onSelectSpeed = { rate ->
                    onUserInteraction()
                    transport.setSpeed(rate)
                },
                onSelectFit = { mode ->
                    onUserInteraction()
                    onSetFitMode(mode)
                },
                onOpenQuality = { activeSheet = PlayerSheetRoute.Quality },
                onOpenEngine = { activeSheet = PlayerSheetRoute.Engine },
                onOpenSubtitleStyle = {
                    styleReturnRoute = PlayerSheetRoute.Options
                    activeSheet = PlayerSheetRoute.SubtitleStyle
                },
                onLock = {
                    activeSheet = null
                    onToggleLock()
                    onFeedback("Player locked")
                },
                onPrevious = if (hasPrevious) {
                    {
                        activeSheet = null
                        onSelectEpisode(currentIndex - 1)
                    }
                } else null,
                onCopyDiagnostics = if (onBuildDiagnostics != null) {
                    {
                        val report = onBuildDiagnostics()
                        val clipboard = context.getSystemService(android.content.ClipboardManager::class.java)
                        clipboard?.setPrimaryClip(android.content.ClipData.newPlainText("STILL playback diagnostics", report))
                        activeSheet = null
                        onFeedback("Diagnostics copied")
                    }
                } else null,
                onDismiss = { activeSheet = null },
            )
        }
        PlayerSheetRoute.Tracks -> {
            PlayerTracksSheet(
                activeKind = tracksKind,
                snapshot = snapshot,
                blur = blur,
                onSelectKind = { kind ->
                    onUserInteraction()
                    tracksKind = kind
                },
                onSelectTrack = { option ->
                    onUserInteraction()
                    transport.selectTrack(option)
                    activeSheet = null
                },
                onDisableText = {
                    onUserInteraction()
                    transport.disableTextTracks()
                    activeSheet = null
                },
                onDismiss = { activeSheet = null },
            )
        }
        PlayerSheetRoute.Speed -> PlayerQuickChoiceSheet(
            title = "Speed",
            options = PLAYBACK_SPEEDS,
            selected = snapshot.speed,
            label = ::formatPlaybackSpeed,
            onSelect = {
                onUserInteraction()
                transport.setSpeed(it)
            },
            onDismiss = { activeSheet = null },
        )
        PlayerSheetRoute.Fit -> PlayerQuickChoiceSheet(
            title = "Screen fit",
            options = PlayerFitMode.entries,
            selected = fitMode,
            label = { it.label },
            onSelect = {
                onUserInteraction()
                onSetFitMode(it)
            },
            onDismiss = { activeSheet = null },
        )
        PlayerSheetRoute.SubtitleStyle -> PlayerSubtitleStyleSheet(
            style = subtitleStyle,
            onChange = preferences::setSubtitleStyle,
            onDismiss = { activeSheet = styleReturnRoute },
            engineState = snapshot.subtitleEngineState,
        )

        PlayerSheetRoute.Quality -> {
            PlayerQualitySheet(
                snapshot = snapshot,
                blur = blur,
                onSelectAuto = {
                    onUserInteraction()
                    transport.selectAutoQuality()
                    activeSheet = null
                },
                onSelectQuality = { option ->
                    onUserInteraction()
                    transport.selectQuality(option)
                    activeSheet = null
                },
                onDismiss = { activeSheet = null },
            )
        }
        PlayerSheetRoute.Engine -> {
            PlayerEngineSheet(
                activeEngine = snapshot.engine,
                decoderName = snapshot.decoderName,
                mpvAvailable = mpvAvailable,
                blur = blur,
                onSelectEngine = { engine ->
                    onUserInteraction()
                    onSwitchEngine(engine)
                    activeSheet = null
                },
                onDismiss = { activeSheet = null },
            )
        }
        PlayerSheetRoute.Episodes -> {
            PlayerEpisodesSheet(
                episodes = episodes,
                currentIndex = currentIndex,
                blur = blur,
                onSelectEpisode = { idx ->
                    onSelectEpisode(idx)
                    activeSheet = null
                },
                onDismiss = { activeSheet = null },
            )
        }
        null -> Unit
    }
}

private fun errorHeading(kind: PlayerErrorKind): String = when (kind) {
    PlayerErrorKind.Network -> "Connection interrupted"
    PlayerErrorKind.Unauthorized -> "Authorization failed"
    PlayerErrorKind.Expired -> "Stream expired"
    PlayerErrorKind.EmbedOnly -> "Native stream required"
    PlayerErrorKind.NoSource -> "No compatible source"
    PlayerErrorKind.ProviderUnavailable -> "Provider unavailable"
    PlayerErrorKind.ProtectedMedia -> "Protected media"
    PlayerErrorKind.UnsupportedFormat -> "Unsupported video format"
    PlayerErrorKind.DecoderInit -> "Decoder error"
    PlayerErrorKind.None, PlayerErrorKind.Unknown -> "Playback unavailable"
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
    controlsVisible: Boolean,
    tonal: Boolean,
    onScrubbingChanged: (Boolean) -> Unit,
    onSeek: (Long) -> Unit,
) {
    val palette = LocalStillPalette.current
    val timelineInk = if (tonal) palette.ink else PlayerInk
    val motion = LocalStillMotionEnabled.current
    var scrubbingFraction by remember { mutableStateOf<Float?>(null) }
    var showRemaining by remember { mutableStateOf(false) }
    var trackWidthPx by remember { mutableIntStateOf(1) }
    var leftTimeWidthPx by remember { mutableIntStateOf(0) }
    val enabled = seekable && durationMs > 0L
    val duration = durationMs.coerceAtLeast(0L)
    val latestSeek by rememberUpdatedState(onSeek)
    val latestScrubbingChanged by rememberUpdatedState(onScrubbingChanged)
    val displayedSecond by remember(duration, positionMs) {
        derivedStateOf {
            val position = scrubbingFraction?.let { (it.toDouble() * duration).toLong() }
                ?: positionMs.longValue
            position.coerceIn(0L, duration) / 1_000L
        }
    }
    val displayedMs = displayedSecond * 1_000L
    var inViewport by remember { mutableStateOf(false) }
    val animateWave = isPlaying && motion && controlsVisible && inViewport && scrubbingFraction == null && enabled

    val phase = remember { mutableFloatStateOf(0f) }
    LaunchedEffect(animateWave) {
        if (!animateWave) return@LaunchedEffect
        val start = withFrameNanos { it }
        val initialPhase = phase.floatValue
        val cycle = 1_500_000_000L
        val turn = (2 * PI).toFloat()
        while (true) {
            withFrameNanos { now ->
                phase.floatValue = (initialPhase + ((now - start) % cycle).toFloat() / cycle * turn) % turn
            }
        }
    }
    val waveAmplitude = animateFloatAsState(
        targetValue = if (animateWave) 1f else 0f,
        animationSpec = if (motion) MaterialTheme.motionScheme.fastEffectsSpec() else tween(0),
        label = "Timeline wave amplitude",
    )
    val thumbScale = animateFloatAsState(
        targetValue = if (scrubbingFraction != null && enabled) 1.35f else 1f,
        animationSpec = if (motion) MaterialTheme.motionScheme.fastSpatialSpec() else tween(0),
        label = "Timeline thumb scrub expansion",
    )
    val density = LocalDensity.current
    val gapPx = remember(density) { with(density) { 11.dp.roundToPx() } }
    val remainingSecond by remember(duration, positionMs) {
        derivedStateOf {
            val position = scrubbingFraction?.let { (it.toDouble() * duration).toLong() }
                ?: positionMs.longValue
            (duration - position.coerceIn(0L, duration)) / 1_000L
        }
    }
    val remainingText = if (showRemaining && durationMs > 0L) {
        "-" + formatPlayerTime(remainingSecond * 1_000L)
    } else if (durationMs > 0L) {
        formatPlayerTime(durationMs)
    } else {
        "--:--"
    }

    Box(Modifier.fillMaxWidth().onVisibilityChanged { inViewport = it }) {
        val activeScrub = scrubbingFraction
        if (activeScrub != null && durationMs > 0L) {
            var tooltipHalfPx by remember { mutableIntStateOf(with(density) { 28.dp.roundToPx() }) }
            val thumbCenterPx = leftTimeWidthPx + gapPx + (trackWidthPx * activeScrub).roundToInt()
            val clampedX = (thumbCenterPx - tooltipHalfPx).coerceAtLeast(0)
            Box(
                modifier = Modifier
                    .onSizeChanged { tooltipHalfPx = it.width / 2 }
                    .offset { IntOffset(clampedX, -with(density) { 36.dp.roundToPx() }) }
                    .clip(RoundedCornerShape(10.dp))
                    .background(PlayerFeedbackFill)
                    .border(1.dp, palette.accent.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
                    .padding(horizontal = 10.dp, vertical = 4.dp),
            ) {
                BasicText(
                    text = formatPlayerTime(displayedMs),
                    style = TextStyle(
                        fontFamily = StillTitleFont,
                        color = timelineInk,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        fontFeatureSettings = "tnum",
                    ),
                )
            }
        }

        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(11.dp),
        ) {
            BasicText(
                text = formatPlayerTime(displayedMs),
                modifier = Modifier
                    .widthIn(min = 42.dp)
                    .onSizeChanged { leftTimeWidthPx = it.width }
                    .clearAndSetSemantics {
                        contentDescription = "Playback position " + formatPlayerTime(displayedMs)
                    },
                style = TextStyle(
                    fontFamily = StillTitleFont,
                    color = timelineInk,
                    fontSize = 12.sp,
                    fontWeight = if (scrubbingFraction != null) FontWeight.Bold else FontWeight.Medium,
                    fontFeatureSettings = "tnum",
                ),
            )
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
                    .onSizeChanged { trackWidthPx = it.width.coerceAtLeast(1) }
                    .semantics {
                        val fraction = scrubbingFraction ?: if (duration > 0L) {
                            (positionMs.longValue.toDouble() / duration).toFloat().coerceIn(0f, 1f)
                        } else {
                            0f
                        }
                        progressBarRangeInfo = ProgressBarRangeInfo(fraction, 0f..1f)
                        if (enabled) {
                            setProgress { target ->
                                latestSeek((target.coerceIn(0f, 1f).toDouble() * duration).toLong())
                                true
                            }
                        }
                    }
                    .pointerInput(enabled, durationMs, trackWidthPx) {
                        if (!enabled) return@pointerInput
                        detectTapGestures { offset ->
                            val fraction = (offset.x / trackWidthPx.toFloat()).coerceIn(0f, 1f)
                            latestSeek((fraction.toDouble() * duration).toLong())
                        }
                    }
                    .pointerInput(enabled, durationMs, trackWidthPx) {
                        if (!enabled) return@pointerInput
                        detectHorizontalDragGestures(
                            onDragStart = { offset ->
                                latestScrubbingChanged(true)
                                scrubbingFraction = (offset.x / trackWidthPx.toFloat()).coerceIn(0f, 1f)
                            },
                            onDragCancel = {
                                scrubbingFraction = null
                                latestScrubbingChanged(false)
                            },
                            onDragEnd = {
                                scrubbingFraction?.let { latestSeek((it.toDouble() * duration).toLong()) }
                                scrubbingFraction = null
                                latestScrubbingChanged(false)
                            },
                            onHorizontalDrag = { change, _ ->
                                change.consume()
                                scrubbingFraction = (change.position.x / trackWidthPx.toFloat()).coerceIn(0f, 1f)
                            },
                        )
                    },
                contentAlignment = Alignment.Center,
            ) {
                WavyTimelineCanvas(
                    positionMs = positionMs,
                    bufferedPositionMs = bufferedPositionMs,
                    durationMs = durationMs,
                    scrubbingFraction = scrubbingFraction,
                    phase = phase,
                    waveAmplitude = waveAmplitude,
                    thumbScale = thumbScale,
                    enabled = enabled,
                    tonal = tonal,
                    accent = palette.accent,
                    muted = palette.muted,
                )
            }
            BasicText(
                text = remainingText,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(enabled = durationMs > 0L) { showRemaining = !showRemaining }
                    .padding(horizontal = 4.dp, vertical = 6.dp),
                style = TextStyle(
                    fontFamily = StillTitleFont,
                    color = if (tonal) palette.muted else PlayerMuted,
                    fontSize = 12.sp,
                    fontFeatureSettings = "tnum",
                ),
            )
        }
    }
}

@Composable
private fun WavyTimelineCanvas(
    positionMs: androidx.compose.runtime.LongState,
    bufferedPositionMs: androidx.compose.runtime.LongState,
    durationMs: Long,
    scrubbingFraction: Float?,
    phase: androidx.compose.runtime.FloatState,
    waveAmplitude: androidx.compose.runtime.State<Float>,
    thumbScale: androidx.compose.runtime.State<Float>,
    enabled: Boolean,
    tonal: Boolean,
    accent: Color,
    muted: Color,
) {
    val density = LocalDensity.current
    val waveStroke = remember(density) {
        Stroke(width = with(density) { 4.dp.toPx() }, cap = StrokeCap.Round, join = StrokeJoin.Round)
    }
    val wavePath = remember { Path() }
    Canvas(Modifier.fillMaxWidth().height(28.dp)) {
        val range = maxOf(1L, durationMs).toFloat()
        val liveMs = scrubbingFraction?.let { it * range } ?: positionMs.longValue.toFloat()
        val playedFraction = if (durationMs > 0L) (liveMs / range).coerceIn(0f, 1f) else 0f
        val bufferedFraction = if (durationMs > 0L) {
            (bufferedPositionMs.longValue.toFloat() / range).coerceIn(0f, 1f)
        } else {
            0f
        }
        val trackH = 4.dp.toPx()
        val cy = size.height / 2f
        val corner = CornerRadius(trackH / 2f, trackH / 2f)
        val w = size.width
        val thumbX = (w * playedFraction).coerceIn(0f, w)
        val gap = if (enabled) 5.dp.toPx() else 0f

        val inactiveColor = if (tonal) muted.copy(alpha = if (enabled) 0.38f else 0.20f)
        else if (enabled) Color(0x4DE8EFEF) else Color(0x2EAEB8BB)
        val inactiveStart = (thumbX + gap).coerceAtMost(w)
        if (w - inactiveStart > 0f) {
            drawRoundRect(
                color = inactiveColor,
                topLeft = Offset(inactiveStart, cy - trackH / 2f),
                size = Size(w - inactiveStart, trackH),
                cornerRadius = corner,
            )
        }

        val bufferedX = (w * bufferedFraction).coerceIn(0f, w)
        if (bufferedX > inactiveStart) {
            drawRoundRect(
                color = accent.copy(alpha = 0.42f),
                topLeft = Offset(inactiveStart, cy - trackH / 2f),
                size = Size(bufferedX - inactiveStart, trackH),
                cornerRadius = corner,
            )
        }

        val playedEnd = (thumbX - gap).coerceAtLeast(0f)
        if (playedEnd > 0f) {
            val activeColor = if (enabled) accent else Color(0x66AEB8BB)
            val amp = 3.dp.toPx() * waveAmplitude.value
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
                val wavePhase = phase.floatValue
                val radiansPerPixel = 2 * PI / wavelength
                var x = 0f
                while (x <= playedEnd) {
                    val taper = ((playedEnd - x) / 10.dp.toPx()).coerceIn(0f, 1f)
                    val y = cy + sin(x * radiansPerPixel - wavePhase).toFloat() * amp * taper
                    if (x == 0f) wavePath.moveTo(x, y) else wavePath.lineTo(x, y)
                    x += step
                }
                wavePath.lineTo(playedEnd, cy)
                drawPath(path = wavePath, color = activeColor, style = waveStroke)
            }
        }

        val s = thumbScale.value
        val tw = 5.dp.toPx() * s
        val th = 22.dp.toPx() * (1f + (s - 1f) * 0.65f)
        drawRoundRect(
            color = if (enabled) accent else Color(0x88AEB8BB),
            topLeft = Offset((thumbX - tw / 2f).coerceIn(0f, (w - tw).coerceAtLeast(0f)), cy - th / 2f),
            size = Size(tw, th),
            cornerRadius = CornerRadius(tw / 2f, tw / 2f),
        )
    }
}

@Composable
private fun VerticalGestureHudBar(
    icon: AlphaIcon,
    fraction: Float,
    label: String,
) {
    val palette = LocalStillPalette.current
    Column(
        modifier = Modifier
            .clip(RoundedCornerShape(20.dp))
            .background(PlayerFeedbackFill)
            .border(1.dp, Color(0x28FFFFFF), RoundedCornerShape(20.dp))
            .padding(horizontal = 10.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        StillIcon(icon, palette.accent, Modifier.size(18.dp))
        Box(
            modifier = Modifier
                .width(6.dp)
                .height(88.dp)
                .clip(RoundedCornerShape(3.dp))
                .background(Color(0x3DFFFFFF)),
            contentAlignment = Alignment.BottomCenter,
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .fillMaxHeight(fraction.coerceIn(0.04f, 1f))
                    .clip(RoundedCornerShape(3.dp))
                    .background(palette.accent),
            )
        }
        BasicText(
            text = label,
            style = TextStyle(
                color = PlayerInk,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                fontFeatureSettings = "tnum",
            ),
        )
    }
}

@Composable
private fun TopPillButton(
    icon: AlphaIcon,
    label: String,
    description: String,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    Box(
        modifier = Modifier
            .heightIn(min = 48.dp)
            .clickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            )
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = Modifier
                .heightIn(min = 38.dp)
                .pressMorph(interactionSource = interaction, restingCorner = 19.dp, pressedScale = 0.92f)
                .clip(RoundedCornerShape(percent = 50))
                .background(PlayerButtonFill)
                .padding(horizontal = 11.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            StillIcon(icon, PlayerInk, Modifier.size(20.dp))
            BasicText(
                text = label,
                modifier = Modifier.widthIn(max = 104.dp),
                style = TextStyle(fontFamily = StillTitleFont, color = PlayerInk, fontSize = 12.sp, fontWeight = FontWeight.Bold),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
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
            .clickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .pressMorph(interactionSource = interaction, restingCorner = 21.dp, pressedScale = 0.90f)
                .size(42.dp)
                .clip(CircleShape)
                .background(PlayerButtonFill)
                .semantics { contentDescription = description },
            contentAlignment = Alignment.Center,
        ) {
            content()
        }
    }
}

@Composable
private fun SeekStepButton(
    label: String,
    description: String,
    icon: AlphaIcon,
    tonal: Boolean = false,
    onClick: () -> Unit,
) {
    val palette = LocalStillPalette.current
    val interaction = remember { MutableInteractionSource() }
    Column(
        modifier = Modifier
            .size(52.dp)
            .pressMorph(interactionSource = interaction, restingCorner = 18.dp, pressedScale = 0.90f)
            .clip(RoundedCornerShape(18.dp))
            .background(if (tonal) palette.surfaceHigh else PlayerCenterFill)
            .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(1.dp, Alignment.CenterVertically),
    ) {
        StillIcon(icon, if (tonal) palette.ink else PlayerInk, Modifier.size(23.dp))
        BasicText(
            text = label,
            maxLines = 1,
            style = TextStyle(color = if (tonal) palette.ink else PlayerInk, fontSize = 10.sp, fontFeatureSettings = "tnum"),
        )
    }
}


@Composable
private fun SeekFeedbackPill(icon: AlphaIcon, label: String) {
    val palette = LocalStillPalette.current
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(24.dp))
            .background(PlayerBadgeFill)
            .border(1.dp, palette.accent.copy(alpha = 0.35f), RoundedCornerShape(24.dp))
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        StillIcon(icon, palette.accent, Modifier.size(22.dp))
        BasicText(
            text = label,
            style = TextStyle(color = PlayerInk, fontSize = 14.sp, fontWeight = FontWeight.SemiBold),
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun PlayerStatusBadge(
    text: String,
    showSpinner: Boolean = false,
) {
    val palette = LocalStillPalette.current
    Row(
        Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(PlayerBadgeFill)
            .padding(horizontal = 11.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        if (showSpinner && LocalStillMotionEnabled.current) {
            LoadingIndicator(
                modifier = Modifier.size(16.dp),
                color = palette.accent,
            )
        }
        BasicText(
            text = text,
            style = TextStyle(color = PlayerInk, fontSize = 12.sp, fontWeight = FontWeight.Medium),
        )
    }
}

@Composable
private fun SheetHeader(title: String, onDismiss: () -> Unit) {
    val palette = LocalStillPalette.current
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        BasicText(
            text = title,
            modifier = Modifier.weight(1f),
            style = TextStyle(color = palette.ink, fontFamily = StillTitleFont, fontSize = 24.sp, fontWeight = FontWeight.Bold),
        )
        StillIconButton(
            description = "Close",
            onClick = onDismiss,
            size = 48.dp,
            containerColor = palette.surfaceHighest,
        ) {
            StillIcon(AlphaIcon.Close, palette.ink, Modifier.size(19.dp))
        }
    }
}

@Composable
private fun SheetPillButton(
    text: String,
    selected: Boolean,
    shape: androidx.compose.ui.graphics.Shape = RoundedCornerShape(if (selected) 22.dp else 14.dp),
    onClick: () -> Unit,
) {
    val palette = LocalStillPalette.current
    val interaction = remember { MutableInteractionSource() }
    val background = if (selected) palette.accent else palette.surfaceHighest
    val tint = if (selected) palette.onAccent else palette.ink
    Box(
        modifier = Modifier
            .heightIn(min = 48.dp)
            .stillSpringPress(interaction, pressedScale = 0.95f)
            .clip(shape)
            .background(background)
            .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick)
            .semantics { this.selected = selected }
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) {
        BasicText(
            text = text,
            style = TextStyle(fontFamily = StillTitleFont, color = tint, fontSize = 13.5.sp, fontWeight = FontWeight.Bold),
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <T> PlayerQuickChoiceSheet(
    title: String,
    options: List<T>,
    selected: T,
    label: (T) -> String,
    onSelect: (T) -> Unit,
    onDismiss: () -> Unit,
) {
    PlayerSheet(onDismiss = onDismiss) {
        SheetHeader(title, onDismiss)
        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            options.forEachIndexed { index, option ->
                TrackOptionRow(
                    label = label(option),
                    detail = null,
                    selected = selected == option,
                    leadingIcon = AlphaIcon.CheckCircle,
                    index = index,
                    count = options.size,
                    onClick = { onSelect(option) },
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PlayerOptionsSheet(
    speed: Float,
    fitMode: PlayerFitMode,
    snapshot: PlayerPlaybackSnapshot,
    enginePreference: PlayerEnginePreference,
    mpvAvailable: Boolean,
    @Suppress("UNUSED_PARAMETER") blur: Boolean,
    onSelectSpeed: (Float) -> Unit,
    onSelectFit: (PlayerFitMode) -> Unit,
    onOpenQuality: () -> Unit,
    onOpenEngine: () -> Unit,
    onOpenSubtitleStyle: () -> Unit,
    onLock: () -> Unit,
    onPrevious: (() -> Unit)? = null,
    onCopyDiagnostics: (() -> Unit)? = null,
    onDismiss: () -> Unit,
) {
    val palette = LocalStillPalette.current
    val hasQuality = snapshot.qualityOptions.isNotEmpty() || snapshot.activeQualityLabel != null
    val engineValue = buildString {
        append(snapshot.engine.label)
        if (!mpvAvailable && enginePreference == PlayerEnginePreference.Auto) {
            append(" (default)")
        }
    }
    val actionRows = buildList {
        if (hasQuality) add(Triple(AlphaIcon.HighQuality, "Quality", (snapshot.activeQualityLabel ?: "Auto") to onOpenQuality))
        add(Triple(AlphaIcon.Tune, "Playback engine", engineValue to onOpenEngine))
        add(Triple(AlphaIcon.Captions, "Subtitle appearance", "" to onOpenSubtitleStyle))
        add(Triple(AlphaIcon.Lock, "Lock screen", "" to onLock))
        if (onPrevious != null) add(Triple(AlphaIcon.Previous, "Previous episode", "" to onPrevious))
        if (onCopyDiagnostics != null) add(Triple(AlphaIcon.Info, "Copy playback diagnostics", "" to onCopyDiagnostics))
    }
    PlayerSheet(onDismiss = onDismiss) {
        SheetHeader("Playback options", onDismiss)
        Column(
            Modifier
                .fillMaxWidth()
                .weight(1f, fill = false)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            BasicText(
                text = "Speed",
                style = TextStyle(fontFamily = StillTitleFont, color = palette.muted, fontSize = 13.sp, fontWeight = FontWeight.SemiBold),
            )
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                StillSegmentedGroup(
                    options = PLAYBACK_SPEEDS.take(3),
                    selected = speed,
                    labelOf = ::formatPlaybackSpeed,
                    onSelect = onSelectSpeed,
                )
                StillSegmentedGroup(
                    options = PLAYBACK_SPEEDS.drop(3),
                    selected = speed,
                    labelOf = ::formatPlaybackSpeed,
                    onSelect = onSelectSpeed,
                )
            }

            BasicText(
                text = "Screen fit",
                style = TextStyle(fontFamily = StillTitleFont, color = palette.muted, fontSize = 13.sp, fontWeight = FontWeight.SemiBold),
            )
            StillSegmentedGroup(
                options = PlayerFitMode.entries,
                selected = fitMode,
                labelOf = { it.label },
                onSelect = onSelectFit,
            )

            MenuGroup {
                actionRows.forEachIndexed { index, (icon, title, valueAndClick) ->
                    SheetActionSummaryRow(
                        icon = icon,
                        title = title,
                        value = valueAndClick.first,
                        index = index,
                        count = actionRows.size,
                        onClick = valueAndClick.second,
                    )
                }
            }
        }
    }
}

@Composable
private fun PlayerSubtitleStyleSheet(
    style: SubtitleStyleConfig,
    engineState: SubtitleEngineAppliedState? = null,
    onChange: (SubtitleStyleConfig) -> Unit,
    onDismiss: () -> Unit,
) {
    // The live engine remains visible above the portrait sheet or beside the landscape sheet.
    PlayerSheet(onDismiss = onDismiss, portraitHeightFraction = 0.53f, scrimAlpha = 0.12f) {
        SheetHeader("Subtitle Studio", onDismiss)
        Column(
            Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState()),
        ) {
            SubtitleStudioControls(style, onChange, engineState)
        }
    }
}

@Composable
private fun StudioSection(title: String, content: @Composable () -> Unit) {
    val palette = LocalStillPalette.current
    Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
        BasicText(title, style = TextStyle(
            fontFamily = StillTitleFont, color = palette.ink, fontSize = 13.sp, fontWeight = FontWeight.Bold,
        ))
        content()
    }
}

@Composable
private fun StudioPanel(index: Int, count: Int, content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxWidth()
            .clip(stillGroupedItemShape(index, count))
            .background(LocalStillPalette.current.surface)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        content()
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SubtitleStudioControls(
    style: SubtitleStyleConfig,
    onChange: (SubtitleStyleConfig) -> Unit,
    engineState: SubtitleEngineAppliedState? = null,
) {
    val palette = LocalStillPalette.current
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        if (engineState != null) {
            val tone = if (engineState.verified) StillStatusTone.Positive else StillStatusTone.Error
            val statusDetail = buildString {
                append(engineState.engine.label)
                append(" · sub-ass-override=")
                append(engineState.overrideMode)
                append(" · ")
                append(engineState.fontFamily)
                if (engineState.rejectedProperties.isNotEmpty()) {
                    append(" · rejected: ")
                    append(engineState.rejectedProperties.joinToString(", "))
                }
            }
            StillBanner(
                title = if (engineState.verified) "Engine styling verified" else "Engine style mismatch",
                subtitle = statusDetail,
                icon = if (engineState.verified) AlphaIcon.CheckCircle else AlphaIcon.Error,
                tone = tone,
            )
        }

        StudioSection("Style presets") {
            StudioPanel(0, 1) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    SubtitleStudioPreset.entries.forEach { preset ->
                        // Preserve track-selection & override toggles independently of visual presets.
                        val applied = preset.style.copy(
                            font = style.font,
                            autoPairForcedSigns = style.autoPairForcedSigns,
                            autoSelectAssSubtitles = style.autoSelectAssSubtitles,
                            overrideAssStyles = style.overrideAssStyles,
                            delayMs = style.delayMs,
                        )
                        SheetPillButton(preset.label, selected = style == applied) { onChange(applied) }
                    }
                }
            }
        }

        StudioSection("Typography & placement") {
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                StudioPanel(0, 6) {
                    BasicText("Font family", style = TextStyle(fontFamily = StillTitleFont, color = palette.ink, fontSize = 14.sp, fontWeight = FontWeight.SemiBold))
                    StillSegmentedGroup(
                        options = SubtitleFontPreset.entries,
                        selected = style.font,
                        labelOf = { it.label },
                        onSelect = { onChange(style.copy(font = it)) },
                    )
                }
                StudioPanel(1, 6) {
                    SubtitleStudioSlider("Font size", style.fontScale, 0.7f..1.6f) { onChange(style.copy(fontScale = it)) }
                }
                StudioPanel(2, 6) {
                    SubtitleStudioSlider("Background opacity", style.boxOpacity, 0f..1f) { onChange(style.copy(boxOpacity = it)) }
                }
                StudioPanel(3, 6) {
                    SubtitleStudioSlider("Bottom margin", style.bottomMargin, 0f..0.25f) { onChange(style.copy(bottomMargin = it)) }
                }
                StudioPanel(4, 6) {
                    BasicText("Text color", style = TextStyle(fontFamily = StillTitleFont, color = palette.ink, fontSize = 14.sp, fontWeight = FontWeight.SemiBold))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        SubtitleColorPreset.entries.forEach { color ->
                            val swatchColor = Color(color.argb)
                            val isSelected = style.color == color
                            val swatchShape = if (isSelected) RoundedCornerShape(11.dp) else CircleShape
                            Box(
                                Modifier.size(48.dp)
                                    .semantics { contentDescription = color.label; selected = isSelected }
                                    .clickable(role = Role.RadioButton) { onChange(style.copy(color = color)) },
                                contentAlignment = Alignment.Center,
                            ) {
                                Box(
                                    Modifier.size(34.dp).clip(swatchShape).background(swatchColor)
                                        .border(if (isSelected) 2.dp else 1.dp, if (isSelected) palette.ink else palette.borderStrong, swatchShape),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    if (isSelected) StillIcon(AlphaIcon.Check, resolveAccessibleOnAccent(swatchColor), Modifier.size(17.dp))
                                }
                            }
                        }
                    }
                }
                StudioPanel(5, 6) {
                    BasicText("Edge treatment", style = TextStyle(fontFamily = StillTitleFont, color = palette.ink, fontSize = 14.sp, fontWeight = FontWeight.SemiBold))
                    StillSegmentedGroup(
                        options = SubtitleEdgePreset.entries.filter { it != SubtitleEdgePreset.BackgroundBox },
                        selected = style.edge,
                        labelOf = { it.label },
                        onSelect = { onChange(style.copy(edge = it)) },
                    )
                }
            }
        }

        StudioSection("Tracks & synchronization") {
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                StudioPanel(0, 4) {
                    StillSwitchRow(
                        "Auto-select ASS subtitles",
                        checked = style.autoSelectAssSubtitles,
                        subtitle = "Off by default. Manual ASS/SSA selection stays available.",
                        grouped = true,
                        onCheckedChange = { onChange(style.copy(autoSelectAssSubtitles = it)) },
                    )
                }
                StudioPanel(1, 4) {
                    StillSwitchRow(
                        "Override ASS styles",
                        checked = style.overrideAssStyles,
                        subtitle = "On by default. Applies Studio font, size, color, outline, box & margin while keeping signs.",
                        grouped = true,
                        onCheckedChange = { onChange(style.copy(overrideAssStyles = it)) },
                    )
                }
                StudioPanel(2, 4) {
                    StillSwitchRow(
                        "Auto-pair forced signs",
                        checked = style.autoPairForcedSigns,
                        subtitle = "Pairs signs with dialogue in Spyou-MPV",
                        grouped = true,
                        onCheckedChange = { onChange(style.copy(autoPairForcedSigns = it)) },
                    )
                }
                StudioPanel(3, 4) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                            BasicText("Delay", style = TextStyle(fontFamily = StillTitleFont, color = palette.ink, fontSize = 14.sp, fontWeight = FontWeight.SemiBold))
                            BasicText(
                                "${style.delayMs} ms",
                                style = TextStyle(fontFamily = StillTitleFont, color = palette.accent, fontSize = 12.5.sp, fontWeight = FontWeight.Bold, fontFeatureSettings = "tnum"),
                            )
                        }
                        SheetPillButton(
                            "−50 ms",
                            false,
                            shape = RoundedCornerShape(topStart = 22.dp, bottomStart = 22.dp, topEnd = 8.dp, bottomEnd = 8.dp),
                        ) { onChange(style.copy(delayMs = (style.delayMs - 50).coerceAtLeast(-5000))) }
                        SheetPillButton(
                            "+50 ms",
                            false,
                            shape = RoundedCornerShape(topStart = 8.dp, bottomStart = 8.dp, topEnd = 22.dp, bottomEnd = 22.dp),
                        ) { onChange(style.copy(delayMs = (style.delayMs + 50).coerceAtMost(5000))) }
                    }
                }
            }
        }
    }
}

@Composable
private fun SubtitleStudioSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onChange: (Float) -> Unit,
) {
    val palette = LocalStillPalette.current
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        BasicText(label, style = TextStyle(fontFamily = StillTitleFont, color = palette.ink, fontSize = 14.sp, fontWeight = FontWeight.SemiBold))
        BasicText("${(value * 100).roundToInt()}%", style = TextStyle(fontFamily = StillTitleFont, color = palette.accent, fontSize = 13.sp, fontWeight = FontWeight.Bold, fontFeatureSettings = "tnum"))
    }
    StillExpressiveSlider(
        value = value,
        valueRange = range,
        onValueChange = onChange,
        modifier = Modifier.fillMaxWidth().semantics { contentDescription = label },
    )
}

@Composable
private fun SheetActionSummaryRow(
    icon: AlphaIcon,
    title: String,
    value: String,
    index: Int = 0,
    count: Int = 1,
    onClick: () -> Unit,
) {
    MenuRow(
        title = title,
        subtitle = value.takeIf { it.isNotBlank() },
        icon = icon,
        index = index,
        count = count,
        onClick = onClick,
        minHeight = 54.dp,
        trailing = { StillIcon(AlphaIcon.Right, LocalStillPalette.current.muted, Modifier.size(18.dp)) },
    )
}

@Composable
internal fun PlayerQualitySheet(
    snapshot: PlayerPlaybackSnapshot,
    @Suppress("UNUSED_PARAMETER") blur: Boolean,
    onSelectAuto: () -> Unit,
    onSelectQuality: (PlayerQualityOption) -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = LocalStillPalette.current
    val anyManualSelected = snapshot.qualityOptions.any { it.selected }
    val totalCount = 1 + snapshot.qualityOptions.size
    PlayerSheet(onDismiss = onDismiss) {
        SheetHeader("Video quality", onDismiss)
        Column(
            Modifier
                .fillMaxWidth()
                .weight(1f, fill = false)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            TrackOptionRow(
                label = "Auto",
                detail = "Adaptive bitrate based on connection",
                selected = !anyManualSelected,
                leadingIcon = AlphaIcon.HighQuality,
                index = 0,
                count = totalCount,
                onClick = onSelectAuto,
            )
            if (snapshot.qualityOptions.isEmpty()) {
                BasicText(
                    text = "Only one stream quality is available for this video.",
                    modifier = Modifier.padding(vertical = 12.dp),
                    style = StillTextStyles.description.copy(color = palette.muted, fontSize = 13.5.sp),
                )
            } else {
                snapshot.qualityOptions.forEachIndexed { idx, option ->
                    val detail = listOfNotNull(
                        option.heightPx.takeIf { it > 0 }?.let { "${it}p" },
                        option.bitrateBps.takeIf { it > 0 }?.let { "${it / 1000} kbps" },
                    ).joinToString(" · ").takeIf { it.isNotEmpty() }
                    TrackOptionRow(
                        label = option.label,
                        detail = detail,
                        selected = option.selected,
                        leadingIcon = AlphaIcon.HighQuality,
                        index = idx + 1,
                        count = totalCount,
                        onClick = { onSelectQuality(option) },
                    )
                }
            }
        }
    }
}

@Composable
internal fun PlayerEngineSheet(
    activeEngine: PlayerEngineKind,
    decoderName: String?,
    mpvAvailable: Boolean,
    @Suppress("UNUSED_PARAMETER") blur: Boolean,
    onSelectEngine: (PlayerEngineKind) -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = LocalStillPalette.current
    val availableEngines = if (mpvAvailable) {
        listOf(PlayerEngineKind.Media3, PlayerEngineKind.LibMpv)
    } else {
        listOf(PlayerEngineKind.Media3)
    }
    PlayerSheet(onDismiss = onDismiss) {
        SheetHeader("Playback engine", onDismiss)
        if (availableEngines.size > 1) {
            StillSegmentedGroup(
                options = availableEngines,
                selected = activeEngine,
                labelOf = { it.label },
                onSelect = onSelectEngine,
            )
        }
        Column(
            Modifier
                .fillMaxWidth()
                .weight(1f, fill = false)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            TrackOptionRow(
                label = PlayerEngineKind.Media3.label,
                detail = decoderName?.takeIf { activeEngine == PlayerEngineKind.Media3 }
                    ?: "Default hardware-accelerated player",
                selected = activeEngine == PlayerEngineKind.Media3,
                leadingIcon = AlphaIcon.Tune,
                index = 0,
                count = availableEngines.size,
                onClick = { onSelectEngine(PlayerEngineKind.Media3) },
            )
            if (mpvAvailable) {
                TrackOptionRow(
                    label = PlayerEngineKind.LibMpv.label,
                    detail = decoderName?.takeIf { activeEngine == PlayerEngineKind.LibMpv }
                        ?: "Spyou-MPV backend for ASS and MKV playback",
                    selected = activeEngine == PlayerEngineKind.LibMpv,
                    leadingIcon = AlphaIcon.Tune,
                    index = 1,
                    count = availableEngines.size,
                    onClick = { onSelectEngine(PlayerEngineKind.LibMpv) },
                )
            } else {
                BasicText(
                    text = "Native libmpv compatibility engine is not packaged in this build.",
                    modifier = Modifier.padding(top = 10.dp),
                    style = StillTextStyles.description.copy(color = palette.muted, fontSize = 12.5.sp),
                )
            }
        }
    }
}

@Composable
internal fun PlayerTracksSheet(
    activeKind: PlayerTrackKind,
    snapshot: PlayerPlaybackSnapshot,
    blur: Boolean,
    onSelectKind: (PlayerTrackKind) -> Unit,
    onSelectTrack: (PlayerTrackOption) -> Unit,
    onDisableText: () -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = LocalStillPalette.current
    PlayerSheet(onDismiss = onDismiss) {
        SheetHeader("Audio and subtitles", onDismiss)
        StillSegmentedGroup(
            options = PlayerTrackKind.entries,
            selected = activeKind,
            labelOf = { it.label },
            onSelect = onSelectKind,
        )
        Column(
            Modifier
                .fillMaxWidth()
                .weight(1f, fill = false)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            when (activeKind) {
                PlayerTrackKind.Text -> {
                    TrackOptionRow(
                        label = "Off",
                        detail = "Hide subtitles",
                        selected = snapshot.textDisabled,
                        leadingIcon = AlphaIcon.SubtitlesOff,
                        count = snapshot.textTracks.size + 1,
                        onClick = onDisableText,
                    )
                    if (snapshot.textTracks.isEmpty()) {
                        BasicText(
                            text = "No subtitle tracks available.",
                            modifier = Modifier.padding(vertical = 12.dp),
                            style = TextStyle(color = palette.muted, fontSize = 14.sp),
                        )
                    } else {
                        snapshot.textTracks.forEachIndexed { index, option ->
                            TrackOptionRow(
                                label = option.label,
                                detail = listOfNotNull(
                                    option.language?.takeIf { !it.equals(option.label, ignoreCase = true) },
                                    option.subtitleRole.badge.takeIf(String::isNotBlank),
                                ).joinToString(" · ").takeIf(String::isNotBlank),
                                selected = option.selected,
                                index = index + 1,
                                count = snapshot.textTracks.size + 1,
                                forced = option.subtitleRole == SubtitleTrackRole.Forced ||
                                    option.subtitleRole == SubtitleTrackRole.SignsAndSongs,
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
                            style = TextStyle(color = palette.muted, fontSize = 14.sp),
                        )
                    } else {
                        snapshot.audioTracks.forEachIndexed { index, option ->
                            TrackOptionRow(
                                label = option.label,
                                detail = option.language?.takeIf { !it.equals(option.label, ignoreCase = true) },
                                selected = option.selected,
                                index = index,
                                count = snapshot.audioTracks.size,
                                leadingIcon = AlphaIcon.VolumeUp,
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
    leadingIcon: AlphaIcon = AlphaIcon.Captions,
    index: Int = 0,
    count: Int = 1,
    forced: Boolean = false,
    onClick: () -> Unit,
) {
    val palette = LocalStillPalette.current
    val forcedTint = StillForcedSubtitleAccent.takeIf { forced && palette.isDark }
    MenuRow(
        title = label,
        subtitle = detail,
        icon = leadingIcon,
        index = index,
        count = count,
        selected = selected,
        minHeight = 54.dp,
        onClick = onClick,
        trailing = if (forcedTint != null && !selected) {
            { StillIcon(AlphaIcon.Captions, forcedTint, Modifier.size(16.dp)) }
        } else {
            null
        },
    )
}

@Composable
internal fun PlayerEpisodesSheet(
    episodes: List<BrowserEpisodeItem>,
    currentIndex: Int,
    blur: Boolean,
    onSelectEpisode: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val ranges = remember(episodes.size) { buildEpisodeRanges(episodes.size) }
    var selectedRange by remember(episodes.size, currentIndex) {
        mutableIntStateOf((currentIndex / EPISODE_RANGE_SIZE).coerceIn(0, (ranges.size - 1).coerceAtLeast(0)))
    }
    var descending by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()

    val visibleIndices = remember(episodes.size, ranges, selectedRange, descending) {
        val base = if (ranges.isNotEmpty()) {
            val safe = ranges[selectedRange.coerceIn(0, ranges.lastIndex)]
            ((safe.first - 1) until safe.last).toList()
        } else {
            episodes.indices.toList()
        }
        if (descending) base.asReversed() else base
    }

    PlayerSheet(onDismiss = onDismiss) {
        SheetHeader("Episodes", onDismiss)
        EpisodeBrowserToolbar(
            episodeCount = episodes.size,
            descending = descending,
            onToggleSort = { descending = !descending },
            currentEpisodeNumber = episodes.getOrNull(currentIndex)?.let {
                it.number.takeIf { num -> num > 0 } ?: (currentIndex + 1)
            },
            onJumpToCurrent = {
                val targetRange = if (ranges.isNotEmpty()) {
                    (currentIndex / EPISODE_RANGE_SIZE).coerceIn(0, ranges.lastIndex)
                } else {
                    0
                }
                selectedRange = targetRange
                val rangeIndices = if (ranges.isNotEmpty()) {
                    val safe = ranges[targetRange]
                    ((safe.first - 1) until safe.last).toList()
                } else {
                    episodes.indices.toList()
                }
                val ordered = if (descending) rangeIndices.asReversed() else rangeIndices
                val targetPos = ordered.indexOf(currentIndex)
                if (targetPos >= 0) {
                    scope.launch { listState.animateScrollToItem(targetPos) }
                }
            },
        )
        if (ranges.isNotEmpty()) {
            EpisodeRangeSelector(
                ranges = ranges,
                selectedIndex = selectedRange.coerceIn(0, ranges.lastIndex),
                onSelect = { selectedRange = it },
                horizontalPadding = PaddingValues(horizontal = 0.dp),
            )
        }
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f, fill = false),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            itemsIndexed(visibleIndices, key = { _, idx -> episodes.getOrNull(idx)?.key ?: "ep-$idx" }) { groupIndex, idx ->
                val item = episodes.getOrNull(idx) ?: return@itemsIndexed
                EpisodeBrowserRow(
                    item = if (item.number > 0) item else item.copy(number = idx + 1),
                    onClick = { onSelectEpisode(idx) },
                    groupIndex = groupIndex,
                    groupSize = visibleIndices.size,
                )
            }
        }
    }
}
