package dev.nativeanime.alpha

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import kotlin.math.abs
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade

/**
 * Reusable episode row model shared between the Details episode browser
 * and the in-player episode picker. Never invents titles, thumbnails, or durations.
 */
@Immutable
internal data class BrowserEpisodeItem(
    val key: String,
    val number: Int,
    val title: String,
    val jpTitle: String? = null,
    val thumbnailUrl: String? = null,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val completed: Boolean = false,
    val isCurrent: Boolean = false,
    val releaseLabel: String? = null,
    val hasSub: Boolean = false,
    val hasDub: Boolean = false,
    val isFixture: Boolean = false,
    val cacheLabel: String? = null,
    val providerName: String? = null,
)

internal const val EPISODE_RANGE_SIZE = 24

internal fun buildEpisodeRanges(totalCount: Int, rangeSize: Int = EPISODE_RANGE_SIZE): List<IntRange> {
    if (totalCount <= rangeSize) return emptyList()
    val ranges = ArrayList<IntRange>()
    var start = 1
    while (start <= totalCount) {
        val end = minOf(start + rangeSize - 1, totalCount)
        ranges += start..end
        start = end + 1
    }
    return ranges
}

@Composable
internal fun EpisodeRangeSelector(
    ranges: List<IntRange>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    horizontalPadding: PaddingValues = PaddingValues(horizontal = 20.dp),
) {
    if (ranges.isEmpty()) return
    LazyRow(
        modifier = modifier.fillMaxWidth(),
        contentPadding = horizontalPadding,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(ranges.size, key = { it }) { idx ->
            val range = ranges[idx]
            EpisodeFilterPill(
                label = "${range.first}–${range.last}",
                selected = idx == selectedIndex,
                onClick = { onSelect(idx) },
            )
        }
    }
}

@Composable
internal fun EpisodeBrowserToolbar(
    episodeCount: Int,
    descending: Boolean,
    onToggleSort: () -> Unit,
    currentEpisodeNumber: Int? = null,
    onJumpToCurrent: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    refreshing: Boolean = false,
    onRefresh: (() -> Unit)? = null,
) {
    val palette = LocalStillPalette.current
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            BasicText(
                text = if (episodeCount == 1) "1 episode" else "$episodeCount episodes",
                style = TextStyle(
                    color = palette.muted,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                ),
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (currentEpisodeNumber != null && onJumpToCurrent != null) {
                EpisodeFilterPill(
                    label = "Jump to E$currentEpisodeNumber",
                    icon = AlphaIcon.History,
                    selected = false,
                    onClick = onJumpToCurrent,
                )
            }
            EpisodeFilterPill(
                label = if (descending) "Newest" else "Oldest",
                icon = if (descending) AlphaIcon.ArrowDownward else AlphaIcon.ArrowUpward,
                selected = false,
                onClick = onToggleSort,
            )
            if (onRefresh != null) {
                if (refreshing) {
                    Box(Modifier.size(48.dp))
                } else {
                    StillIconButton(
                        description = "Refresh episodes",
                        onClick = onRefresh,
                        size = 48.dp,
                        border = false,
                    ) {
                        StillIcon(AlphaIcon.Refresh, palette.accent, Modifier.size(18.dp))
                    }
                }
            }
        }
        if (refreshing) EpisodeRefreshIndicator()
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun EpisodeRefreshIndicator(modifier: Modifier = Modifier) {
    val palette = LocalStillPalette.current
    val motion = LocalStillMotionEnabled.current
    if (motion) {
        LinearWavyProgressIndicator(
            modifier = modifier.fillMaxWidth().semantics { contentDescription = "Loading episodes" },
            color = palette.accent,
            trackColor = palette.surfaceHigh,
        )
    } else {
        Box(
            modifier
                .fillMaxWidth()
                .height(4.dp)
                .clip(CircleShape)
                .background(palette.accent.copy(alpha = 0.55f))
                .semantics { contentDescription = "Loading episodes" },
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun EpisodeFilterPill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: AlphaIcon? = null,
) {
    val palette = LocalStillPalette.current
    val motion = LocalStillMotionEnabled.current && LocalStillThemeConfig.current.expressiveMotion
    val haptics = rememberStillHaptics()
    val interaction = remember { MutableInteractionSource() }
    val bg by animateColorAsState(
        targetValue = if (selected) palette.accent else palette.surfaceHigh,
        animationSpec = if (motion) MaterialTheme.motionScheme.fastEffectsSpec() else tween(0),
        label = "Episode filter pill bg",
    )
    val corner by animateDpAsState(
        targetValue = if (selected) 18.dp else 8.dp,
        animationSpec = if (motion) MaterialTheme.motionScheme.fastSpatialSpec() else tween(0),
        label = "Episode filter pill corner",
    )
    val fg = if (selected) palette.onAccent else palette.ink
    val shape = RoundedCornerShape(corner)
    val spatialIntSize = MaterialTheme.motionScheme.fastSpatialSpec<androidx.compose.ui.unit.IntSize>()
    val effectsFloat = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
    Box(
        modifier = modifier
            .heightIn(min = 48.dp)
            .clickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                onClick = {
                    haptics(StillHaptic.Tap)
                    onClick()
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = Modifier
                .pressMorph(
                    interactionSource = interaction,
                    restingCorner = corner,
                    pressedScale = 0.94f,
                )
                .clip(shape)
                .background(bg)
                .then(
                    if (!selected) Modifier.border(1.dp, palette.border, shape) else Modifier,
                )
                .heightIn(min = 36.dp)
                .padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            AnimatedVisibility(
                visible = selected && icon == null,
                enter = if (motion) fadeIn(effectsFloat) + expandHorizontally(spatialIntSize) else fadeIn(tween(0)),
                exit = if (motion) fadeOut(effectsFloat) + shrinkHorizontally(spatialIntSize) else fadeOut(tween(0)),
            ) {
                StillIcon(AlphaIcon.Check, fg, Modifier.size(14.dp))
            }
            if (icon != null) {
                StillIcon(icon, fg, Modifier.size(15.dp))
            }
            BasicText(
                text = label,
                style = TextStyle(
                    fontFamily = StillTitleFont,
                    color = fg,
                    fontSize = 12.5.sp,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
                ),
                maxLines = 1,
            )
        }
    }
}

/**
 * Shared swipe state so neighboring episode rows subtly pull along (`dx * 0.12f`)
 * while one row is swiped horizontally to mark watched/unwatched.
 */
internal class EpisodeSwipeGroupState {
    var activeIndex by mutableIntStateOf(-1)
    var activeOffsetX by mutableFloatStateOf(0f)
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun EpisodeBrowserRow(
    item: BrowserEpisodeItem,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onLongPress: (() -> Unit)? = null,
    onToggleWatched: (() -> Unit)? = null,
    swipeGroup: EpisodeSwipeGroupState? = null,
    groupIndex: Int = 0,
    groupSize: Int = 1,
) {
    val palette = LocalStillPalette.current
    val motion = LocalStillMotionEnabled.current
    val hapticsEnabled = LocalStillHapticsEnabled.current
    val haptics = LocalHapticFeedback.current
    val stillHaptics = rememberStillHaptics()
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val interaction = remember { MutableInteractionSource() }
    val rowDragX = remember { Animatable(0f) }
    val thresholdPx = with(density) { 64.dp.toPx() }
    val maxPullPx = with(density) { 96.dp.toPx() }
    val spatialSpec = MaterialTheme.motionScheme.fastSpatialSpec<Float>()
    val currentOnToggleWatched by rememberUpdatedState(onToggleWatched)

    val progressFraction = remember(item.durationMs, item.positionMs, item.completed) {
        if (item.durationMs > 0L && item.positionMs > 0L && !item.completed) {
            (item.positionMs.toFloat() / item.durationMs.toFloat()).coerceIn(0f, 1f)
        } else {
            0f
        }
    }

    var thumbFailed by remember(item.thumbnailUrl) { mutableStateOf(false) }
    val validThumbUrl = remember(item.thumbnailUrl, thumbFailed) {
        item.thumbnailUrl?.takeIf { !thumbFailed && it.startsWith("https://") }
    }

    val containerColor = when {
        item.isCurrent -> lerp(palette.surfaceHigh, palette.accent, 0.14f)
        item.completed -> palette.surface.copy(alpha = 0.82f)
        else -> palette.surfaceHigh
    }

    val secondaryLine = remember(item.isCurrent, item.completed, item.durationMs, item.positionMs, item.releaseLabel) {
        val statusText = when {
            item.isCurrent -> "Now playing"
            item.completed -> "Watched"
            item.durationMs > 0L && item.positionMs > 0L -> {
                val left = formatPlayerTime((item.durationMs - item.positionMs).coerceAtLeast(0L))
                "Resume ${formatPlayerTime(item.positionMs)} · $left left"
            }
            item.positionMs > 0L -> "Resume ${formatPlayerTime(item.positionMs)}"
            else -> null
        }
        val durationLabel = item.durationMs.takeIf { it > 0L }?.let(::formatPlayerTime)
        val releaseLabel = item.releaseLabel?.takeIf { it.isNotBlank() }
        listOfNotNull(
            statusText,
            if (statusText == null || item.isCurrent || item.completed) durationLabel else null,
            releaseLabel,
        ).joinToString(" · ")
    }

    val pressed by interaction.collectIsPressedAsState()
    val restingOuter = if (groupIndex == 0 || groupIndex == groupSize - 1 || groupSize <= 1) 20.dp else 6.dp
    val rowShape = stillGroupedItemShape(groupIndex, groupSize, pressed)
    val episodeBadge = remember(item.number) { "EP ${item.number.toString().padStart(2, '0')}" }
    val clickModifier = if (onLongPress != null) {
        Modifier.combinedClickable(
            interactionSource = interaction,
            indication = null,
            role = Role.Button,
            onClick = onClick,
            onLongClick = {
                if (hapticsEnabled) {
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                }
                onLongPress()
            },
        )
    } else {
        Modifier.clickable(
            interactionSource = interaction,
            indication = null,
            role = Role.Button,
            onClick = onClick,
        )
    }

    val swipeModifier = if (onToggleWatched != null) {
        Modifier.pointerInput(groupIndex, thresholdPx, motion) {
            val touchSlop = viewConfiguration.touchSlop
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                var totalDx = 0f
                var totalDy = 0f
                var horizontalLocked = false
                var crossedThreshold = false
                while (true) {
                    val event = awaitPointerEvent()
                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                    if (!change.pressed) {
                        if (horizontalLocked) {
                            if (abs(totalDx) >= thresholdPx) {
                                currentOnToggleWatched?.invoke()
                            }
                            swipeGroup?.let {
                                it.activeIndex = -1
                                it.activeOffsetX = 0f
                            }
                            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                                if (motion) {
                                    rowDragX.animateTo(0f, spatialSpec)
                                } else {
                                    rowDragX.snapTo(0f)
                                }
                            }
                        }
                        break
                    }
                    val step = change.position - change.previousPosition
                    totalDx += step.x
                    totalDy += step.y
                    if (!horizontalLocked) {
                        if (abs(totalDy) > touchSlop && abs(totalDx) <= 2f * abs(totalDy)) {
                            break
                        }
                        if (abs(totalDx) > touchSlop && abs(totalDx) > 2f * abs(totalDy)) {
                            horizontalLocked = true
                            swipeGroup?.activeIndex = groupIndex
                        }
                    }
                    if (horizontalLocked) {
                        change.consume()
                        val clamped = totalDx.coerceIn(-maxPullPx, maxPullPx)
                        swipeGroup?.activeOffsetX = clamped
                        scope.launch(start = CoroutineStart.UNDISPATCHED) {
                            rowDragX.snapTo(clamped)
                        }
                        val nowCrossed = abs(clamped) >= thresholdPx
                        if (nowCrossed && !crossedThreshold) {
                            stillHaptics(StillHaptic.Tick)
                        }
                        crossedThreshold = nowCrossed
                    }
                }
            }
        }
    } else {
        Modifier
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .then(swipeModifier)
            .graphicsLayer {
                val neighborPull = swipeGroup?.let { grp ->
                    if (grp.activeIndex >= 0 && grp.activeIndex != groupIndex && abs(grp.activeIndex - groupIndex) == 1) {
                        grp.activeOffsetX * 0.12f
                    } else {
                        0f
                    }
                } ?: 0f
                translationX = rowDragX.value + neighborPull
            }
            .pressMorph(
                interactionSource = interaction,
                restingCorner = restingOuter,
                pressedScale = 0.98f,
            )
            .clip(rowShape)
            .background(containerColor)
            .then(clickModifier)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (validThumbUrl != null) {
                val thumbRequest = remember(context, validThumbUrl) {
                    ImageRequest.Builder(context)
                        .data(validThumbUrl)
                        .memoryCacheKey(validThumbUrl)
                        .diskCacheKey(validThumbUrl)
                        .crossfade(160)
                        .build()
                }
                Box(
                    Modifier
                        .width(116.dp)
                        .aspectRatio(16f / 9f)
                        .clip(RoundedCornerShape(9.dp))
                        .background(palette.surfaceHighest),
                ) {
                    AsyncImage(
                        model = thumbRequest,
                        contentDescription = null,
                        modifier = Modifier.matchParentSize(),
                        contentScale = ContentScale.Crop,
                        onError = { thumbFailed = true },
                    )
                    Box(
                        Modifier
                            .align(Alignment.TopStart)
                            .padding(5.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(Color(0xB80E1417))
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    ) {
                        BasicText(
                            text = episodeBadge,
                            style = TextStyle(
                                color = Color(0xFFF2F4F1),
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                fontFamily = FontFamily.Monospace,
                            ),
                        )
                    }
                }
            } else {
                Box(
                    Modifier
                        .size(52.dp, 42.dp)
                        .clip(RoundedCornerShape(15.dp))
                        .background(
                            when {
                                item.isCurrent -> palette.accent
                                else -> palette.surfaceHighest
                            },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    BasicText(
                        episodeBadge,
                        style = TextStyle(
                            color = when {
                                item.isCurrent -> palette.onAccent
                                item.completed -> palette.subtle
                                else -> palette.ink
                            },
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            fontFamily = FontFamily.Monospace,
                        ),
                    )
                }
            }

            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                BasicText(
                    text = if (validThumbUrl != null) {
                        "${item.number}. ${item.title}"
                    } else {
                        item.title
                    },
                    style = TextStyle(
                        fontFamily = StillTitleFont,
                        color = if (item.completed && !item.isCurrent) palette.muted else palette.ink,
                        fontSize = 14.5.sp,
                        fontWeight = if (item.isCurrent) FontWeight.Bold else FontWeight.SemiBold,
                    ),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                val cleanJpTitle = item.jpTitle?.takeIf {
                    it.isNotBlank() && !it.equals(item.title, ignoreCase = true)
                }
                if (cleanJpTitle != null) {
                    BasicText(
                        text = cleanJpTitle,
                        style = StillTextStyles.description.copy(
                            color = palette.subtle,
                            fontSize = 11.5.sp,
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (secondaryLine.isNotEmpty()) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        if (item.completed && !item.isCurrent) {
                            StillIcon(
                                icon = AlphaIcon.CheckCircle,
                                tint = palette.accent,
                                filled = true,
                                modifier = Modifier.size(13.dp),
                            )
                        } else if (item.isCurrent) {
                            StillIcon(
                                icon = AlphaIcon.PlayCircle,
                                tint = palette.accent,
                                filled = true,
                                modifier = Modifier.size(13.dp),
                            )
                        }
                        BasicText(
                            text = secondaryLine,
                            style = TextStyle(
                                fontFamily = StillTitleFont,
                                color = if (item.isCurrent) palette.accent else palette.muted,
                                fontSize = 12.sp,
                                fontWeight = if (item.isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (item.hasSub || item.hasDub || item.cacheLabel != null) {
                    FlowRow(
                        modifier = Modifier.padding(top = 1.dp),
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        item.cacheLabel?.let { EpisodeBadgePill(label = it, emphasized = true) }
                        if (item.hasSub) {
                            EpisodeBadgePill(label = "SUB", emphasized = false)
                        }
                        if (item.hasDub) {
                            EpisodeBadgePill(label = "DUB", emphasized = false)
                        }
                    }
                }
                if (progressFraction > 0f || item.completed) {
                    Box(
                        Modifier
                            .padding(top = 2.dp)
                            .fillMaxWidth()
                            .height(3.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(palette.accentDim),
                    ) {
                        Box(
                            Modifier
                                .fillMaxWidth(if (item.completed) 1f else progressFraction)
                                .height(3.dp)
                                .clip(RoundedCornerShape(2.dp))
                                .background(palette.accent),
                        )
                    }
                }
            }

            Box(
                Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(if (item.isCurrent) palette.accent else palette.surfaceHighest),
                contentAlignment = Alignment.Center,
            ) {
                StillIcon(
                    icon = AlphaIcon.Play,
                    tint = if (item.isCurrent) palette.onAccent else palette.accent,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

@Composable
private fun EpisodeBadgePill(
    label: String,
    emphasized: Boolean,
) {
    val palette = LocalStillPalette.current
    Box(
        Modifier
            .clip(CircleShape)
            .background(if (emphasized) palette.accentDim else palette.surfaceHighest)
            .padding(horizontal = 6.dp, vertical = 2.dp),
    ) {
        BasicText(
            text = label,
            style = TextStyle(
                color = if (emphasized) palette.accent else palette.muted,
                fontSize = 10.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 0.4.sp,
            ),
            maxLines = 1,
        )
    }
}

@Composable
internal fun EpisodeActionsSheet(
    item: BrowserEpisodeItem,
    onDismiss: () -> Unit,
    onPlayFromStart: (() -> Unit)? = null,
    onResume: (() -> Unit)? = null,
    onToggleWatched: (() -> Unit)? = null,
) {
    val palette = LocalStillPalette.current
    val hasResume = item.positionMs > 0L && !item.completed && onResume != null
    val actions = buildList {
        if (hasResume) {
            add(
                Triple(
                    AlphaIcon.PlayCircle,
                    "Resume from ${formatPlayerTime(item.positionMs)}",
                    true to { onDismiss(); onResume?.invoke(); Unit },
                ),
            )
        }
        if (onPlayFromStart != null) {
            add(
                Triple(
                    if (hasResume) AlphaIcon.RestartAlt else AlphaIcon.Play,
                    if (hasResume) "Play from start" else "Play episode",
                    (!hasResume) to { onDismiss(); onPlayFromStart(); Unit },
                ),
            )
        }
        if (onToggleWatched != null) {
            add(
                Triple(
                    if (item.completed) AlphaIcon.History else AlphaIcon.CheckCircle,
                    if (item.completed) "Mark unwatched" else "Mark watched",
                    false to { onDismiss(); onToggleWatched(); Unit },
                ),
            )
        }
    }

    StillSheet(
        onDismiss = onDismiss,
        eyebrow = "Episode ${item.number}",
        title = item.title,
    ) {
        item.jpTitle?.takeIf { it.isNotBlank() && !it.equals(item.title, ignoreCase = true) }?.let { jp ->
            BasicText(
                text = jp,
                style = StillTextStyles.description.copy(color = palette.muted, fontSize = 13.sp),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            actions.forEachIndexed { index, (icon, label, pair) ->
                val (highlighted, onClick) = pair
                EpisodeActionSheetRow(
                    icon = icon,
                    label = label,
                    highlighted = highlighted,
                    index = index,
                    count = actions.size,
                    onClick = onClick,
                )
            }
        }
    }
}

@Composable
private fun EpisodeActionSheetRow(
    icon: AlphaIcon,
    label: String,
    highlighted: Boolean,
    index: Int,
    count: Int,
    onClick: () -> Unit,
) {
    val palette = LocalStillPalette.current
    val haptics = rememberStillHaptics()
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val shape = if (highlighted) {
        RoundedCornerShape(if (pressed) 16.dp else 22.dp)
    } else {
        stillGroupedItemShape(index, count, pressed)
    }
    val bg = when {
        highlighted -> palette.accent
        pressed -> palette.surfaceHigh
        else -> palette.surface
    }
    val fg = if (highlighted) palette.onAccent else palette.ink
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 54.dp)
            .stillSpringPress(interaction, pressedScale = 0.98f)
            .clip(shape)
            .background(bg)
            .clickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                onClick = {
                    haptics(if (highlighted) StillHaptic.Confirm else StillHaptic.Tap)
                    onClick()
                },
            )
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            Modifier
                .size(36.dp)
                .background(
                    if (highlighted) palette.onAccent.copy(alpha = 0.16f) else palette.accent.copy(alpha = 0.12f),
                    RoundedCornerShape(12.dp),
                ),
            contentAlignment = Alignment.Center,
        ) {
            StillIcon(
                icon = icon,
                tint = if (highlighted) palette.onAccent else palette.accent,
                modifier = Modifier.size(19.dp),
            )
        }
        BasicText(
            text = label,
            style = TextStyle(
                fontFamily = StillTitleFont,
                color = fg,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
            ),
            modifier = Modifier.weight(1f),
        )
        StillIcon(
            icon = AlphaIcon.Right,
            tint = if (highlighted) palette.onAccent.copy(alpha = 0.8f) else palette.muted,
            modifier = Modifier.size(18.dp),
        )
    }
}
