package dev.nativeanime.alpha

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale

internal enum class StillBadgeTone {
    Rating,
    Episode,
    Format,
    Year,
    Airing,
    Upcoming,
    Finished,
    Paused,
    Certification,
    Audio,
    Engine,
    Neutral,
}

@Immutable
internal data class StillBadgeColors(
    val container: Color,
    val content: Color,
    val border: Color = Color.Transparent,
)

internal val StillAsymmetricBadgeShape: Shape = RoundedCornerShape(
    topStart = 10.dp,
    topEnd = 5.dp,
    bottomEnd = 10.dp,
    bottomStart = 5.dp,
)

internal val StillPillBadgeShape: Shape = RoundedCornerShape(999.dp)

internal fun stillConnectedBadgeShape(index: Int, count: Int): Shape {
    if (count <= 1) return StillPillBadgeShape
    return when (index) {
        0 -> RoundedCornerShape(topStart = 999.dp, bottomStart = 999.dp, topEnd = 4.dp, bottomEnd = 4.dp)
        count - 1 -> RoundedCornerShape(topStart = 4.dp, bottomStart = 4.dp, topEnd = 999.dp, bottomEnd = 999.dp)
        else -> RoundedCornerShape(4.dp)
    }
}

internal fun formatCommunityRating(averageScore: Int?): String? {
    val score = averageScore ?: return null
    if (score !in 1..100) return null
    return String.format(Locale.US, "%.1f", score / 10f)
}

internal fun formatAnimeFormatLabel(raw: String?): String? {
    val clean = raw?.trim()?.uppercase(Locale.US)?.takeIf { it.isNotEmpty() } ?: return null
    return when (clean) {
        "TV" -> "TV"
        "TV_SHORT" -> "SHORT"
        "MOVIE" -> "MOVIE"
        "OVA" -> "OVA"
        "ONA" -> "ONA"
        "SPECIAL" -> "SPECIAL"
        "MUSIC" -> "MUSIC"
        else -> clean.replace('_', ' ')
    }
}

internal fun formatAnimeStatusInfo(raw: String?): Pair<String, StillBadgeTone>? {
    val clean = raw?.trim()?.uppercase(Locale.US)?.takeIf { it.isNotEmpty() } ?: return null
    return when (clean) {
        "RELEASING" -> "Airing" to StillBadgeTone.Airing
        "NOT_YET_RELEASED" -> "Upcoming" to StillBadgeTone.Upcoming
        "FINISHED" -> "Finished" to StillBadgeTone.Finished
        "HIATUS" -> "Hiatus" to StillBadgeTone.Paused
        "CANCELLED" -> "Cancelled" to StillBadgeTone.Paused
        else -> null
    }
}

internal fun normalizeVideoCodecLabel(raw: String?): String? {
    val clean = raw?.trim()?.lowercase(Locale.US)?.takeIf { it.isNotEmpty() } ?: return null
    return when {
        "hevc" in clean || "h265" in clean || "h.265" in clean || "hev1" in clean || "hvc1" in clean -> "HEVC"
        "av01" in clean || "av1" in clean -> "AV1"
        "vp9" in clean || "vp09" in clean -> "VP9"
        "avc" in clean || "h264" in clean || "h.264" in clean -> "H.264"
        else -> null
    }
}

@Composable
internal fun resolveBadgeColors(
    tone: StillBadgeTone,
    palette: StillPalette = LocalStillPalette.current,
    overArtwork: Boolean = false,
): StillBadgeColors {
    val base = if (palette.isDark) {
        when (tone) {
            StillBadgeTone.Rating -> StillBadgeColors(
                container = Color(0xFF3E2E0A),
                content = Color(0xFFFFD66B),
                border = Color(0x4DFFD66B),
            )
            StillBadgeTone.Episode -> StillBadgeColors(
                container = lerp(palette.surfaceHigh, palette.accent, 0.28f),
                content = palette.accent,
                border = palette.accent.copy(alpha = 0.28f),
            )
            StillBadgeTone.Format -> StillBadgeColors(
                container = lerp(palette.surfaceHigh, palette.tertiary, 0.24f),
                content = palette.tertiary,
                border = palette.tertiary.copy(alpha = 0.22f),
            )
            StillBadgeTone.Year -> StillBadgeColors(
                container = palette.surfaceHighest,
                content = palette.ink,
                border = palette.border,
            )
            StillBadgeTone.Airing -> StillBadgeColors(
                container = palette.positiveContainer,
                content = palette.positive,
                border = palette.positive.copy(alpha = 0.26f),
            )
            StillBadgeTone.Upcoming -> StillBadgeColors(
                container = palette.tertiaryContainer,
                content = palette.onTertiaryContainer,
                border = palette.tertiary.copy(alpha = 0.26f),
            )
            StillBadgeTone.Finished -> StillBadgeColors(
                container = palette.surfaceHigh,
                content = palette.muted,
                border = palette.border,
            )
            StillBadgeTone.Paused -> StillBadgeColors(
                container = palette.errorContainer,
                content = palette.error,
                border = palette.error.copy(alpha = 0.25f),
            )
            StillBadgeTone.Certification -> StillBadgeColors(
                container = palette.surfaceHighest,
                content = palette.ink,
                border = palette.ink.copy(alpha = 0.25f),
            )
            StillBadgeTone.Audio -> StillBadgeColors(
                container = lerp(palette.surfaceHigh, palette.positive, 0.24f),
                content = palette.positive,
            )
            StillBadgeTone.Engine -> StillBadgeColors(
                container = palette.accent,
                content = palette.onAccent,
            )
            StillBadgeTone.Neutral -> StillBadgeColors(
                container = palette.surfaceHigh,
                content = palette.ink,
                border = palette.border,
            )
        }
    } else {
        when (tone) {
            StillBadgeTone.Rating -> StillBadgeColors(
                container = Color(0xFFFFECB8),
                content = Color(0xFF6B4300),
                border = Color(0x336B4300),
            )
            StillBadgeTone.Episode -> StillBadgeColors(
                container = lerp(palette.surface, palette.accent, 0.20f),
                content = palette.accent,
                border = palette.accent.copy(alpha = 0.24f),
            )
            StillBadgeTone.Format -> StillBadgeColors(
                container = palette.tertiaryContainer,
                content = palette.onTertiaryContainer,
                border = palette.tertiary.copy(alpha = 0.20f),
            )
            StillBadgeTone.Year -> StillBadgeColors(
                container = palette.surfaceHighest,
                content = palette.ink,
                border = palette.border,
            )
            StillBadgeTone.Airing -> StillBadgeColors(
                container = palette.positiveContainer,
                content = palette.onPositiveContainer,
                border = palette.positive.copy(alpha = 0.24f),
            )
            StillBadgeTone.Upcoming -> StillBadgeColors(
                container = palette.tertiaryContainer,
                content = palette.onTertiaryContainer,
                border = palette.tertiary.copy(alpha = 0.22f),
            )
            StillBadgeTone.Finished -> StillBadgeColors(
                container = palette.surfaceHigh,
                content = palette.muted,
                border = palette.border,
            )
            StillBadgeTone.Paused -> StillBadgeColors(
                container = palette.errorContainer,
                content = palette.onErrorContainer,
                border = palette.error.copy(alpha = 0.24f),
            )
            StillBadgeTone.Certification -> StillBadgeColors(
                container = palette.surface,
                content = palette.ink,
                border = palette.borderStrong,
            )
            StillBadgeTone.Audio -> StillBadgeColors(
                container = palette.positiveContainer,
                content = palette.onPositiveContainer,
            )
            StillBadgeTone.Engine -> StillBadgeColors(
                container = palette.accent,
                content = palette.onAccent,
            )
            StillBadgeTone.Neutral -> StillBadgeColors(
                container = palette.surfaceHigh,
                content = palette.ink,
                border = palette.border,
            )
        }
    }
    if (!overArtwork) return base
    val alphaContainer = base.container.copy(alpha = if (palette.isDark) 0.90f else 0.94f)
    return base.copy(container = alphaContainer)
}

@Composable
internal fun StillExpressiveBadge(
    label: String,
    tone: StillBadgeTone,
    modifier: Modifier = Modifier,
    leadingIcon: AlphaIcon? = null,
    shape: Shape = StillAsymmetricBadgeShape,
    compact: Boolean = false,
    overArtwork: Boolean = false,
    contentDescriptionText: String? = null,
) {
    val colors = resolveBadgeColors(tone = tone, overArtwork = overArtwork)
    Row(
        modifier = modifier
            .then(
                if (contentDescriptionText != null) {
                    Modifier.semantics { contentDescription = contentDescriptionText }
                } else {
                    Modifier
                },
            )
            .clip(shape)
            .background(colors.container)
            .then(
                if (colors.border != Color.Transparent) {
                    Modifier.border(0.75.dp, colors.border, shape)
                } else {
                    Modifier
                },
            )
            .padding(
                horizontal = if (compact) 7.dp else 9.dp,
                vertical = if (compact) 3.dp else 4.dp,
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (compact) 3.dp else 4.dp),
    ) {
        if (leadingIcon != null) {
            StillIcon(
                icon = leadingIcon,
                tint = colors.content,
                modifier = Modifier.size(if (compact) 11.dp else 13.dp),
                filled = true,
            )
        }
        BasicText(
            text = label,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = TextStyle(
                fontFamily = StillTitleFont,
                color = colors.content,
                fontSize = if (compact) 10.sp else 11.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.2.sp,
                fontFeatureSettings = "tnum",
            ),
        )
    }
}

@Composable
internal fun StillRatingBadge(
    averageScore: Int?,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    overArtwork: Boolean = false,
) {
    val formatted = formatCommunityRating(averageScore) ?: return
    StillExpressiveBadge(
        label = formatted,
        tone = StillBadgeTone.Rating,
        leadingIcon = AlphaIcon.Star,
        shape = if (compact) StillAsymmetricBadgeShape else StillPillBadgeShape,
        compact = compact,
        overArtwork = overArtwork,
        contentDescriptionText = "Community rating $formatted out of 10",
        modifier = modifier,
    )
}

@Composable
internal fun StillEpisodeBadge(
    episodeCount: Int?,
    modifier: Modifier = Modifier,
    labelOverride: String? = null,
    compact: Boolean = false,
    overArtwork: Boolean = false,
) {
    val text = labelOverride ?: episodeCount?.takeIf { it > 0 }?.let { "$it EP" } ?: return
    StillExpressiveBadge(
        label = text,
        tone = StillBadgeTone.Episode,
        compact = compact,
        overArtwork = overArtwork,
        modifier = modifier,
    )
}

@Composable
internal fun StillFormatBadge(
    format: String?,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    val label = formatAnimeFormatLabel(format) ?: return
    StillExpressiveBadge(
        label = label,
        tone = StillBadgeTone.Format,
        compact = compact,
        modifier = modifier,
    )
}

@Composable
internal fun StillStatusBadge(
    status: String?,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    val (label, tone) = formatAnimeStatusInfo(status) ?: return
    StillExpressiveBadge(
        label = label,
        tone = tone,
        compact = compact,
        modifier = modifier,
    )
}

@Composable
internal fun StillYearBadge(
    year: Int?,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    if (year == null || year !in 1900..2100) return
    StillExpressiveBadge(
        label = year.toString(),
        tone = StillBadgeTone.Year,
        compact = compact,
        modifier = modifier,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun StillAnimeMetadataBadgeGroup(
    averageScore: Int?,
    format: String?,
    year: Int?,
    episodes: Int?,
    status: String?,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    badgePrefs: MetadataBadgePrefs = LocalStillThemeConfig.current.badgePrefs,
) {
    val hasAny = (badgePrefs.showRatings && formatCommunityRating(averageScore) != null) ||
        (badgePrefs.showFormat && formatAnimeFormatLabel(format) != null) ||
        (badgePrefs.showYear && year != null) ||
        (badgePrefs.showEpisodeCounts && (episodes ?: 0) > 0) ||
        (badgePrefs.showStatus && formatAnimeStatusInfo(status) != null)
    if (!hasAny) return

    FlowRow(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(if (compact) 5.dp else 6.dp),
        verticalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 6.dp),
    ) {
        if (badgePrefs.showRatings) StillRatingBadge(averageScore, compact = compact)
        if (badgePrefs.showFormat) StillFormatBadge(format, compact = compact)
        if (badgePrefs.showYear) StillYearBadge(year, compact = compact)
        if (badgePrefs.showEpisodeCounts) StillEpisodeBadge(episodes, compact = compact)
        if (badgePrefs.showStatus) StillStatusBadge(status, compact = compact)
    }
}

@Composable
internal fun StillPlayerInfoBadgeGroup(
    qualityLabel: String?,
    codecLabel: String?,
    audioLabel: String?,
    engineLabel: String?,
    providerName: String?,
    prefs: PlayerInfoBadgePrefs,
    modifier: Modifier = Modifier,
) {
    val items = buildList {
        if (prefs.showQuality && !qualityLabel.isNullOrBlank()) {
            add(qualityLabel to StillBadgeTone.Episode)
        }
        if (prefs.showCodec && !codecLabel.isNullOrBlank()) {
            add(codecLabel to StillBadgeTone.Format)
        }
        if (prefs.showAudio && !audioLabel.isNullOrBlank()) {
            add(audioLabel to StillBadgeTone.Audio)
        }
        if (prefs.showEngine && !engineLabel.isNullOrBlank()) {
            add(engineLabel to StillBadgeTone.Engine)
        }
        if (prefs.showProvider && !providerName.isNullOrBlank()) {
            add(providerName to StillBadgeTone.Neutral)
        }
    }
    if (items.isEmpty()) return

    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        items.forEachIndexed { idx, (label, tone) ->
            StillExpressiveBadge(
                label = label,
                tone = tone,
                shape = stillConnectedBadgeShape(idx, items.size),
                compact = true,
                overArtwork = true,
            )
        }
    }
}

/**
 * Material 3 Expressive interactive filter chip with animated checkmark,
 * shape morphing, spring press feedback, and accessible selected semantics.
 */
@Composable
internal fun StillFilterChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    leadingIcon: AlphaIcon? = null,
    badgeCount: Int = 0,
    enabled: Boolean = true,
) {
    val palette = LocalStillPalette.current
    val motion = LocalStillMotionEnabled.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val haptics = rememberStillHaptics()

    val bg by animateColorAsState(
        targetValue = when {
            !enabled -> palette.surfaceHigh.copy(alpha = 0.5f)
            selected -> palette.accent
            else -> palette.surfaceHighest
        },
        animationSpec = if (motion) StillMotion.colorEffect else tween(0),
        label = "Filter chip bg",
    )
    val fg = when {
        !enabled -> palette.subtle
        selected -> palette.onAccent
        else -> palette.ink
    }
    val corner by animateDpAsState(
        targetValue = when {
            pressed -> 10.dp
            selected -> 999.dp
            else -> 12.dp
        },
        animationSpec = if (motion) StillMotion.dpSpatial else tween(0),
        label = "Filter chip corner",
    )
    val shape = RoundedCornerShape(corner)

    Box(
        modifier = modifier
            .heightIn(min = 40.dp)
            .clickable(
                enabled = enabled,
                interactionSource = interaction,
                indication = null,
                role = Role.Checkbox,
                onClick = {
                    haptics(StillHaptic.Tap)
                    onClick()
                },
            )
            .semantics { this.selected = selected },
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = Modifier
                .then(if (enabled) Modifier.stillSpringPress(interaction, pressedScale = 0.94f) else Modifier)
                .clip(shape)
                .background(bg)
                .then(
                    if (!selected) Modifier.border(0.75.dp, palette.border, shape) else Modifier,
                )
                .heightIn(min = 34.dp)
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            AnimatedVisibility(
                visible = selected && leadingIcon == null,
                enter = if (motion) fadeIn(tween(150)) + expandHorizontally() else fadeIn(tween(0)),
                exit = if (motion) fadeOut(tween(120)) + shrinkHorizontally() else fadeOut(tween(0)),
            ) {
                StillIcon(AlphaIcon.Check, fg, Modifier.size(14.dp))
            }
            if (leadingIcon != null) {
                StillIcon(leadingIcon, fg, Modifier.size(14.dp))
            }
            BasicText(
                text = label,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = TextStyle(
                    fontFamily = StillTitleFont,
                    color = fg,
                    fontSize = 12.5.sp,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
                ),
            )
            if (badgeCount > 0) {
                Box(
                    Modifier
                        .clip(StillPillBadgeShape)
                        .background(if (selected) fg.copy(alpha = 0.22f) else palette.accent)
                        .padding(horizontal = 5.dp, vertical = 1.dp),
                ) {
                    BasicText(
                        text = badgeCount.toString(),
                        style = TextStyle(
                            fontFamily = StillTitleFont,
                            color = if (selected) fg else palette.onAccent,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.ExtraBold,
                            fontFeatureSettings = "tnum",
                        ),
                    )
                }
            }
        }
    }
}
