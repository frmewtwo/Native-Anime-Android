package dev.nativeanime.alpha

import android.content.Context
import android.os.Build
import android.provider.Settings
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Central Still design tokens backed dynamically by [LocalStillPalette].
 */
internal object StillColors {
    val background: Color
        @Composable @ReadOnlyComposable get() = LocalStillPalette.current.background

    val surface: Color
        @Composable @ReadOnlyComposable get() = LocalStillPalette.current.surface

    val surfaceHigh: Color
        @Composable @ReadOnlyComposable get() = LocalStillPalette.current.surfaceHigh

    val surfaceHighest: Color
        @Composable @ReadOnlyComposable get() = LocalStillPalette.current.surfaceHighest

    val border: Color
        @Composable @ReadOnlyComposable get() = LocalStillPalette.current.border

    val borderStrong: Color
        @Composable @ReadOnlyComposable get() = LocalStillPalette.current.borderStrong

    val ink: Color
        @Composable @ReadOnlyComposable get() = LocalStillPalette.current.ink

    val muted: Color
        @Composable @ReadOnlyComposable get() = LocalStillPalette.current.muted

    val subtle: Color
        @Composable @ReadOnlyComposable get() = LocalStillPalette.current.subtle

    val accent: Color
        @Composable @ReadOnlyComposable get() = LocalStillPalette.current.accent

    val accentDim: Color
        @Composable @ReadOnlyComposable get() = LocalStillPalette.current.accentDim

    val onAccent: Color
        @Composable @ReadOnlyComposable get() = LocalStillPalette.current.onAccent

    val secondaryButton: Color
        @Composable @ReadOnlyComposable get() = LocalStillPalette.current.secondaryButton

    val error: Color
        @Composable @ReadOnlyComposable get() = LocalStillPalette.current.error

    val errorContainer: Color
        @Composable @ReadOnlyComposable get() = LocalStillPalette.current.errorContainer

    val scrim: Color
        @Composable @ReadOnlyComposable get() = LocalStillPalette.current.scrim

    val navCapsuleBg: Color
        @Composable @ReadOnlyComposable get() = LocalStillPalette.current.navCapsuleBg

    val navCapsuleFallbackBg: Color
        @Composable @ReadOnlyComposable get() = LocalStillPalette.current.navCapsuleFallbackBg

    val navInactiveInk: Color
        @Composable @ReadOnlyComposable get() = LocalStillPalette.current.navInactiveInk

    val sheetBg: Color
        @Composable @ReadOnlyComposable get() = LocalStillPalette.current.sheetBg

    val sheetFallbackBg: Color
        @Composable @ReadOnlyComposable get() = LocalStillPalette.current.sheetFallbackBg

    val sheetHandle: Color
        @Composable @ReadOnlyComposable get() = LocalStillPalette.current.sheetHandle

    val isDark: Boolean
        @Composable @ReadOnlyComposable get() = LocalStillPalette.current.isDark
}

internal val StillTitleFont = FontFamily(
    listOf(FontWeight.Normal, FontWeight.Medium, FontWeight.SemiBold, FontWeight.Bold, FontWeight.ExtraBold)
        .map { weight ->
            Font(
                R.font.plus_jakarta_sans,
                weight = weight,
                variationSettings = FontVariation.Settings(FontVariation.weight(weight.weight)),
            )
        },
)

internal val StillForcedSubtitleAccent = Color(0xFFF2CA85)

internal object StillSpacing {
    val screenHorizontal = 20.dp
    val sectionGap = 20.dp
    val itemGap = 12.dp
    val tightGap = 6.dp
    val cardRadius = 22.dp
    val posterRadius = 12.dp
    val pillRadius = 999.dp
}

internal object StillMotion {
    val spatialFast = spring<Float>(dampingRatio = Spring.DampingRatioLowBouncy, stiffness = Spring.StiffnessMedium)
    val spatialDefault = spring<Float>(dampingRatio = Spring.DampingRatioLowBouncy, stiffness = Spring.StiffnessMediumLow)
    val effectsFast = spring<Float>(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMedium)
    val navPillSpring = spring<Float>(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMedium)
    val dpSpatial = spring<Dp>(dampingRatio = spatialDefault.dampingRatio, stiffness = spatialDefault.stiffness)
    val colorEffect = spring<Color>(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMedium)
    val fadeSpec = tween<Float>(durationMillis = 160)
}

internal val LocalStillMotionEnabled = staticCompositionLocalOf { true }

internal fun systemAnimationsEnabled(context: Context): Boolean = runCatching {
    Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f
}.getOrDefault(true)

internal fun relativeLuminance(color: Color): Float {
    fun linearize(channel: Float): Float = if (channel <= 0.04045f) {
        channel / 12.92f
    } else {
        ((channel + 0.055f) / 1.055f).toDouble().pow(2.4).toFloat()
    }
    val r = linearize(color.red)
    val g = linearize(color.green)
    val b = linearize(color.blue)
    return 0.2126f * r + 0.7152f * g + 0.0722f * b
}

internal fun contrastRatio(foreground: Color, background: Color): Float {
    val l1 = relativeLuminance(foreground)
    val l2 = relativeLuminance(background)
    val lighter = max(l1, l2)
    val darker = min(l1, l2)
    return (lighter + 0.05f) / (darker + 0.05f)
}

internal fun resolveAccessibleOnAccent(accent: Color): Color {
    val brandDark = StillPalette.DefaultDark.onAccent
    val neutralDark = Color(0xFF0E1416)
    val light = Color(0xFFFFFFFF)

    val brandDarkContrast = contrastRatio(brandDark, accent)
    val neutralDarkContrast = contrastRatio(neutralDark, accent)
    val lightContrast = contrastRatio(light, accent)

    return when {
        brandDarkContrast >= 4.5f && brandDarkContrast >= lightContrast -> brandDark
        neutralDarkContrast >= 4.5f && neutralDarkContrast >= lightContrast -> neutralDark
        lightContrast >= 4.5f -> light
        contrastRatio(Color.Black, accent) >= lightContrast -> Color.Black
        else -> light
    }
}

private fun presetAccentForBrightness(preset: StillAccentPreset, isDark: Boolean): Color {
    if (isDark) return Color(preset.colorArgb)
    return when (preset) {
        StillAccentPreset.Mint -> Color(0xFF1C6B5D)
        StillAccentPreset.Lavender -> Color(0xFF5B4399)
        StillAccentPreset.OceanBlue -> Color(0xFF1C5D99)
        StillAccentPreset.Rose -> Color(0xFF9E3B5C)
        StillAccentPreset.Amber -> Color(0xFF8A5A10)
        StillAccentPreset.Neutral -> Color(0xFF455054)
    }
}

private fun ensureSurfaceVisibility(accent: Color, surface: Color, isDark: Boolean): Color {
    if (contrastRatio(accent, surface) >= 3.0f) return accent
    val target = if (isDark) Color(0xFFF2F4F1) else Color(0xFF11181A)
    var candidate = accent
    for (step in 1..6) {
        candidate = lerp(accent, target, step * 0.14f)
        if (contrastRatio(candidate, surface) >= 3.5f) return candidate
    }
    return candidate
}

internal fun generateStillPalette(
    config: StillThemeConfig,
    systemDark: Boolean,
    dynamicScheme: ColorScheme? = null,
): StillPalette {
    val isDark = when (config.mode) {
        StillThemeMode.StillDark -> true
        StillThemeMode.Amoled -> true
        StillThemeMode.Light -> false
        StillThemeMode.System -> systemDark
    }

    val mintDefault = if (isDark) StillPalette.DefaultDark.accent else Color(0xFF1C6B5D)

    val (background, surface, surfaceHigh, surfaceHighest, ink, muted, subtle, secondaryButton, error, errorContainer, scrim, navCapsuleBg, navCapsuleFallbackBg, navInactiveInk, sheetBg, sheetFallbackBg, sheetHandle) =
        when {
            config.surfaceSource == StillSurfaceSource.MaterialYou && dynamicScheme != null -> {
                val bg = if (config.mode == StillThemeMode.Amoled) Color(0xFF000000) else dynamicScheme.background
                val surf = if (config.mode == StillThemeMode.Amoled) {
                    dynamicScheme.surfaceContainerLowest
                } else {
                    dynamicScheme.surfaceContainerLow
                }
                val surfHigh = dynamicScheme.surfaceContainer
                val surfHighest = dynamicScheme.surfaceContainerHigh
                val sheetSolid = dynamicScheme.surfaceContainerHigh.copy(alpha = 1f)
                StillSurfaceSet(
                    background = bg,
                    surface = surf,
                    surfaceHigh = surfHigh,
                    surfaceHighest = surfHighest,
                    ink = dynamicScheme.onSurface,
                    muted = dynamicScheme.onSurfaceVariant,
                    subtle = dynamicScheme.outline,
                    secondaryButton = dynamicScheme.secondaryContainer,
                    error = dynamicScheme.error,
                    errorContainer = dynamicScheme.errorContainer,
                    scrim = Color(if (isDark) 0xA6000000.toInt() else 0x66000000),
                    navCapsuleBg = surfHigh.copy(alpha = if (isDark) 0.78f else 0.84f),
                    navCapsuleFallbackBg = surfHigh.copy(alpha = 0.96f),
                    navInactiveInk = dynamicScheme.onSurfaceVariant,
                    sheetBg = sheetSolid.copy(alpha = if (isDark) 0.86f else 0.92f),
                    sheetFallbackBg = sheetSolid,
                    sheetHandle = dynamicScheme.outline,
                )
            }
            config.mode == StillThemeMode.Amoled -> {
                StillSurfaceSet(
                    background = Color(0xFF000000),
                    surface = Color(0xFF0B0E10),
                    surfaceHigh = Color(0xFF12171A),
                    surfaceHighest = Color(0xFF1A2024),
                    ink = Color(0xFFF4F6F4),
                    muted = Color(0xFFA0AEB2),
                    subtle = Color(0xFF738286),
                    secondaryButton = Color(0xFF1C2327),
                    error = Color(0xFFF2B8B5),
                    errorContainer = Color(0xFF3B1F21),
                    scrim = Color(0xB3000000),
                    navCapsuleBg = Color(0xC0050708),
                    navCapsuleFallbackBg = Color(0xF2080B0D),
                    navInactiveInk = Color(0xFFBFCACE),
                    sheetBg = Color(0xE00C1012),
                    sheetFallbackBg = Color(0xFF0E1215),
                    sheetHandle = Color(0xFF4A565B),
                )
            }
            isDark -> with(StillPalette.DefaultDark) {
                StillSurfaceSet(
                    background = background,
                    surface = surface,
                    surfaceHigh = surfaceHigh,
                    surfaceHighest = surfaceHighest,
                    ink = ink,
                    muted = muted,
                    subtle = subtle,
                    secondaryButton = secondaryButton,
                    error = error,
                    errorContainer = errorContainer,
                    scrim = scrim,
                    navCapsuleBg = navCapsuleBg,
                    navCapsuleFallbackBg = navCapsuleFallbackBg,
                    navInactiveInk = navInactiveInk,
                    sheetBg = sheetBg,
                    sheetFallbackBg = sheetFallbackBg,
                    sheetHandle = sheetHandle,
                )
            }
            else -> {
                StillSurfaceSet(
                    background = Color(0xFFF5F7F6),
                    surface = Color(0xFFFFFFFF),
                    surfaceHigh = Color(0xFFE9EFEA),
                    surfaceHighest = Color(0xFFDFE7E2),
                    ink = Color(0xFF11181A),
                    muted = Color(0xFF4A595D),
                    subtle = Color(0xFF68787C),
                    secondaryButton = Color(0xFFE1E8E4),
                    error = Color(0xFFB3261E),
                    errorContainer = Color(0xFFF9DEDC),
                    scrim = Color(0x660B1012),
                    navCapsuleBg = Color(0xCCF2F6F4),
                    navCapsuleFallbackBg = Color(0xF5F4F8F6),
                    navInactiveInk = Color(0xFF415054),
                    sheetBg = Color(0xEBFAFDFB),
                    sheetFallbackBg = Color(0xFFFFFFFF),
                    sheetHandle = Color(0xFF9AA8AB),
                )
            }
        }

    val rawAccent = when (config.accentSource) {
        StillAccentSource.StillMint -> mintDefault
        StillAccentSource.MaterialYou -> dynamicScheme?.primary ?: mintDefault
        StillAccentSource.Preset -> presetAccentForBrightness(config.accentPreset, isDark)
        StillAccentSource.Custom -> {
            val opaque = Color((config.customAccentArgb or 0xFF000000L).toInt())
            ensureSurfaceVisibility(opaque, surface, isDark)
        }
    }

    val accent = ensureSurfaceVisibility(rawAccent, surface, isDark)
    val onAccent = resolveAccessibleOnAccent(accent)
    val accentDim = accent.copy(alpha = if (isDark) 0.20f else 0.14f)

    val isDefaultDarkMint =
        config.mode != StillThemeMode.Amoled &&
            isDark &&
            config.accentSource == StillAccentSource.StillMint

    val border = when {
        isDefaultDarkMint -> Color(0x1FD5EFE9)
        isDark -> accent.copy(alpha = 0.13f)
        else -> Color(0x1F121A1D)
    }
    val borderStrong = when {
        isDefaultDarkMint -> Color(0x38D5EFE9)
        isDark -> accent.copy(alpha = 0.25f)
        else -> Color(0x38121A1D)
    }

    return StillPalette(
        background = background,
        surface = surface,
        surfaceHigh = surfaceHigh,
        surfaceHighest = surfaceHighest,
        border = border,
        borderStrong = borderStrong,
        ink = ink,
        muted = muted,
        subtle = subtle,
        accent = accent,
        accentDim = accentDim,
        onAccent = onAccent,
        secondaryButton = secondaryButton,
        error = error,
        errorContainer = errorContainer,
        scrim = scrim,
        navCapsuleBg = navCapsuleBg,
        navCapsuleFallbackBg = navCapsuleFallbackBg,
        navInactiveInk = navInactiveInk,
        sheetBg = sheetBg,
        sheetFallbackBg = sheetFallbackBg,
        sheetHandle = sheetHandle,
        isDark = isDark,
    )
}

private data class StillSurfaceSet(
    val background: Color,
    val surface: Color,
    val surfaceHigh: Color,
    val surfaceHighest: Color,
    val ink: Color,
    val muted: Color,
    val subtle: Color,
    val secondaryButton: Color,
    val error: Color,
    val errorContainer: Color,
    val scrim: Color,
    val navCapsuleBg: Color,
    val navCapsuleFallbackBg: Color,
    val navInactiveInk: Color,
    val sheetBg: Color,
    val sheetFallbackBg: Color,
    val sheetHandle: Color,
)

internal fun toMaterialColorScheme(palette: StillPalette): ColorScheme {
    val primaryContainer = if (palette.isDark) {
        lerp(palette.surfaceHighest, palette.accent, 0.24f)
    } else {
        lerp(palette.surface, palette.accent, 0.16f)
    }
    val onPrimaryContainer = if (palette.isDark) palette.accent else palette.ink
    val secondary = lerp(palette.muted, palette.accent, 0.28f)
    val onSecondary = resolveAccessibleOnAccent(secondary)
    val surfaceContainerLowest = if (palette.isDark) {
        lerp(palette.background, Color.Black, 0.25f)
    } else {
        Color.White
    }
    val surfaceContainerHighest = if (palette.isDark) {
        lerp(palette.surfaceHighest, Color.White, 0.05f)
    } else {
        lerp(palette.surfaceHighest, Color.Black, 0.04f)
    }

    return if (palette.isDark) {
        darkColorScheme(
            primary = palette.accent,
            onPrimary = palette.onAccent,
            primaryContainer = primaryContainer,
            onPrimaryContainer = onPrimaryContainer,
            secondary = secondary,
            onSecondary = onSecondary,
            secondaryContainer = palette.secondaryButton,
            onSecondaryContainer = palette.ink,
            background = palette.background,
            onBackground = palette.ink,
            surface = palette.surface,
            onSurface = palette.ink,
            surfaceVariant = palette.surfaceHigh,
            onSurfaceVariant = palette.muted,
            surfaceContainerLowest = surfaceContainerLowest,
            surfaceContainerLow = palette.surface,
            surfaceContainer = palette.surfaceHigh,
            surfaceContainerHigh = palette.surfaceHighest,
            surfaceContainerHighest = surfaceContainerHighest,
            outline = palette.borderStrong,
            outlineVariant = palette.border,
            error = palette.error,
            errorContainer = palette.errorContainer,
        )
    } else {
        lightColorScheme(
            primary = palette.accent,
            onPrimary = palette.onAccent,
            primaryContainer = primaryContainer,
            onPrimaryContainer = onPrimaryContainer,
            secondary = secondary,
            onSecondary = onSecondary,
            secondaryContainer = palette.secondaryButton,
            onSecondaryContainer = palette.ink,
            background = palette.background,
            onBackground = palette.ink,
            surface = palette.surface,
            onSurface = palette.ink,
            surfaceVariant = palette.surfaceHigh,
            onSurfaceVariant = palette.muted,
            surfaceContainerLowest = surfaceContainerLowest,
            surfaceContainerLow = palette.surface,
            surfaceContainer = palette.surfaceHigh,
            surfaceContainerHigh = palette.surfaceHighest,
            surfaceContainerHighest = surfaceContainerHighest,
            outline = palette.borderStrong,
            outlineVariant = palette.border,
            error = palette.error,
            errorContainer = palette.errorContainer,
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun StillTheme(
    motionEnabled: Boolean = true,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val store = remember(context.applicationContext) { StillPreferencesStore.get(context.applicationContext) }
    val themeConfig by store.themeConfig.collectAsState()
    val playbackPreferences by store.playbackPreferences.collectAsState()
    val systemDark = isSystemInDarkTheme()
    val effectiveDark = when (themeConfig.mode) {
        StillThemeMode.StillDark, StillThemeMode.Amoled -> true
        StillThemeMode.Light -> false
        StillThemeMode.System -> systemDark
    }
    val dynamicScheme = if (
        (themeConfig.surfaceSource == StillSurfaceSource.MaterialYou ||
            themeConfig.accentSource == StillAccentSource.MaterialYou) &&
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    ) {
        remember(context, effectiveDark) {
            if (effectiveDark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
    } else {
        null
    }
    val palette = remember(themeConfig, systemDark, dynamicScheme) {
        generateStillPalette(
            config = themeConfig,
            systemDark = systemDark,
            dynamicScheme = dynamicScheme,
        )
    }
    val colorScheme = remember(palette) { toMaterialColorScheme(palette) }
    val systemMotion = remember(context) { systemAnimationsEnabled(context) }
    val effectiveMotion = motionEnabled && themeConfig.expressiveMotion && systemMotion

    CompositionLocalProvider(
        LocalStillPalette provides palette,
        LocalStillThemeConfig provides themeConfig,
        LocalStillMotionEnabled provides effectiveMotion,
        LocalStillHapticsEnabled provides themeConfig.hapticsEnabled,
        LocalStillPlaybackPreferences provides playbackPreferences,
    ) {
        MaterialExpressiveTheme(
            colorScheme = colorScheme,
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
    containerColor: Color = LocalStillPalette.current.surfaceHigh.copy(alpha = 0.90f),
    size: Dp = 44.dp,
    border: Boolean = true,
    haptic: Boolean = false,
    content: @Composable () -> Unit,
) {
    val palette = LocalStillPalette.current
    val hapticsEnabled = LocalStillHapticsEnabled.current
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
                    if (haptic && hapticsEnabled) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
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
                .then(if (border) Modifier.border(1.dp, palette.border, RoundedCornerShape(percent = 50)) else Modifier)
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
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val palette = LocalStillPalette.current
    val hapticsEnabled = LocalStillHapticsEnabled.current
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
    val tint = if (primary) palette.onAccent else palette.ink
    val pressedPrimary = lerp(palette.accent, palette.onAccent, 0.16f)
    val pressedSecondary = lerp(palette.secondaryButton, palette.ink, 0.10f)
    val bg by animateColorAsState(
        targetValue = when {
            primary && pressed -> pressedPrimary
            primary -> palette.accent
            pressed -> pressedSecondary
            else -> palette.secondaryButton
        },
        animationSpec = if (motion) StillMotion.colorEffect else tween(0),
        label = "Split button bg",
    )
    Box(
        modifier
            .heightIn(min = 48.dp)
            .clickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                onClick = {
                    if (primary && hapticsEnabled) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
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
                .heightIn(min = 48.dp)
                .padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (!trailingIcon) StillIcon(glyph, tint, Modifier.size(17.dp))
            BasicText(
                text,
                style = TextStyle(color = tint, fontSize = 13.5.sp, fontFamily = StillTitleFont, fontWeight = FontWeight.Bold),
                maxLines = 1,
            )
            if (trailingIcon) StillIcon(glyph, tint, Modifier.size(15.dp))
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
    val palette = LocalStillPalette.current
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        BasicText(
            title,
            style = TextStyle(color = palette.ink, fontFamily = StillTitleFont, fontSize = 21.sp, fontWeight = FontWeight.Bold),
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
                    color = if (onTrailingClick != null) palette.accent else palette.muted,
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
    val palette = LocalStillPalette.current
    Column(
        modifier = modifier.fillMaxWidth().padding(vertical = 28.dp, horizontal = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        LoadingIndicator(
            modifier = Modifier.size(40.dp),
            color = palette.accent,
        )
        BasicText(
            label,
            style = TextStyle(color = palette.muted, fontSize = 13.sp),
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
    val palette = LocalStillPalette.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(StillSpacing.cardRadius))
            .background(if (isError) palette.errorContainer.copy(alpha = 0.55f) else palette.surfaceHigh)
            .padding(horizontal = 18.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        BasicText(
            title,
            style = TextStyle(
                color = if (isError) palette.error else palette.ink,
                fontSize = 15.sp,
                fontFamily = StillTitleFont,
                fontWeight = FontWeight.SemiBold,
            ),
        )
        if (!subtitle.isNullOrBlank()) {
            BasicText(
                subtitle,
                style = TextStyle(color = palette.muted, fontSize = 13.sp, lineHeight = 18.sp),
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
    enabled: Boolean = true,
) {
    val palette = LocalStillPalette.current
    val interaction = remember { MutableInteractionSource() }
    val motion = LocalStillMotionEnabled.current
    val hapticsEnabled = LocalStillHapticsEnabled.current
    val haptics = LocalHapticFeedback.current
    val bg by animateColorAsState(
        targetValue = when {
            !enabled -> palette.surfaceHigh
            selected -> palette.accent
            else -> palette.surfaceHighest
        },
        animationSpec = if (motion) StillMotion.colorEffect else tween(0),
        label = "Chip bg",
    )
    val fg = when {
        !enabled -> palette.subtle
        selected -> palette.onAccent
        else -> palette.ink
    }
    val shape = RoundedCornerShape(if (selected) 16.dp else 12.dp)
    Box(
        modifier = modifier
            .then(if (enabled) Modifier.stillSpringPress(interaction, pressedScale = 0.94f) else Modifier)
            .clip(shape)
            .background(bg)
            .border(1.dp, if (selected && enabled) palette.accent else palette.border, shape)
            .clickable(
                enabled = enabled,
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                onClick = {
                    if (hapticsEnabled) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onClick()
                },
            )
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
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** A tonal group row with a shared touch target, icon tile, and press shape. */
@Composable
internal fun StillTonalActionRow(
    title: String,
    description: String?,
    icon: AlphaIcon,
    index: Int = 0,
    count: Int = 1,
    selected: Boolean = false,
    descriptionTint: Color? = null,
    minHeight: Dp = 60.dp,
    onClick: () -> Unit,
) {
    val palette = LocalStillPalette.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    Row(
        Modifier.fillMaxWidth()
            .heightIn(min = minHeight)
            .clip(stillGroupedItemShape(index, count, pressed))
            .background(if (selected) palette.accentDim else palette.surface)
            .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick)
            .semantics { this.selected = selected }
            .padding(horizontal = 14.dp, vertical = 9.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(42.dp).background(palette.accent.copy(alpha = 0.12f), RoundedCornerShape(15.dp)),
            contentAlignment = Alignment.Center,
        ) {
            StillIcon(icon, palette.accent, Modifier.size(20.dp))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            BasicText(
                title,
                style = TextStyle(fontFamily = StillTitleFont, color = palette.ink, fontSize = 15.sp, fontWeight = FontWeight.Bold),
            )
            if (!description.isNullOrBlank()) {
                BasicText(description, style = TextStyle(color = descriptionTint ?: palette.muted, fontSize = 12.sp, lineHeight = 16.sp))
            }
        }
        StillIcon(if (selected) AlphaIcon.Check else AlphaIcon.Right, palette.muted, Modifier.size(17.dp))
    }
}

@Composable
internal fun stillGroupedItemShape(index: Int, count: Int, pressed: Boolean = false): Shape {
    val animation = if (LocalStillMotionEnabled.current) StillMotion.dpSpatial else tween<Dp>(0)
    val top by animateDpAsState(
        if (pressed) 20.dp else if (index == 0 || count == 1) 26.dp else 8.dp,
        animation,
        label = "Group top corners",
    )
    val bottom by animateDpAsState(
        if (pressed) 20.dp else if (index == count - 1 || count == 1) 26.dp else 8.dp,
        animation,
        label = "Group bottom corners",
    )
    return RoundedCornerShape(topStart = top, topEnd = top, bottomStart = bottom, bottomEnd = bottom)
}

@Composable
internal fun stillConnectedButtonShape(index: Int, count: Int, selected: Boolean): Shape {
    val motion = LocalStillMotionEnabled.current
    // The animated dp value represents progress toward a radius of half the measured height.
    val progress by animateDpAsState(
        if (selected) 1.dp else 0.dp,
        animationSpec = if (motion) StillMotion.dpSpatial else tween(0),
        label = "Connected segment shape",
    )
    val fraction = progress.value.coerceIn(0f, 1f)
    if (fraction == 1f) return CircleShape
    fun corner(radius: Dp) = object : CornerSize {
        override fun toPx(shapeSize: Size, density: Density): Float {
            val base = with(density) { radius.toPx() }
            return base + (shapeSize.minDimension / 2f - base) * fraction
        }
    }
    val start = corner(if (index == 0) 20.dp else 8.dp)
    val end = corner(if (index == count - 1) 20.dp else 8.dp)
    return RoundedCornerShape(topStart = start, bottomStart = start, topEnd = end, bottomEnd = end)
}

@Composable
internal fun <T> StillSegmentedGroup(
    options: List<T>,
    selected: T,
    labelOf: (T) -> String,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    isEnabled: (T) -> Boolean = { true },
) {
    val palette = LocalStillPalette.current
    val motion = LocalStillMotionEnabled.current
    val hapticsEnabled = LocalStillHapticsEnabled.current
    val haptics = LocalHapticFeedback.current
    Row(
        modifier = modifier.fillMaxWidth().selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        options.forEachIndexed { index, item ->
            val active = item == selected
            val enabled = isEnabled(item)
            val shape = stillConnectedButtonShape(index, options.size, active)
            val bg by animateColorAsState(
                targetValue = when {
                    !enabled -> palette.surface
                    active -> palette.accent
                    else -> palette.surfaceHigh
                },
                animationSpec = if (motion) StillMotion.colorEffect else tween(0),
                label = "Segment bg",
            )
            val fg = when {
                !enabled -> palette.subtle
                active -> palette.onAccent
                else -> palette.ink
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 44.dp)
                    .clip(shape)
                    .background(bg)
                    .selectable(selected = active, enabled = enabled, role = Role.RadioButton) {
                        if (hapticsEnabled) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onSelect(item)
                    }
                    .padding(horizontal = 8.dp, vertical = 10.dp),
                contentAlignment = Alignment.Center,
            ) {
                BasicText(
                    text = labelOf(item),
                    style = TextStyle(
                        color = fg,
                        fontSize = 12.5.sp,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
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
    val palette = LocalStillPalette.current
    val hapticsEnabled = LocalStillHapticsEnabled.current
    val haptics = LocalHapticFeedback.current
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(palette.surfaceHigh)
            .toggleable(value = checked, enabled = enabled, role = Role.Switch) {
                if (hapticsEnabled) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onCheckedChange(it)
            }
            .padding(horizontal = 12.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            BasicText(
                label,
                style = TextStyle(
                    color = if (enabled) palette.ink else palette.subtle,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                ),
            )
            if (!subtitle.isNullOrBlank()) {
                BasicText(
                    subtitle,
                    style = TextStyle(color = palette.muted, fontSize = 12.sp, lineHeight = 16.sp),
                )
            }
        }
        Switch(
            checked = checked,
            onCheckedChange = null,
            thumbContent = if (checked) {
                { StillIcon(AlphaIcon.Check, palette.accent, Modifier.size(16.dp)) }
            } else null,
            enabled = enabled,
            colors = SwitchDefaults.colors(
                checkedTrackColor = palette.accent,
                checkedThumbColor = palette.onAccent,
                uncheckedTrackColor = palette.surfaceHighest,
                uncheckedThumbColor = palette.muted,
                uncheckedBorderColor = palette.borderStrong,
            ),
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun StillExpressiveSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
) {
    val palette = LocalStillPalette.current
    val sliderState = remember(valueRange) { SliderState(value = value, trackRange = valueRange) }
    SideEffect {
        if (sliderState.value != value) sliderState.value = value
    }
    Slider(
        state = sliderState,
        onValueChange = onValueChange,
        modifier = modifier,
        enabled = enabled,
        thumb = {
            Box(
                Modifier.size(5.dp, 26.dp)
                    .background(if (enabled) palette.accent else palette.muted, CircleShape),
            )
        },
        track = { state ->
            Canvas(Modifier.fillMaxWidth().height(14.dp)) {
                val span = valueRange.endInclusive - valueRange.start
                val fraction = if (span > 0f) ((state.value - valueRange.start) / span).coerceIn(0f, 1f) else 0f
                val rtl = layoutDirection == LayoutDirection.Rtl
                val thumbX = size.width * if (rtl) 1f - fraction else fraction
                val gap = 4.dp.toPx()
                val leftEnd = (thumbX - gap).coerceAtLeast(0f)
                val rightStart = (thumbX + gap).coerceAtMost(size.width)
                val active = if (enabled) palette.accent else palette.muted
                val radius = CornerRadius(size.height / 2f)
                drawRoundRect(
                    color = if (rtl) palette.surfaceHighest else active,
                    size = Size(leftEnd, size.height),
                    cornerRadius = radius,
                )
                drawRoundRect(
                    color = if (rtl) active else palette.surfaceHighest,
                    topLeft = Offset(rightStart, 0f),
                    size = Size(size.width - rightStart, size.height),
                    cornerRadius = radius,
                )
            }
        },
    )
}
