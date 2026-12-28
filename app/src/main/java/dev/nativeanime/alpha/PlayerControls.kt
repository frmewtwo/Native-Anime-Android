package dev.nativeanime.alpha

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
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
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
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
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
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

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun PlayerControlsOverlay(
    transport: PlayerTransport,
    animeTitle: String,
    titleLogo: String? = null,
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
) {
    val context = LocalContext.current
    val subtitleStyle = LocalStillPlaybackPreferences.current.subtitleStyle
    val preferences = remember(context.applicationContext) { StillPreferencesStore.get(context.applicationContext) }
    val palette = LocalStillPalette.current
    val hapticsEnabled = LocalStillHapticsEnabled.current
    val haptics = LocalHapticFeedback.current
    val effectiveMotion = LocalStillMotionEnabled.current

    val snapshot = transport.snapshot
    val videoReady = snapshot.firstFrameRendered || snapshot.videoOutputReady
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

    BackHandler(enabled = activeSheet != null) {
        activeSheet = null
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
    val isSmokeBuild = remember(context) { context.packageName.endsWith(".smoke") }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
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
            },
    ) {
        val compact = !isFullscreen || maxWidth < 560.dp
        val narrow = maxWidth < 360.dp
        val inlineFooter = isFullscreen && maxWidth >= 640.dp
        val chromeVerticalPadding = if (compact) 10.dp else 8.dp
        val chromeDensity = LocalDensity.current
        val footerBottomPx = WindowInsets.safeDrawing.getBottom(chromeDensity) +
            with(chromeDensity) { (chromeVerticalPadding + 8.dp).roundToPx() }
        var footerHeightPx by remember { mutableIntStateOf(0) }
        SideEffect {
            onSubtitleClearanceChanged(if (chromeVisible && footerHeightPx > 0) footerHeightPx + footerBottomPx else 0)
        }
        val edgePadding: Dp = when {
            narrow -> 10.dp
            compact -> 14.dp
            else -> 22.dp
        }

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

        AnimatedVisibility(
            visible = chromeVisible,
            enter = if (effectiveMotion) fadeIn(tween(220)) else EnterTransition.None,
            exit = if (effectiveMotion) fadeOut(tween(180)) else ExitTransition.None,
        ) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            0f to Color(0xB8000000),
                            0.28f to Color.Transparent,
                            0.62f to Color.Transparent,
                            1f to Color(0xD4000000),
                        ),
                    ),
            )
        }

        Box(
            Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .padding(horizontal = edgePadding, vertical = chromeVerticalPadding),
        ) {
            // Keep title and source controls within the display cutout insets.
            AnimatedVisibility(
                visible = chromeVisible,
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.TopCenter),
                enter = if (effectiveMotion) {
                    fadeIn(tween(200)) + slideInVertically(
                        animationSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow),
                    ) { -it / 3 }
                } else {
                    EnterTransition.None
                },
                exit = if (effectiveMotion) {
                    fadeOut(tween(150)) + slideOutVertically(animationSpec = tween(150)) { -it / 3 }
                } else {
                    ExitTransition.None
                },
            ) {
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
                            description = "Back",
                            onClick = onBack,
                        ) {
                            StillIcon(AlphaIcon.Back, PlayerInk, Modifier.size(22.dp))
                        }

                        val displayEpNum = episode.number.takeIf { it > 0 } ?: (currentIndex + 1)
                        val primaryHeading = animeTitle.ifBlank { episode.title }
                        val secondarySub = if (animeTitle.isNotBlank() && !animeTitle.equals(episode.title, ignoreCase = true)) {
                            "Episode $displayEpNum · ${episode.title}"
                        } else {
                            "Episode $displayEpNum of ${episodes.size}"
                        }

                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            HeroTitle(
                                title = primaryHeading,
                                logo = titleLogo,
                                logoModifier = Modifier.widthIn(max = 180.dp).height(28.dp),
                                surface = TitleArtworkSurface.Featured,
                            ) { title ->
                                BasicText(
                                    text = title,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    style = TextStyle(
                                        color = PlayerInk,
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    ),
                                )
                            }
                            BasicText(
                                text = if (compact && currentSource != null) {
                                    "Episode $displayEpNum · ${currentSource.providerName}"
                                } else secondarySub,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = TextStyle(color = PlayerMuted, fontSize = 12.sp),
                            )
                        }

                        if (hasSources && !compact && currentSource != null) {
                            TopPillButton(
                                icon = AlphaIcon.Layers,
                                label = currentSource.providerName,
                                description = "Sources",
                                onClick = onOpenSources,
                            )
                        } else if (hasSources) {
                            RoundIconButton(description = "Sources", onClick = onOpenSources) {
                                StillIcon(AlphaIcon.Layers, PlayerInk, Modifier.size(20.dp))
                            }
                        }

                        RoundIconButton(
                            description = "Options",
                            onClick = {
                                onUserInteraction()
                                activeSheet = PlayerSheetRoute.Options
                            },
                        ) {
                            StillIcon(AlphaIcon.Tune, PlayerInk, Modifier.size(21.dp))
                        }
                    }
                }
            }

            // Double-tap seek ripple/pill overlays (-Ns left / +Ns right).
            AnimatedVisibility(
                visible = seekSide == -1,
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .padding(start = if (compact) 16.dp else 44.dp),
                enter = if (effectiveMotion) {
                    fadeIn(tween(130)) + scaleIn(
                        initialScale = 0.84f,
                        animationSpec = StillMotion.spatialFast,
                    )
                } else {
                    EnterTransition.None
                },
                exit = if (effectiveMotion) fadeOut(tween(180)) else ExitTransition.None,
            ) {
                SeekFeedbackPill(icon = AlphaIcon.Rewind, label = "-${accumulatedSeekSec}s")
            }

            AnimatedVisibility(
                visible = seekSide == 1,
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .padding(end = if (compact) 16.dp else 44.dp),
                enter = if (effectiveMotion) {
                    fadeIn(tween(130)) + scaleIn(
                        initialScale = 0.84f,
                        animationSpec = StillMotion.spatialFast,
                    )
                } else {
                    EnterTransition.None
                },
                exit = if (effectiveMotion) fadeOut(tween(180)) else ExitTransition.None,
            ) {
                SeekFeedbackPill(icon = AlphaIcon.Forward, label = "+${accumulatedSeekSec}s")
            }

            // Vertical Brightness (left) and Volume (right) HUD indicator bars.
            AnimatedVisibility(
                visible = hudSide == -1,
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .padding(start = 6.dp),
                enter = if (effectiveMotion) fadeIn(tween(120)) else EnterTransition.None,
                exit = if (effectiveMotion) fadeOut(tween(180)) else ExitTransition.None,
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
                enter = if (effectiveMotion) fadeIn(tween(120)) else EnterTransition.None,
                exit = if (effectiveMotion) fadeOut(tween(180)) else ExitTransition.None,
            ) {
                VerticalGestureHudBar(
                    icon = AlphaIcon.VolumeUp,
                    fraction = hudFraction,
                    label = "${(hudFraction * 100).roundToInt()}%",
                )
            }

            // Center state (error / loading / Play-Pause + seek buttons).
            val isBuffering = snapshot.state == PlayerPlaybackState.Buffering
            val showStandaloneStatus = !chromeVisible &&
                !locked && !modalOpen &&
                snapshot.errorMessage == null &&
                (!videoReady || isBuffering)

            Box(
                Modifier
                    .fillMaxWidth()
                    .align(Alignment.Center),
                contentAlignment = Alignment.Center,
            ) {
                AnimatedVisibility(
                    visible = snapshot.errorMessage != null && !modalOpen && !locked,
                    enter = if (effectiveMotion) fadeIn(tween(180)) + scaleIn(initialScale = 0.94f) else EnterTransition.None,
                    exit = if (effectiveMotion) fadeOut(tween(140)) else ExitTransition.None,
                ) {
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

                AnimatedVisibility(
                    visible = chromeVisible && snapshot.errorMessage == null,
                    enter = if (effectiveMotion) {
                        fadeIn(tween(200)) + scaleIn(
                            initialScale = 0.92f,
                            animationSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow),
                        )
                    } else {
                        EnterTransition.None
                    },
                    exit = if (effectiveMotion) {
                        fadeOut(tween(150)) + scaleOut(targetScale = 0.94f, animationSpec = tween(150))
                    } else {
                        ExitTransition.None
                    },
                ) {
                    val playInteraction = remember { MutableInteractionSource() }
                    val playSpring = if (effectiveMotion) StillMotion.dpSpatial else tween<Dp>(0)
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
                        AnimatedVisibility(
                            visible = !videoReady || isBuffering || snapshot.state == PlayerPlaybackState.Ended,
                            enter = if (effectiveMotion) fadeIn(tween(160)) else EnterTransition.None,
                            exit = if (effectiveMotion) fadeOut(tween(160)) else ExitTransition.None,
                        ) {
                            val message = when {
                                snapshot.state == PlayerPlaybackState.Ended -> "Episode ended"
                                !snapshot.loadingStage.isNullOrBlank() -> snapshot.loadingStage
                                isBuffering && videoReady -> "Buffering"
                                else -> "Preparing video"
                            }
                            PlayerStatusBadge(
                                text = message,
                                showSpinner = snapshot.state != PlayerPlaybackState.Ended,
                            )
                        }

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(if (compact) 20.dp else 36.dp),
                        ) {
                            Box(
                                modifier = Modifier.alpha(if (snapshot.seekable) 1f else 0.35f),
                            ) {
                                SeekStepButton(
                                    label = "-${safeSeekSec}s",
                                    description = "Rewind $safeSeekSec seconds",
                                    icon = AlphaIcon.Rewind,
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
                                modifier = Modifier
                                    .size(playWidth, playHeight)
                                    .stillSpringPress(playInteraction, pressedScale = 0.90f)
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
                                            (fadeIn(tween(120)) + scaleIn(initialScale = 0.84f)) togetherWith
                                                (fadeOut(tween(90)) + scaleOut(targetScale = 0.84f))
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

                            Box(
                                modifier = Modifier.alpha(if (snapshot.seekable) 1f else 0.35f),
                            ) {
                                SeekStepButton(
                                    label = "+${safeSeekSec}s",
                                    description = "Forward $safeSeekSec seconds",
                                    icon = AlphaIcon.Forward,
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

                AnimatedVisibility(
                    visible = showStandaloneStatus,
                    enter = if (effectiveMotion) fadeIn(tween(180)) else EnterTransition.None,
                    exit = if (effectiveMotion) fadeOut(tween(150)) else ExitTransition.None,
                ) {
                    val message = when {
                        snapshot.state == PlayerPlaybackState.Ended -> "Episode ended"
                        !snapshot.loadingStage.isNullOrBlank() -> snapshot.loadingStage
                        videoReady -> "Buffering…"
                        else -> "Preparing video"
                    }
                    PlayerStatusBadge(
                        text = message,
                        showSpinner = snapshot.state != PlayerPlaybackState.Ended,
                    )
                }
            }

            // Ephemeral feedback pill positioned cleanly between center and bottom controls.
            AnimatedVisibility(
                visible = visibleFeedback != null && hudSide == 0,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = if (locked) 68.dp else 132.dp),
                enter = if (effectiveMotion) {
                    fadeIn(tween(150)) + scaleIn(initialScale = 0.92f, animationSpec = StillMotion.spatialFast)
                } else {
                    EnterTransition.None
                },
                exit = if (effectiveMotion) fadeOut(tween(180)) else ExitTransition.None,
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

            // Bottom lock-only button when locked.
            AnimatedVisibility(
                visible = locked,
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.BottomStart),
                enter = if (effectiveMotion) {
                    fadeIn(tween(180)) + slideInVertically { it / 3 }
                } else {
                    EnterTransition.None
                },
                exit = if (effectiveMotion) {
                    fadeOut(tween(140)) + slideOutVertically { it / 3 }
                } else {
                    ExitTransition.None
                },
            ) {
                Row(
                    Modifier.fillMaxWidth(),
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
                        icon = { StillIcon(AlphaIcon.Unlock, palette.accent, Modifier.size(20.dp)) },
                    )
                }
            }

            // Bottom timeline + tools row when unlocked and controls visible.
            AnimatedVisibility(
                visible = chromeVisible,
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.BottomCenter),
                enter = if (effectiveMotion) {
                    fadeIn(tween(200)) + slideInVertically(
                        animationSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow),
                    ) { it / 3 }
                } else {
                    EnterTransition.None
                },
                exit = if (effectiveMotion) {
                    fadeOut(tween(150)) + slideOutVertically(animationSpec = tween(150)) { it / 3 }
                } else {
                    ExitTransition.None
                },
            ) {
                val timeline: @Composable () -> Unit = {
                    key(timelineKey) {
                        PlayerTimeline(
                            positionMs = transport.positionMs,
                            bufferedPositionMs = transport.bufferedPositionMs,
                            durationMs = snapshot.durationMs,
                            seekable = snapshot.seekable,
                            isPlaying = snapshot.isPlaying && snapshot.state == PlayerPlaybackState.Ready,
                            controlsVisible = chromeVisible,
                            onScrubbingChanged = onScrubbingChanged,
                            onSeek = { target ->
                                onUserInteraction()
                                transport.seekTo(target)
                                onFeedback("Seek to ${formatPlayerTime(target)}")
                            },
                        )
                    }
                }
                val openTracks: () -> Unit = {
                    onUserInteraction()
                    tracksKind = PlayerTrackKind.Audio
                    activeSheet = PlayerSheetRoute.Tracks
                }
                val openEpisodes: () -> Unit = {
                    onUserInteraction()
                    activeSheet = PlayerSheetRoute.Episodes
                }
                fun open(route: PlayerSheetRoute) {
                    onUserInteraction()
                    activeSheet = route
                }
                val fullscreenLabel = if (isFullscreen) "Exit fullscreen" else "Fullscreen"
                val fullscreenIcon = if (isFullscreen) AlphaIcon.FullscreenExit else AlphaIcon.Fullscreen
                val leftTools: @Composable RowScope.() -> Unit = {
                    CompactToolButton("Episodes", AlphaIcon.List, Modifier.weight(1f), onClick = openEpisodes)
                    CompactToolButton("Audio and subtitles", AlphaIcon.Captions, Modifier.weight(1f), onClick = openTracks)
                    CompactToolButton("Subtitle appearance", AlphaIcon.Palette, Modifier.weight(1f)) {
                        styleReturnRoute = null
                        open(PlayerSheetRoute.SubtitleStyle)
                    }
                    if (inlineFooter) {
                        CompactToolButton("Engine and quality", AlphaIcon.HighQuality, Modifier.weight(1f)) {
                            open(PlayerSheetRoute.Options)
                        }
                    }
                }
                val rightTools: @Composable RowScope.() -> Unit = {
                    if (inlineFooter) {
                        CompactToolButton("Speed", AlphaIcon.Speed, Modifier.weight(1f)) { open(PlayerSheetRoute.Speed) }
                        CompactToolButton("Screen fit", AlphaIcon.FitScreen, Modifier.weight(1f)) { open(PlayerSheetRoute.Fit) }
                    } else {
                        CompactToolButton("Playback options", AlphaIcon.HighQuality, Modifier.weight(1f)) {
                            open(PlayerSheetRoute.Options)
                        }
                    }
                    if (hasNext) {
                        CompactToolButton("Next", AlphaIcon.Next, Modifier.weight(1f)) { onSelectEpisode(currentIndex + 1) }
                    }
                    CompactToolButton(fullscreenLabel, fullscreenIcon, Modifier.weight(1f), onClick = onToggleFullscreen)
                }

                if (inlineFooter) {
                    // Share the dock height with the timeline to leave more room for subtitles.
                    Row(
                        Modifier.fillMaxWidth().onSizeChanged { footerHeightPx = it.height },
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        PlayerToolDock(Modifier.width(200.dp), leftTools)
                        Box(Modifier.weight(1f)) { timeline() }
                        PlayerToolDock(Modifier.width(200.dp), rightTools)
                    }
                } else {
                    Column(
                        Modifier.fillMaxWidth().onSizeChanged { footerHeightPx = it.height },
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        timeline()
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            PlayerToolDock(Modifier.weight(1f), leftTools)
                            PlayerToolDock(Modifier.weight(1f), rightTools)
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
    onScrubbingChanged: (Boolean) -> Unit,
    onSeek: (Long) -> Unit,
) {
    val palette = LocalStillPalette.current
    val motion = LocalStillMotionEnabled.current
    var scrubbingFraction by remember { mutableStateOf<Float?>(null) }
    var showRemaining by remember { mutableStateOf(false) }
    var trackWidthPx by remember { mutableIntStateOf(1) }
    val enabled = seekable && durationMs > 0L
    val range = maxOf(1L, durationMs).toFloat()
    val displayedMs = ((scrubbingFraction?.let { it * range }) ?: positionMs.longValue.toFloat())
        .coerceIn(0f, range)
    val playedFraction = if (durationMs > 0L) (displayedMs / range).coerceIn(0f, 1f) else 0f
    val bufferedFraction = if (durationMs > 0L) {
        (bufferedPositionMs.longValue.toFloat() / range).coerceIn(0f, 1f)
    } else {
        0f
    }
    val animateWave = isPlaying && motion && controlsVisible && scrubbingFraction == null && enabled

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
        animationSpec = if (motion) StillMotion.effectsFast else tween(0),
        label = "Timeline wave amplitude",
    )
    val density = LocalDensity.current
    val waveStroke = remember(density) {
        Stroke(width = with(density) { 4.dp.toPx() }, cap = StrokeCap.Round, join = StrokeJoin.Round)
    }

    val wavePath = remember { Path() }
    val remainingText = if (showRemaining && durationMs > 0L) {
        "-" + formatPlayerTime((durationMs - displayedMs.toLong()).coerceAtLeast(0L))
    } else if (durationMs > 0L) {
        formatPlayerTime(durationMs)
    } else {
        "--:--"
    }

    Box(Modifier.fillMaxWidth()) {
        // Scrubbing tooltip pill anchored dynamically above the thumb.
        val activeScrub = scrubbingFraction
        if (activeScrub != null && durationMs > 0L) {
            val density = LocalDensity.current
            val tooltipHalfPx = with(density) { 28.dp.roundToPx() }
            val thumbCenterPx = (trackWidthPx * activeScrub).roundToInt()
            val clampedX = (thumbCenterPx - tooltipHalfPx).coerceIn(0, (trackWidthPx - tooltipHalfPx * 2).coerceAtLeast(0))
            Box(
                modifier = Modifier
                    .offset { IntOffset(clampedX + with(density) { 36.dp.roundToPx() }, -with(density) { 34.dp.roundToPx() }) }
                    .clip(RoundedCornerShape(10.dp))
                    .background(PlayerFeedbackFill)
                    .border(1.dp, palette.accent.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
                    .padding(horizontal = 10.dp, vertical = 4.dp),
            ) {
                BasicText(
                    text = formatPlayerTime(displayedMs.toLong()),
                    style = TextStyle(
                        color = PlayerInk,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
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
                text = formatPlayerTime(displayedMs.toLong()),
                modifier = Modifier.clearAndSetSemantics {
                    contentDescription = "Playback position " + formatPlayerTime(displayedMs.toLong())
                },
                style = TextStyle(
                    color = PlayerInk,
                    fontSize = 12.sp,
                    fontWeight = if (scrubbingFraction != null) FontWeight.SemiBold else FontWeight.Medium,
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
                                scrubbingFraction = (offset.x / trackWidthPx.toFloat()).coerceIn(0f, 1f)
                            },
                            onDragCancel = {
                                scrubbingFraction = null
                                onScrubbingChanged(false)
                            },
                            onDragEnd = {
                                scrubbingFraction?.let { onSeek((it * durationMs).toLong()) }
                                scrubbingFraction = null
                                onScrubbingChanged(false)
                            },
                            onHorizontalDrag = { change, _ ->
                                change.consume()
                                scrubbingFraction = (change.position.x / trackWidthPx.toFloat()).coerceIn(0f, 1f)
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

                    // Unplayed remaining track
                    val inactiveColor = if (enabled) Color(0x4DE8EFEF) else Color(0x2EAEB8BB)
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
                            color = palette.accent.copy(alpha = 0.42f),
                            topLeft = Offset(inactiveStart, cy - trackH / 2f),
                            size = Size(bufferedX - inactiveStart, trackH),
                            cornerRadius = corner,
                        )
                    }

                    // Played wavy track (smoothly flattens when paused / scrubbing / hidden / reduced motion)
                    val playedEnd = (thumbX - gap).coerceAtLeast(0f)
                    if (playedEnd > 0f) {
                        val activeColor = if (enabled) palette.accent else Color(0x66AEB8BB)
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
                            drawPath(
                                path = wavePath,
                                color = activeColor,
                                style = waveStroke,
                            )
                        }
                    }

                    // Expressive vertical pill thumb
                    val tw = 5.dp.toPx()
                    val th = 22.dp.toPx()
                    drawRoundRect(
                        color = if (enabled) palette.accent else Color(0x88AEB8BB),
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
                    .padding(horizontal = 4.dp, vertical = 4.dp),
                style = TextStyle(
                    color = PlayerMuted,
                    fontSize = 12.sp,
                    fontFeatureSettings = "tnum",
                ),
            )
        }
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
    Row(
        modifier = Modifier
            .heightIn(min = 38.dp)
            .stillSpringPress(interaction, pressedScale = 0.92f)
            .clip(RoundedCornerShape(percent = 50))
            .background(PlayerButtonFill)
            .clickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            )
            .semantics { contentDescription = description }
            .padding(horizontal = 11.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        StillIcon(icon, PlayerInk, Modifier.size(16.dp))
        BasicText(
            text = label,
            modifier = Modifier.widthIn(max = 104.dp),
            style = TextStyle(color = PlayerInk, fontSize = 12.sp, fontWeight = FontWeight.SemiBold),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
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
                .stillSpringPress(interaction, pressedScale = 0.90f)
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
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    Column(
        modifier = Modifier
            .size(52.dp)
            .stillSpringPress(interaction, pressedScale = 0.90f)
            .clip(RoundedCornerShape(18.dp))
            .background(PlayerCenterFill)
            .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(1.dp, Alignment.CenterVertically),
    ) {
        StillIcon(icon, PlayerInk, Modifier.size(23.dp))
        BasicText(
            text = label,
            maxLines = 1,
            style = TextStyle(color = PlayerInk, fontSize = 10.sp, fontFeatureSettings = "tnum"),
        )
    }
}

@Composable
private fun PlayerToolDock(modifier: Modifier, content: @Composable RowScope.() -> Unit) {
    Row(
        modifier.clip(CircleShape).background(PlayerCenterFill).padding(4.dp),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}

@Composable
private fun CompactToolButton(
    label: String,
    icon: AlphaIcon,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    Box(
        modifier = modifier
            .height(48.dp)
            .stillSpringPress(interaction, pressedScale = 0.92f)
            .clip(CircleShape)
            .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick)
            .semantics {
                contentDescription = label
                text = androidx.compose.ui.text.AnnotatedString(label)
            },
        contentAlignment = Alignment.Center,
    ) {
        StillIcon(icon, PlayerInk, Modifier.size(19.dp))
    }
}

@Composable
private fun ToolButton(
    label: String,
    compact: Boolean,
    description: String? = null,
    onClick: () -> Unit,
    icon: (@Composable () -> Unit)? = null,
) {
    val interaction = remember { MutableInteractionSource() }
    Row(
        modifier = Modifier
            .widthIn(min = 48.dp)
            .height(36.dp)
            .stillSpringPress(interaction, pressedScale = 0.94f)
            .clip(RoundedCornerShape(14.dp))
            .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick)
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
            style = TextStyle(color = palette.ink, fontSize = 22.sp, fontWeight = FontWeight.SemiBold),
        )
        StillIconButton(
            description = "Close",
            onClick = onDismiss,
            size = 38.dp,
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
            .clip(RoundedCornerShape(14.dp))
            .background(background)
            .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick)
            .semantics { this.selected = selected }
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) {
        BasicText(
            text = text,
            style = TextStyle(color = tint, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold),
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
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            options.forEach { option ->
                SheetPillButton(label(option), selected == option) { onSelect(option) }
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
    blur: Boolean,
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
                style = TextStyle(color = palette.muted, fontSize = 13.sp, fontWeight = FontWeight.SemiBold),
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
                style = TextStyle(color = palette.muted, fontSize = 13.sp, fontWeight = FontWeight.SemiBold),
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

            if (snapshot.qualityOptions.isNotEmpty() || snapshot.activeQualityLabel != null) {
                SheetActionSummaryRow(
                    icon = AlphaIcon.HighQuality,
                    title = "Quality",
                    value = snapshot.activeQualityLabel ?: "Auto",
                    onClick = onOpenQuality,
                )
            }

            SheetActionSummaryRow(
                icon = AlphaIcon.Tune,
                title = "Playback engine",
                value = buildString {
                    append(snapshot.engine.label)
                    if (!mpvAvailable && enginePreference == PlayerEnginePreference.Auto) {
                        append(" (default)")
                    }
                },
                onClick = onOpenEngine,
            )

            SheetActionSummaryRow(AlphaIcon.Captions, "Subtitle appearance", "", onOpenSubtitleStyle)
            SheetActionSummaryRow(AlphaIcon.Lock, "Lock screen", "", onLock)
            if (onPrevious != null) {
                SheetActionSummaryRow(AlphaIcon.Previous, "Previous episode", "", onPrevious)
            }
            if (onCopyDiagnostics != null) {
                SheetActionSummaryRow(AlphaIcon.Info, "Copy playback diagnostics", "", onCopyDiagnostics)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PlayerSubtitleStyleSheet(
    style: SubtitleStyleConfig,
    onChange: (SubtitleStyleConfig) -> Unit,
    onDismiss: () -> Unit,
) {
    PlayerSheet(onDismiss = onDismiss) {
        SheetHeader("Subtitle Studio", onDismiss)
        Column(
            Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState()),
        ) {
            SubtitleStudioControls(style, onChange)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SubtitleStudioControls(style: SubtitleStyleConfig, onChange: (SubtitleStyleConfig) -> Unit) {
    val palette = LocalStillPalette.current
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(
            Modifier.fillMaxWidth().height(112.dp).clip(RoundedCornerShape(16.dp))
                .background(palette.surfaceHigh).border(1.dp, palette.border, RoundedCornerShape(16.dp))
                .padding(bottom = (7 + 100 * style.bottomMargin).dp, start = 8.dp, end = 8.dp),
            contentAlignment = Alignment.BottomCenter,
        ) {
            val sample = "Even still frames carry momentum."
            val outline = style.edge == SubtitleEdgePreset.Outline || style.edge == SubtitleEdgePreset.Both
            val shadow = style.edge == SubtitleEdgePreset.DropShadow || style.edge == SubtitleEdgePreset.Both
            val sampleStyle = TextStyle(
                color = Color(style.color.argb),
                fontSize = (16f * style.fontScale).sp,
                fontWeight = FontWeight.Medium,
                textAlign = TextAlign.Center,
                shadow = if (shadow) Shadow(Color.Black, Offset(1.5f, 2f), 4f) else null,
            )
            val stroke = with(LocalDensity.current) { 2.dp.toPx() }
            Box(
                Modifier.background(Color(style.backgroundArgb), RoundedCornerShape(5.dp))
                    .padding(horizontal = 7.dp, vertical = 3.dp),
            ) {
                if (outline) {
                    BasicText(
                        sample,
                        Modifier.clearAndSetSemantics {},
                        style = sampleStyle.copy(color = Color.Black, drawStyle = Stroke(stroke)),
                    )
                }
                BasicText(sample, style = sampleStyle)
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            SubtitleStudioPreset.entries.forEach { preset ->
                val presetStyle = preset.style.copy(autoPairForcedSigns = style.autoPairForcedSigns, delayMs = style.delayMs)
                SheetPillButton(preset.label, selected = style == presetStyle) { onChange(presetStyle) }
            }
        }
        SubtitleStudioSlider("Font size", style.fontScale, 0.7f..1.6f) { onChange(style.copy(fontScale = it)) }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            SubtitleColorPreset.entries.forEach { color ->
                Box(
                    Modifier.size(42.dp).clip(CircleShape).background(Color(color.argb))
                        .border(if (style.color == color) 3.dp else 1.dp, palette.accent, CircleShape)
                        .semantics { contentDescription = color.label; selected = style.color == color }
                        .clickable(role = Role.RadioButton) { onChange(style.copy(color = color)) },
                )
            }
        }
        StillSegmentedGroup(
            options = SubtitleEdgePreset.entries.filter { it != SubtitleEdgePreset.BackgroundBox },
            selected = style.edge,
            labelOf = { it.label },
            onSelect = { onChange(style.copy(edge = it)) },
        )
        SubtitleStudioSlider("Background box", style.boxOpacity, 0f..1f) { onChange(style.copy(boxOpacity = it)) }
        SubtitleStudioSlider("Bottom margin", style.bottomMargin, 0f..0.25f) { onChange(style.copy(bottomMargin = it)) }
        StillSwitchRow("Auto-pair forced signs", checked = style.autoPairForcedSigns,
            subtitle = "Pairs signs with dialogue in Spyou-MPV", onCheckedChange = { onChange(style.copy(autoPairForcedSigns = it)) })
        StillSwitchRow("Override ASS styles", checked = style.overrideAssStyles,
            onCheckedChange = { onChange(style.copy(overrideAssStyles = it)) })
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            BasicText("Delay  ${style.delayMs} ms", Modifier.weight(1f), style = TextStyle(color = palette.ink, fontSize = 14.sp))
            SheetPillButton("−50 ms", false) { onChange(style.copy(delayMs = (style.delayMs - 50).coerceAtLeast(-5000))) }
            SheetPillButton("+50 ms", false) { onChange(style.copy(delayMs = (style.delayMs + 50).coerceAtMost(5000))) }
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
    BasicText(label, style = TextStyle(color = LocalStillPalette.current.ink, fontSize = 14.sp))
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
    onClick: () -> Unit,
) {
    val palette = LocalStillPalette.current
    val interaction = remember { MutableInteractionSource() }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .stillSpringPress(interaction, pressedScale = 0.98f)
            .clip(RoundedCornerShape(14.dp))
            .background(palette.surfaceHigh)
            .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        StillIcon(icon, palette.accent, Modifier.size(20.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            BasicText(
                text = title,
                style = TextStyle(color = palette.ink, fontSize = 14.5.sp, fontWeight = FontWeight.Medium),
            )
            if (value.isNotBlank()) {
                BasicText(
                    text = value,
                    style = TextStyle(color = palette.muted, fontSize = 12.sp),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        StillIcon(AlphaIcon.Right, palette.muted, Modifier.size(18.dp))
    }
}

@Composable
internal fun PlayerQualitySheet(
    snapshot: PlayerPlaybackSnapshot,
    blur: Boolean,
    onSelectAuto: () -> Unit,
    onSelectQuality: (PlayerQualityOption) -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = LocalStillPalette.current
    val anyManualSelected = snapshot.qualityOptions.any { it.selected }
    PlayerSheet(onDismiss = onDismiss) {
        SheetHeader("Video quality", onDismiss)
        Column(
            Modifier
                .fillMaxWidth()
                .weight(1f, fill = false)
                .verticalScroll(rememberScrollState()),
        ) {
            TrackOptionRow(
                label = "Auto",
                detail = "Adaptive bitrate based on connection",
                selected = !anyManualSelected,
                onClick = onSelectAuto,
            )
            if (snapshot.qualityOptions.isEmpty()) {
                BasicText(
                    text = "Only one stream quality is available for this video.",
                    modifier = Modifier.padding(vertical = 12.dp),
                    style = TextStyle(color = palette.muted, fontSize = 13.5.sp),
                )
            } else {
                snapshot.qualityOptions.forEach { option ->
                    val detail = listOfNotNull(
                        option.heightPx.takeIf { it > 0 }?.let { "${it}p" },
                        option.bitrateBps.takeIf { it > 0 }?.let { "${it / 1000} kbps" },
                    ).joinToString(" · ").takeIf { it.isNotEmpty() }
                    TrackOptionRow(
                        label = option.label,
                        detail = detail,
                        selected = option.selected,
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
    blur: Boolean,
    onSelectEngine: (PlayerEngineKind) -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = LocalStillPalette.current
    PlayerSheet(onDismiss = onDismiss) {
        SheetHeader("Playback engine", onDismiss)
        Column(
            Modifier
                .fillMaxWidth()
                .weight(1f, fill = false)
                .verticalScroll(rememberScrollState()),
        ) {
            TrackOptionRow(
                label = PlayerEngineKind.Media3.label,
                detail = decoderName?.takeIf { activeEngine == PlayerEngineKind.Media3 }
                    ?: "Default hardware-accelerated player",
                selected = activeEngine == PlayerEngineKind.Media3,
                onClick = { onSelectEngine(PlayerEngineKind.Media3) },
            )
            if (mpvAvailable) {
                TrackOptionRow(
                    label = PlayerEngineKind.LibMpv.label,
                    detail = decoderName?.takeIf { activeEngine == PlayerEngineKind.LibMpv }
                        ?: "Spyou-MPV backend for ASS and MKV playback",
                    selected = activeEngine == PlayerEngineKind.LibMpv,
                    onClick = { onSelectEngine(PlayerEngineKind.LibMpv) },
                )
            } else {
                BasicText(
                    text = "Native libmpv compatibility engine is not packaged in this build.",
                    modifier = Modifier.padding(top = 10.dp),
                    style = TextStyle(color = palette.muted, fontSize = 12.5.sp),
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
        ) {
            when (activeKind) {
                PlayerTrackKind.Text -> {
                    TrackOptionRow(
                        label = "Off",
                        detail = "Hide subtitles",
                        selected = snapshot.textDisabled,
                        leadingIcon = AlphaIcon.SubtitlesOff,
                        onClick = onDisableText,
                    )
                    if (snapshot.textTracks.isEmpty()) {
                        BasicText(
                            text = "No subtitle tracks available.",
                            modifier = Modifier.padding(vertical = 12.dp),
                            style = TextStyle(color = palette.muted, fontSize = 14.sp),
                        )
                    } else {
                        snapshot.textTracks.forEach { option ->
                            TrackOptionRow(
                                label = option.label,
                                detail = listOfNotNull(
                                    option.language?.takeIf { !it.equals(option.label, ignoreCase = true) },
                                    option.subtitleRole.badge.takeIf(String::isNotBlank),
                                ).joinToString(" · ").takeIf(String::isNotBlank),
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
                            style = TextStyle(color = palette.muted, fontSize = 14.sp),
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
    leadingIcon: AlphaIcon? = null,
    onClick: () -> Unit,
) {
    val palette = LocalStillPalette.current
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
            if (leadingIcon != null) {
                StillIcon(
                    icon = leadingIcon,
                    tint = if (selected) palette.accent else palette.muted,
                    modifier = Modifier.size(20.dp),
                )
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                BasicText(
                    text = label,
                    style = TextStyle(
                        color = if (selected) palette.accent else palette.ink,
                        fontSize = 15.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    ),
                )
                if (detail != null) {
                    BasicText(
                        text = detail,
                        style = TextStyle(color = palette.muted, fontSize = 12.sp),
                    )
                }
            }
            if (selected) {
                StillIcon(AlphaIcon.CheckCircle, palette.accent, filled = true, modifier = Modifier.size(20.dp))
            }
        }
        Box(
            Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(palette.border),
        )
    }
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
