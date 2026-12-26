package dev.nativeanime.alpha

import android.content.Context
import android.provider.Settings
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Central Still design tokens evolving Alpha 09 into a cohesive, production design system.
 */
internal object StillColors {
    val background = Color(0xFF12181B)
    val surface = Color(0xFF1A2226)
    val surfaceHigh = Color(0xFF20292D)
    val surfaceHighest = Color(0xFF293539)
    val border = Color(0x1FD5EFE9)
    val borderStrong = Color(0x38D5EFE9)
    val ink = Color(0xFFF2F4F1)
    val muted = Color(0xFFA7B6B9)
    val subtle = Color(0xFF7F9195)
    val accent = Color(0xFFC4E7DE)
    val accentDim = Color(0x33C4E7DE)
    val onAccent = Color(0xFF133430)
    val secondaryButton = Color(0xFF283438)
    val error = Color(0xFFF2B8B5)
    val errorContainer = Color(0xFF3E2627)
    val scrim = Color(0x990B1012)
}

internal object StillSpacing {
    val screenHorizontal = 20.dp
    val sectionGap = 20.dp
    val itemGap = 12.dp
    val tightGap = 6.dp
    val cardRadius = 18.dp
    val posterRadius = 12.dp
    val pillRadius = 999.dp
}

internal object StillMotion {
    val spatialFast = spring<Float>(dampingRatio = 0.65f, stiffness = Spring.StiffnessMedium)
    val spatialDefault = spring<Float>(dampingRatio = 0.72f, stiffness = Spring.StiffnessMediumLow)
    val navPillSpring = spring<Float>(dampingRatio = 0.72f, stiffness = Spring.StiffnessMediumLow)
    val dpSpatial = spring<Dp>(dampingRatio = 0.68f, stiffness = Spring.StiffnessMediumLow)
    val colorEffect = spring<Color>(dampingRatio = 1f, stiffness = Spring.StiffnessMedium)
}

internal val LocalStillMotionEnabled = staticCompositionLocalOf { true }

internal fun systemAnimationsEnabled(context: Context): Boolean = runCatching {
    Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f
}.getOrDefault(true)

private val StillDarkColorScheme = darkColorScheme(
    primary = StillColors.accent,
    onPrimary = StillColors.onAccent,
    primaryContainer = Color(0xFF244540),
    onPrimaryContainer = StillColors.accent,
    secondary = Color(0xFF9EB5B2),
    onSecondary = Color(0xFF162C29),
    secondaryContainer = StillColors.secondaryButton,
    onSecondaryContainer = StillColors.ink,
    background = StillColors.background,
    onBackground = StillColors.ink,
    surface = StillColors.surface,
    onSurface = StillColors.ink,
    surfaceVariant = StillColors.surfaceHigh,
    onSurfaceVariant = StillColors.muted,
    surfaceContainerLowest = Color(0xFF0E1316),
    surfaceContainerLow = StillColors.surface,
    surfaceContainer = StillColors.surfaceHigh,
    surfaceContainerHigh = StillColors.surfaceHighest,
    surfaceContainerHighest = Color(0xFF313E43),
    outline = StillColors.borderStrong,
    outlineVariant = StillColors.border,
    error = StillColors.error,
    errorContainer = StillColors.errorContainer,
)

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun StillTheme(
    motionEnabled: Boolean = true,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val effectiveMotion = motionEnabled && remember(context) { systemAnimationsEnabled(context) }
    CompositionLocalProvider(LocalStillMotionEnabled provides effectiveMotion) {
        MaterialExpressiveTheme(
            colorScheme = StillDarkColorScheme,
            motionScheme = if (effectiveMotion) MotionScheme.expressive() else MotionScheme.standard(),
            content = content,
        )
    }
}

/**
 * Applies restrained spring press compression without allocating per-frame layers when idle.
 */
@Composable
internal fun Modifier.stillSpringPress(
    interactionSource: MutableInteractionSource,
    pressedScale: Float = 0.955f,
): Modifier {
    val motion = LocalStillMotionEnabled.current
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) pressedScale else 1f,
        animationSpec = if (motion) StillMotion.spatialFast else tween(0),
        label = "Still press scale",
    )
    return this.graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}

@Composable
internal fun StillIconButton(
    description: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    containerColor: Color = Color(0xD9162226),
    size: Dp = 44.dp,
    border: Boolean = true,
    haptic: Boolean = false,
    content: @Composable () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val haptics = LocalHapticFeedback.current
    Box(
        modifier = modifier
            .size(maxOf(size, 48.dp))
            .clickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                onClick = {
                    if (haptic) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onClick()
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .stillSpringPress(interaction, pressedScale = 0.91f)
                .size(size)
                .clip(RoundedCornerShape(percent = 50))
                .background(containerColor)
                .then(if (border) Modifier.border(1.dp, StillColors.border, RoundedCornerShape(percent = 50)) else Modifier)
                .semantics { contentDescription = description },
            contentAlignment = Alignment.Center,
        ) {
            content()
        }
    }
}

/**
 * Connected split-pill action button with morphing corner radius on press (M3 Expressive pattern).
 */
@Composable
internal fun StillSplitButton(
    text: String,
    glyph: AlphaIcon,
    primary: Boolean,
    solo: Boolean = false,
    trailingIcon: Boolean = false,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val motion = LocalStillMotionEnabled.current
    val haptics = LocalHapticFeedback.current
    val innerRadius by animateDpAsState(
        targetValue = if (pressed) 14.dp else 7.dp,
        animationSpec = if (motion) StillMotion.dpSpatial else tween(0),
        label = "Split button inner radius",
    )
    val shape: Shape = when {
        solo -> RoundedCornerShape(percent = 50)
        primary -> RoundedCornerShape(topStart = 22.dp, bottomStart = 22.dp, topEnd = innerRadius, bottomEnd = innerRadius)
        else -> RoundedCornerShape(topStart = innerRadius, bottomStart = innerRadius, topEnd = 22.dp, bottomEnd = 22.dp)
    }
    val tint = if (primary) StillColors.onAccent else StillColors.ink
    val bg by animateColorAsState(
        targetValue = when {
            primary && pressed -> Color(0xFFAAD8CC)
            primary -> StillColors.accent
            pressed -> Color(0xFF334347)
            else -> StillColors.secondaryButton
        },
        animationSpec = if (motion) StillMotion.colorEffect else tween(0),
        label = "Split button bg",
    )
    Box(
        Modifier
            .heightIn(min = 48.dp)
            .clickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                onClick = {
                    if (primary) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onClick()
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            Modifier
                .stillSpringPress(interaction, pressedScale = 0.96f)
                .clip(shape)
                .background(bg)
                .then(if (!primary) Modifier.border(1.dp, StillColors.border, shape) else Modifier)
                .heightIn(min = 42.dp)
                .padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (!trailingIcon) AlphaGlyph(glyph, tint, Modifier.size(17.dp), stroke = 2.1f)
            BasicText(
                text,
                style = TextStyle(color = tint, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold),
                maxLines = 1,
            )
            if (trailingIcon) AlphaGlyph(glyph, tint, Modifier.size(15.dp), stroke = 2.2f)
        }
    }
}

@Composable
internal fun StillSectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    trailing: String? = null,
    onTrailingClick: (() -> Unit)? = null,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        BasicText(
            title,
            style = TextStyle(color = StillColors.ink, fontSize = 19.sp, fontWeight = FontWeight.SemiBold),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (trailing != null) {
            val clickableModifier = if (onTrailingClick != null) {
                Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .clickable(role = Role.Button, onClick = onTrailingClick)
                    .padding(horizontal = 10.dp, vertical = 6.dp)
            } else {
                Modifier.padding(vertical = 6.dp)
            }
            BasicText(
                trailing,
                style = TextStyle(
                    color = if (onTrailingClick != null) StillColors.accent else StillColors.muted,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                ),
                modifier = clickableModifier,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun StillLoadingView(
    label: String = "Loading…",
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth().padding(vertical = 28.dp, horizontal = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        LoadingIndicator(
            modifier = Modifier.size(40.dp),
            color = StillColors.accent,
        )
        BasicText(
            label,
            style = TextStyle(color = StillColors.muted, fontSize = 13.sp),
        )
    }
}

@Composable
internal fun StillStatusCard(
    title: String,
    subtitle: String? = null,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    isError: Boolean = false,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(StillSpacing.cardRadius))
            .background(if (isError) StillColors.errorContainer.copy(alpha = 0.55f) else StillColors.surfaceHigh)
            .border(1.dp, if (isError) StillColors.error.copy(alpha = 0.25f) else StillColors.border, RoundedCornerShape(StillSpacing.cardRadius))
            .padding(horizontal = 18.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        BasicText(
            title,
            style = TextStyle(
                color = if (isError) StillColors.error else StillColors.ink,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
            ),
        )
        if (!subtitle.isNullOrBlank()) {
            BasicText(
                subtitle,
                style = TextStyle(color = StillColors.muted, fontSize = 13.sp, lineHeight = 18.sp),
            )
        }
        if (actionLabel != null && onAction != null) {
            Box(Modifier.padding(top = 6.dp)) {
                StillChip(label = actionLabel, selected = true, onClick = onAction)
            }
        }
    }
}

@Composable
internal fun StillChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interaction = remember { MutableInteractionSource() }
    val motion = LocalStillMotionEnabled.current
    val bg by animateColorAsState(
        targetValue = if (selected) StillColors.accent else StillColors.surfaceHighest,
        animationSpec = if (motion) StillMotion.colorEffect else tween(0),
        label = "Chip bg",
    )
    val fg = if (selected) StillColors.onAccent else StillColors.ink
    val shape = RoundedCornerShape(if (selected) 16.dp else 12.dp)
    Box(
        modifier = modifier
            .stillSpringPress(interaction, pressedScale = 0.94f)
            .clip(shape)
            .background(bg)
            .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick)
            .heightIn(min = 38.dp)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        BasicText(
            label,
            style = TextStyle(
                color = fg,
                fontSize = 12.5.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            ),
            maxLines = 1,
        )
    }
}

@Composable
internal fun StillSwitchRow(
    label: String,
    checked: Boolean,
    subtitle: String? = null,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clickable(enabled = enabled, role = Role.Switch) {
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onCheckedChange(!checked)
            }
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            BasicText(
                label,
                style = TextStyle(
                    color = if (enabled) StillColors.ink else StillColors.subtle,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                ),
            )
            if (!subtitle.isNullOrBlank()) {
                BasicText(
                    subtitle,
                    style = TextStyle(color = StillColors.muted, fontSize = 12.sp, lineHeight = 16.sp),
                )
            }
        }
        Switch(
            checked = checked,
            onCheckedChange = {
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onCheckedChange(it)
            },
            enabled = enabled,
            colors = SwitchDefaults.colors(
                checkedTrackColor = StillColors.accent,
                checkedThumbColor = StillColors.onAccent,
                uncheckedTrackColor = StillColors.surfaceHighest,
                uncheckedThumbColor = StillColors.muted,
                uncheckedBorderColor = StillColors.borderStrong,
            ),
        )
    }
}
