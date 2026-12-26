package dev.nativeanime.alpha

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage

/**
 * Reusable episode row model shared between the Details episode browser
 * and the in-player episode picker. Never invents titles, thumbnails, or durations.
 */
@Immutable
internal data class BrowserEpisodeItem(
    val key: String,
    val number: Int,
    val title: String,
    val thumbnailUrl: String? = null,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val completed: Boolean = false,
    val isCurrent: Boolean = false,
    val isFixture: Boolean = false,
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
) {
    if (ranges.isEmpty()) return
    LazyRow(
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 20.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(ranges.size, key = { it }) { idx ->
            val range = ranges[idx]
            StillChip(
                label = "${range.first}–${range.last}",
                selected = idx == selectedIndex,
                onClick = { onSelect(idx) },
            )
        }
    }
}

@Composable
internal fun EpisodeBrowserRow(
    item: BrowserEpisodeItem,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interaction = remember { MutableInteractionSource() }
    val progressFraction = if (item.durationMs > 0L && item.positionMs > 0L && !item.completed) {
        (item.positionMs.toFloat() / item.durationMs.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }
    val containerColor = when {
        item.isCurrent -> Color(0xFF213635)
        item.completed -> StillColors.surfaceHigh.copy(alpha = 0.72f)
        else -> StillColors.surface
    }
    val subtitleText = when {
        item.isCurrent -> "Now playing"
        item.completed -> "Watched"
        item.durationMs > 0L && item.positionMs > 0L -> {
            val left = formatPlayerTime((item.durationMs - item.positionMs).coerceAtLeast(0L))
            "In progress · $left left"
        }
        item.positionMs > 0L -> "Resume from ${formatPlayerTime(item.positionMs)}"
        item.durationMs > 0L -> formatPlayerTime(item.durationMs)
        else -> null
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .stillSpringPress(interaction, pressedScale = 0.985f)
            .clip(RoundedCornerShape(14.dp))
            .background(containerColor)
            .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (!item.thumbnailUrl.isNullOrBlank()) {
                Box(
                    Modifier
                        .width(104.dp)
                        .height(58.dp)
                        .clip(RoundedCornerShape(9.dp))
                        .background(StillColors.surfaceHighest),
                ) {
                    AsyncImage(
                        model = item.thumbnailUrl,
                        contentDescription = null,
                        modifier = Modifier.matchParentSize(),
                        contentScale = ContentScale.Crop,
                    )
                    if (progressFraction > 0f || item.completed) {
                        Box(
                            Modifier
                                .align(Alignment.BottomStart)
                                .fillMaxWidth()
                                .height(3.dp)
                                .background(Color(0x66000000)),
                        ) {
                            Box(
                                Modifier
                                    .fillMaxWidth(if (item.completed) 1f else progressFraction)
                                    .height(3.dp)
                                    .background(StillColors.accent),
                            )
                        }
                    }
                }
            } else {
                Box(
                    Modifier
                        .width(42.dp)
                        .height(42.dp)
                        .clip(RoundedCornerShape(11.dp))
                        .background(if (item.isCurrent) StillColors.accent else StillColors.surfaceHigh),
                    contentAlignment = Alignment.Center,
                ) {
                    BasicText(
                        item.number.toString().padStart(2, '0'),
                        style = TextStyle(
                            color = if (item.isCurrent) StillColors.onAccent else if (item.completed) StillColors.subtle else StillColors.ink,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            fontFeatureSettings = "tnum",
                        ),
                    )
                }
            }

            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                BasicText(
                    text = if (item.thumbnailUrl.isNullOrBlank()) item.title else "${item.number}. ${item.title}",
                    style = TextStyle(
                        color = if (item.completed && !item.isCurrent) StillColors.muted else StillColors.ink,
                        fontSize = 14.5.sp,
                        fontWeight = if (item.isCurrent) FontWeight.SemiBold else FontWeight.Medium,
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (subtitleText != null) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        if (item.completed && !item.isCurrent) {
                            StillIcon(
                                icon = AlphaIcon.Check,
                                tint = StillColors.accent,
                                modifier = Modifier.size(13.dp),
                            )
                        }
                        BasicText(
                            text = subtitleText,
                            style = TextStyle(
                                color = if (item.isCurrent) StillColors.accent else StillColors.muted,
                                fontSize = 12.sp,
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (item.thumbnailUrl.isNullOrBlank() && progressFraction > 0f && !item.completed) {
                    Box(
                        Modifier
                            .padding(top = 2.dp)
                            .fillMaxWidth()
                            .height(3.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(Color(0x33D5EFE9)),
                    ) {
                        Box(
                            Modifier
                                .fillMaxWidth(progressFraction)
                                .height(3.dp)
                                .clip(RoundedCornerShape(2.dp))
                                .background(StillColors.accent),
                        )
                    }
                }
            }

            Box(
                Modifier
                    .size(34.dp)
                    .clip(RoundedCornerShape(percent = 50))
                    .background(if (item.isCurrent) StillColors.accent else StillColors.surfaceHighest),
                contentAlignment = Alignment.Center,
            ) {
                AlphaGlyph(
                    icon = AlphaIcon.Play,
                    tint = if (item.isCurrent) StillColors.onAccent else StillColors.accent,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}
