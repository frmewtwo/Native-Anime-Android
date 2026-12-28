package dev.nativeanime.alpha

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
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
                        size = 36.dp,
                        border = false,
                    ) {
                        StillIcon(AlphaIcon.Refresh, palette.accent, Modifier.size(17.dp))
                    }
                }
            }
        }
        if (refreshing) EpisodeRefreshIndicator()
    }
}

@Composable
internal fun EpisodeRefreshIndicator(modifier: Modifier = Modifier) {
    val palette = LocalStillPalette.current
    val motion = LocalStillMotionEnabled.current
    val phase = remember { mutableFloatStateOf(0.5f) }
    LaunchedEffect(motion) {
        if (!motion) {
            phase.floatValue = 0.5f
            return@LaunchedEffect
        }
        val start = withFrameNanos { it }
        while (true) {
            withFrameNanos { now -> phase.floatValue = ((now - start) % 1_100_000_000L) / 1_100_000_000f }
        }
    }
    Canvas(
        modifier.fillMaxWidth().height(4.dp).semantics { contentDescription = "Loading episodes" },
    ) {
        val radius = CornerRadius(size.height / 2f)
        val center = size.width * (phase.floatValue * 1.5f - 0.25f)
        val halfWidth = size.width / 4f
        drawRoundRect(palette.surfaceHigh, cornerRadius = radius)
        drawRoundRect(
            Brush.horizontalGradient(
                listOf(Color.Transparent, palette.accent, Color.Transparent),
                startX = center - halfWidth,
                endX = center + halfWidth,
            ),
            cornerRadius = radius,
        )
    }
}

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
    val interaction = remember { MutableInteractionSource() }
    val bg by animateColorAsState(
        targetValue = if (selected) palette.accent else palette.surfaceHigh,
        animationSpec = if (motion) StillMotion.colorEffect else tween(0),
        label = "Episode filter pill bg",
    )
    val fg = if (selected) palette.onAccent else palette.ink
    val shape = RoundedCornerShape(if (selected) 16.dp else 12.dp)
    Row(
        modifier = modifier
            .stillSpringPress(interaction, pressedScale = 0.94f)
            .clip(shape)
            .background(bg)
            .then(
                if (!selected) Modifier.border(1.dp, palette.border, shape) else Modifier,
            )
            .clickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            )
            .heightIn(min = 36.dp)
            .padding(horizontal = 12.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        if (icon != null) {
            StillIcon(icon, fg, Modifier.size(15.dp))
        }
        BasicText(
            text = label,
            style = TextStyle(
                color = fg,
                fontSize = 12.5.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            ),
            maxLines = 1,
        )
    }
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
internal fun EpisodeBrowserRow(
    item: BrowserEpisodeItem,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onLongPress: (() -> Unit)? = null,
    groupIndex: Int = 0,
    groupSize: Int = 1,
) {
    val palette = LocalStillPalette.current
    val hapticsEnabled = LocalStillHapticsEnabled.current
    val haptics = LocalHapticFeedback.current
    val context = LocalContext.current
    val interaction = remember { MutableInteractionSource() }

    val progressFraction = if (item.durationMs > 0L && item.positionMs > 0L && !item.completed) {
        (item.positionMs.toFloat() / item.durationMs.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }

    var thumbFailed by remember(item.thumbnailUrl) { mutableStateOf(false) }
    val validThumbUrl = item.thumbnailUrl
        ?.takeIf { !thumbFailed && it.startsWith("https://") }

    val containerColor = when {
        item.isCurrent -> lerp(palette.surfaceHigh, palette.accent, 0.14f)
        item.completed -> palette.surface.copy(alpha = 0.82f)
        else -> palette.surfaceHigh
    }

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

    val secondaryLine = listOfNotNull(
        statusText,
        if (statusText == null || item.isCurrent || item.completed) durationLabel else null,
        releaseLabel,
    ).joinToString(" · ")

    val pressed by interaction.collectIsPressedAsState()
    val rowShape = stillGroupedItemShape(groupIndex, groupSize, pressed)
    val episodeBadge = "EP ${item.number.toString().padStart(2, '0')}"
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

    Column(
        modifier = modifier
            .fillMaxWidth()
            .stillSpringPress(interaction, pressedScale = 0.985f)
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
                Box(
                    Modifier
                        .width(116.dp)
                        .aspectRatio(16f / 9f)
                        .clip(RoundedCornerShape(9.dp))
                        .background(palette.surfaceHighest),
                ) {
                    AsyncImage(
                        model = ImageRequest.Builder(context)
                            .data(validThumbUrl)
                            .memoryCacheKey(validThumbUrl)
                            .diskCacheKey(validThumbUrl)
                            .crossfade(160)
                            .build(),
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
                        color = if (item.completed && !item.isCurrent) palette.muted else palette.ink,
                        fontSize = 14.5.sp,
                        fontWeight = if (item.isCurrent) FontWeight.SemiBold else FontWeight.Medium,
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
                        style = TextStyle(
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
                                color = if (item.isCurrent) palette.accent else palette.muted,
                                fontSize = 12.sp,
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
    blur: Boolean,
    onDismiss: () -> Unit,
    onPlayFromStart: (() -> Unit)? = null,
    onResume: (() -> Unit)? = null,
    onToggleWatched: (() -> Unit)? = null,
) {
    val palette = LocalStillPalette.current
    AlphaSheet(onDismiss = onDismiss, blur = blur) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            BasicText(
                text = "Episode ${item.number}",
                style = TextStyle(color = palette.accent, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold),
            )
            BasicText(
                text = item.title,
                style = TextStyle(color = palette.ink, fontSize = 20.sp, fontWeight = FontWeight.SemiBold),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            item.jpTitle?.takeIf { it.isNotBlank() && !it.equals(item.title, ignoreCase = true) }?.let { jp ->
                BasicText(
                    text = jp,
                    style = TextStyle(color = palette.muted, fontSize = 12.5.sp),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (item.positionMs > 0L && !item.completed && onResume != null) {
                EpisodeActionSheetRow(
                    icon = AlphaIcon.PlayCircle,
                    label = "Resume from ${formatPlayerTime(item.positionMs)}",
                    highlighted = true,
                    onClick = {
                        onDismiss()
                        onResume()
                    },
                )
            }
            if (onPlayFromStart != null) {
                EpisodeActionSheetRow(
                    icon = if (item.positionMs > 0L && !item.completed) AlphaIcon.RestartAlt else AlphaIcon.Play,
                    label = if (item.positionMs > 0L && !item.completed) "Play from start" else "Play episode",
                    highlighted = item.positionMs <= 0L || item.completed,
                    onClick = {
                        onDismiss()
                        onPlayFromStart()
                    },
                )
            }
            if (onToggleWatched != null) {
                EpisodeActionSheetRow(
                    icon = if (item.completed) AlphaIcon.History else AlphaIcon.CheckCircle,
                    label = if (item.completed) "Mark unwatched" else "Mark watched",
                    highlighted = false,
                    onClick = {
                        onDismiss()
                        onToggleWatched()
                    },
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
    onClick: () -> Unit,
) {
    val palette = LocalStillPalette.current
    val interaction = remember { MutableInteractionSource() }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 50.dp)
            .stillSpringPress(interaction, pressedScale = 0.98f)
            .clip(RoundedCornerShape(14.dp))
            .background(if (highlighted) palette.accentDim else palette.surfaceHigh)
            .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        StillIcon(
            icon = icon,
            tint = if (highlighted) palette.accent else palette.ink,
            modifier = Modifier.size(20.dp),
        )
        BasicText(
            text = label,
            style = TextStyle(
                color = if (highlighted) palette.accent else palette.ink,
                fontSize = 15.sp,
                fontWeight = if (highlighted) FontWeight.SemiBold else FontWeight.Medium,
            ),
        )
    }
}
