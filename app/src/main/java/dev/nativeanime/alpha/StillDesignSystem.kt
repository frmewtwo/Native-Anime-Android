package dev.nativeanime.alpha

import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.provider.Settings
import android.view.HapticFeedbackConstants
import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.LocalTonalElevationEnabled
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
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
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch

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

/**
 * Google Sans Flex variable font (SIL OFL 1.1) with role-specific optical size, width,
 * and roundness axes. Subtitle rendering fonts remain completely independent.
 */
internal val StillTitleFont: FontFamily
    get() = dev.nativeanime.alpha.ui.theme.StillVariableFontFactory.defaultFamily

internal val StillForcedSubtitleAccent = Color(0xFFF5CF95)

internal object StillSpacing {
    val screenHorizontal = 20.dp
    val sectionGap = 24.dp
    val itemGap = 12.dp
    val tightGap = 6.dp
    val groupedGap = 2.dp
    val cardRadius = 24.dp
    val posterRadius = 16.dp
    val pillRadius = 999.dp
}

internal object StillMotion {
    // Reference durations (ms) aligned with Material 3 Expressive motion specs.
    const val ScreenEntranceMs = 380
    const val FolderEntranceMs = 320
    const val PressFeedbackMs = 200
    const val ShapeMorphMs = 300
    const val ThemeColorMs = 260
    const val ButtonColorMs = 180
    const val PaginationMs = 280
    const val SheetMs = 300
    const val PlayerHudMs = 200
    const val PlayPauseMorphMs = 300
    const val SwitchMs = 260
    const val SubtitlePositionMs = 200

    // Expressive springs delegated from StillSpring tokens.
    val spatialFast = dev.nativeanime.alpha.ui.motion.StillSpring.buttonPress<Float>()
    val spatialDefault = dev.nativeanime.alpha.ui.motion.StillSpring.navigation<Float>()
    val spatialBouncy = dev.nativeanime.alpha.ui.motion.StillSpring.playfulMorph<Float>()
    val miniPlayerSpring = dev.nativeanime.alpha.ui.motion.StillSpring.miniPlayer<Float>()
    val heroSettleSpring = dev.nativeanime.alpha.ui.motion.StillSpring.sheetSettle<Float>()
    val effectsFast = dev.nativeanime.alpha.ui.motion.StillSpring.crossfade<Float>(140)
    val effectsDefault = dev.nativeanime.alpha.ui.motion.StillSpring.crossfade<Float>(200)
    val navPillSpring = dev.nativeanime.alpha.ui.motion.StillSpring.navigation<Float>()
    val dpSpatial = dev.nativeanime.alpha.ui.motion.StillSpring.navigation<Dp>()
    val dpMorph = dev.nativeanime.alpha.ui.motion.StillSpring.playfulMorph<Dp>()
    val dpHud = tween<Dp>(durationMillis = SubtitlePositionMs)
    val colorEffect = tween<Color>(durationMillis = ButtonColorMs)
    val themeColor = tween<Color>(durationMillis = ThemeColorMs)
    val fadeSpec = tween<Float>(durationMillis = 160)
    val hudFadeSpec = tween<Float>(durationMillis = PlayerHudMs)
    val folderSlideSpec = tween<Dp>(durationMillis = FolderEntranceMs)
    val sheetEnterSpec = tween<Float>(durationMillis = SheetMs)
    val paginationDp = tween<Dp>(durationMillis = PaginationMs)
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
internal val StillShapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp),
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(16.dp),
    largeIncreased = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(28.dp),
    extraLargeIncreased = RoundedCornerShape(32.dp),
    extraExtraLarge = RoundedCornerShape(48.dp),
)

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
internal val StillTypography: Typography by lazy {
    dev.nativeanime.alpha.ui.theme.StillVariableFontFactory.buildTypography(
        dev.nativeanime.alpha.ui.theme.StillFontPreset.Expressive,
    )
}

internal object StillTextStyles {
    val brandWordmark: TextStyle
        get() = TextStyle(
            fontFamily = dev.nativeanime.alpha.ui.theme.StillVariableFontFactory.familyFor(
                dev.nativeanime.alpha.ui.theme.StillFontPreset.Expressive,
                opticalSize = 30f,
                width = 106f,
                roundness = 75f,
            ),
            fontSize = 30.sp,
            lineHeight = 30.sp,
            fontWeight = FontWeight.ExtraBold,
            letterSpacing = (-1.6).sp,
        )
    val sectionTitle: TextStyle
        get() = TextStyle(
            fontFamily = StillTitleFont,
            fontSize = 22.sp,
            lineHeight = 28.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = (-0.5).sp,
        )
    val folderTitle: TextStyle
        get() = TextStyle(
            fontFamily = StillTitleFont,
            fontSize = 16.sp,
            lineHeight = 22.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = (-0.2).sp,
        )
    val cardTitle: TextStyle
        get() = TextStyle(
            fontFamily = StillTitleFont,
            fontSize = 15.sp,
            lineHeight = 20.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = (-0.2).sp,
        )
    val eyebrow: TextStyle
        get() = TextStyle(
            fontFamily = StillTitleFont,
            fontSize = 11.sp,
            lineHeight = 16.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 1.2.sp,
        )
    val dataSmall: TextStyle
        get() = TextStyle(
            fontFamily = StillTitleFont,
            fontSize = 11.sp,
            lineHeight = 14.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.25.sp,
            fontFeatureSettings = "tnum",
        )
    val dataMedium: TextStyle
        get() = TextStyle(
            fontFamily = StillTitleFont,
            fontSize = 13.sp,
            lineHeight = 18.sp,
            fontWeight = FontWeight.SemiBold,
            fontFeatureSettings = "tnum",
        )
    val description: TextStyle
        get() = TextStyle(
            fontFamily = StillTitleFont,
            fontSize = 13.sp,
            lineHeight = 18.sp,
            fontWeight = FontWeight.Normal,
        )
}

internal enum class StillHaptic { Tick, Tap, Confirm, Reject, LongPress, Start, Stop }

@Composable
internal fun rememberStillHaptics(): (StillHaptic) -> Unit {
    val view = LocalView.current
    val enabled = LocalStillHapticsEnabled.current
    return remember(view, enabled) {
        { kind ->
            if (enabled) {
                val r = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
                val constant = when (kind) {
                    StillHaptic.Tick -> HapticFeedbackConstants.CLOCK_TICK
                    StillHaptic.Tap -> HapticFeedbackConstants.KEYBOARD_TAP
                    StillHaptic.LongPress -> HapticFeedbackConstants.LONG_PRESS
                    StillHaptic.Confirm -> if (r) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.LONG_PRESS
                    StillHaptic.Reject -> if (r) HapticFeedbackConstants.REJECT else HapticFeedbackConstants.LONG_PRESS
                    StillHaptic.Start -> if (r) HapticFeedbackConstants.GESTURE_START else HapticFeedbackConstants.KEYBOARD_TAP
                    StillHaptic.Stop -> if (r) HapticFeedbackConstants.GESTURE_END else HapticFeedbackConstants.KEYBOARD_TAP
                }
                view.performHapticFeedback(constant)
            }
        }
    }
}

internal val LocalStillMotionEnabled = staticCompositionLocalOf { true }

internal fun systemAnimationsEnabled(context: Context): Boolean = runCatching {
    Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f
}.getOrDefault(true)

@Composable
internal fun rememberSystemAnimationsEnabled(): Boolean {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var enabled by remember(context) { mutableStateOf(systemAnimationsEnabled(context)) }
    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                enabled = systemAnimationsEnabled(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    return enabled
}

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
        StillAccentPreset.Periwinkle, StillAccentPreset.Lavender -> Color(0xFF5D4EA3)
        StillAccentPreset.Sakura, StillAccentPreset.Rose -> Color(0xFF9B4062)
        StillAccentPreset.Apricot, StillAccentPreset.Amber -> Color(0xFF9A4E2F)
        StillAccentPreset.Ocean, StillAccentPreset.OceanBlue -> Color(0xFF285C99)
        StillAccentPreset.Matcha -> Color(0xFF476930)
        StillAccentPreset.Mint -> Color(0xFF1F6A5C)
        StillAccentPreset.Neutral -> Color(0xFF565161)
    }
}

private fun presetSecondaryForBrightness(preset: StillAccentPreset, isDark: Boolean): Color {
    if (isDark) return Color(preset.secondaryDarkArgb)
    return when (preset) {
        StillAccentPreset.Periwinkle, StillAccentPreset.Lavender -> Color(0xFF7B4E6E)
        StillAccentPreset.Sakura, StillAccentPreset.Rose -> Color(0xFF6A4E85)
        StillAccentPreset.Apricot, StillAccentPreset.Amber -> Color(0xFF7C5A28)
        StillAccentPreset.Ocean, StillAccentPreset.OceanBlue -> Color(0xFF2B676B)
        StillAccentPreset.Matcha -> Color(0xFF7B5B28)
        StillAccentPreset.Mint -> Color(0xFF2E6363)
        StillAccentPreset.Neutral -> Color(0xFF5F5665)
    }
}

private fun presetTertiaryForBrightness(preset: StillAccentPreset, isDark: Boolean): Color {
    if (isDark) return Color(preset.tertiaryDarkArgb)
    return when (preset) {
        StillAccentPreset.Periwinkle, StillAccentPreset.Lavender -> Color(0xFF3A5A94)
        StillAccentPreset.Sakura, StillAccentPreset.Rose -> Color(0xFF8B5630)
        StillAccentPreset.Apricot, StillAccentPreset.Amber -> Color(0xFF6E4E75)
        StillAccentPreset.Ocean, StillAccentPreset.OceanBlue -> Color(0xFF5A4E99)
        StillAccentPreset.Matcha -> Color(0xFF2E655E)
        StillAccentPreset.Mint -> Color(0xFF5D4EA3)
        StillAccentPreset.Neutral -> Color(0xFF635A53)
    }
}

private fun ensureSurfaceVisibility(accent: Color, surface: Color, isDark: Boolean): Color {
    if (contrastRatio(accent, surface) >= 3.0f) return accent
    val target = if (isDark) Color(0xFFECE9F4) else Color(0xFF1A1822)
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

    val activePreset = config.accentPreset
    val fallbackAccent = presetAccentForBrightness(StillAccentPreset.Periwinkle, isDark)

    val rawAccent = when (config.accentSource) {
        StillAccentSource.StillMint -> presetAccentForBrightness(StillAccentPreset.Mint, isDark)
        StillAccentSource.MaterialYou -> dynamicScheme?.primary ?: fallbackAccent
        StillAccentSource.Preset -> presetAccentForBrightness(activePreset, isDark)
        StillAccentSource.Custom -> Color((config.customAccentArgb or 0xFF000000L).toInt())
    }

    val rawSecondary = when (config.accentSource) {
        StillAccentSource.MaterialYou -> dynamicScheme?.secondary ?: presetSecondaryForBrightness(StillAccentPreset.Periwinkle, isDark)
        StillAccentSource.Preset -> presetSecondaryForBrightness(activePreset, isDark)
        StillAccentSource.StillMint -> presetSecondaryForBrightness(StillAccentPreset.Mint, isDark)
        StillAccentSource.Custom -> lerp(rawAccent, Color(if (isDark) 0xFFE9B8D6 else 0xFF6E5B7B), 0.35f)
    }

    val rawTertiary = when (config.accentSource) {
        StillAccentSource.MaterialYou -> dynamicScheme?.tertiary ?: presetTertiaryForBrightness(StillAccentPreset.Periwinkle, isDark)
        StillAccentSource.Preset -> presetTertiaryForBrightness(activePreset, isDark)
        StillAccentSource.StillMint -> presetTertiaryForBrightness(StillAccentPreset.Mint, isDark)
        StillAccentSource.Custom -> lerp(rawAccent, Color(if (isDark) 0xFFB6C9F0 else 0xFF3E5A94), 0.45f)
    }

    // Solid tonal surface hierarchy — NO Liquid Glass, NO ambient glow, NO teal bias.
    val (background, surface, surfaceHigh, surfaceHighest, ink, muted, subtle, secondaryButton, error, errorContainer, scrim, navCapsuleBg, navCapsuleFallbackBg, navInactiveInk, sheetBg, sheetFallbackBg, sheetHandle) =
        when {
            config.mode == StillThemeMode.Amoled -> {
                // Neutral AMOLED ladder: #000000 -> #0B0B0B -> #141414 -> #1E1E1E -> #282828
                StillSurfaceSet(
                    background = Color(0xFF000000),
                    surface = Color(0xFF0B0B0B),
                    surfaceHigh = Color(0xFF141414),
                    surfaceHighest = Color(0xFF1E1E1E),
                    ink = Color(0xFFF3F1F8),
                    muted = Color(0xFFB5B2C0),
                    subtle = Color(0xFF83808E),
                    secondaryButton = Color(0xFF282828),
                    error = Color(0xFFFFB4AB),
                    errorContainer = Color(0xFF5C1E23),
                    scrim = Color(0xB8000000),
                    navCapsuleBg = Color(0xFF141414),
                    navCapsuleFallbackBg = Color(0xFF141414),
                    navInactiveInk = Color(0xFFBDBAC8),
                    sheetBg = Color(0xFF141414),
                    sheetFallbackBg = Color(0xFF141414),
                    sheetHandle = Color(0xFF5A5764),
                )
            }
            config.surfaceSource == StillSurfaceSource.MaterialYou && dynamicScheme != null -> {
                val bg = dynamicScheme.background
                val surf = dynamicScheme.surfaceContainerLow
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
                    navCapsuleBg = surfHigh.copy(alpha = 1f),
                    navCapsuleFallbackBg = surfHigh.copy(alpha = 1f),
                    navInactiveInk = dynamicScheme.onSurfaceVariant,
                    sheetBg = sheetSolid,
                    sheetFallbackBg = sheetSolid,
                    sheetHandle = dynamicScheme.outline,
                )
            }
            isDark -> {
                val tint = rawAccent
                val bg = lerp(Color(0xFF111014), tint, 0.04f)
                val surf = lerp(Color(0xFF18171D), tint, 0.05f)
                val surfHigh = lerp(Color(0xFF212028), tint, 0.06f)
                val surfHighest = lerp(Color(0xFF2B2A34), tint, 0.07f)
                val secBtn = lerp(Color(0xFF262530), tint, 0.12f)
                StillSurfaceSet(
                    background = bg,
                    surface = surf,
                    surfaceHigh = surfHigh,
                    surfaceHighest = surfHighest,
                    ink = lerp(Color(0xFFECEAEF), tint, 0.04f),
                    muted = lerp(Color(0xFFB3B0BC), tint, 0.06f),
                    subtle = lerp(Color(0xFF848090), tint, 0.06f),
                    secondaryButton = secBtn,
                    error = Color(0xFFFFB4AB),
                    errorContainer = Color(0xFF5C1E23),
                    scrim = Color(0xA608070B),
                    navCapsuleBg = surfHigh,
                    navCapsuleFallbackBg = surfHigh,
                    navInactiveInk = lerp(Color(0xFFBDBAC6), tint, 0.05f),
                    sheetBg = surfHigh,
                    sheetFallbackBg = surfHigh,
                    sheetHandle = lerp(Color(0xFF6B6775), tint, 0.08f),
                )
            }
            else -> {
                val tint = rawAccent
                val bg = lerp(Color(0xFFFBF9FE), tint, 0.03f)
                val surf = lerp(Color(0xFFF4F1FA), tint, 0.03f)
                val surfHigh = lerp(Color(0xFFECE8F5), tint, 0.04f)
                val surfHighest = lerp(Color(0xFFE3DFEE), tint, 0.05f)
                val secBtn = lerp(Color(0xFFE8E3F2), tint, 0.12f)
                StillSurfaceSet(
                    background = bg,
                    surface = surf,
                    surfaceHigh = surfHigh,
                    surfaceHighest = surfHighest,
                    ink = Color(0xFF1B1923),
                    muted = Color(0xFF524E5E),
                    subtle = Color(0xFF726E7E),
                    secondaryButton = secBtn,
                    error = Color(0xFFBA1A1A),
                    errorContainer = Color(0xFFFFDAD6),
                    scrim = Color(0x660B0912),
                    navCapsuleBg = surfHigh,
                    navCapsuleFallbackBg = surfHigh,
                    navInactiveInk = Color(0xFF494554),
                    sheetBg = surfHigh,
                    sheetFallbackBg = surfHigh,
                    sheetHandle = Color(0xFFA09BAE),
                )
            }
        }

    val accent = ensureSurfaceVisibility(rawAccent, surface, isDark)
    val onAccent = resolveAccessibleOnAccent(accent)
    val accentDim = accent.copy(alpha = if (isDark) 0.22f else 0.15f)
    val secondary = ensureSurfaceVisibility(rawSecondary, surface, isDark)
    val onSecondary = resolveAccessibleOnAccent(secondary)
    val tertiary = ensureSurfaceVisibility(rawTertiary, surface, isDark)
    val onTertiary = resolveAccessibleOnAccent(tertiary)
    val tertiaryContainer = if (isDark) lerp(surfaceHighest, tertiary, 0.26f) else lerp(surface, tertiary, 0.18f)
    val onTertiaryContainer = if (isDark) lerp(tertiary, Color.White, 0.55f) else lerp(tertiary, Color.Black, 0.55f)

    // Minimal decorative borders — tonal surface separation replaces outlines.
    val border = Color.Transparent
    val borderStrong = if (isDark) accent.copy(alpha = 0.24f) else accent.copy(alpha = 0.28f)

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
        secondary = secondary,
        onSecondary = onSecondary,
        tertiary = tertiary,
        onTertiary = onTertiary,
        tertiaryContainer = tertiaryContainer,
        onTertiaryContainer = onTertiaryContainer,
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
        lerp(palette.surfaceHighest, palette.accent, 0.26f)
    } else {
        lerp(palette.surface, palette.accent, 0.18f)
    }
    val onPrimaryContainer = if (palette.isDark) {
        lerp(palette.accent, Color.White, 0.45f)
    } else {
        lerp(palette.accent, Color.Black, 0.45f)
    }
    val isAmoled = palette.isDark && palette.background == Color.Black
    val surfaceContainerLowest = when {
        isAmoled -> Color.Black
        palette.isDark -> lerp(palette.background, Color.Black, 0.25f)
        else -> Color.White
    }
    val surfaceContainerHighest = when {
        isAmoled -> Color(0xFF282828)
        palette.isDark -> lerp(palette.surfaceHighest, Color.White, 0.05f)
        else -> lerp(palette.surfaceHighest, Color.Black, 0.04f)
    }

    return if (palette.isDark) {
        darkColorScheme(
            primary = palette.accent,
            onPrimary = palette.onAccent,
            primaryContainer = primaryContainer,
            onPrimaryContainer = onPrimaryContainer,
            secondary = palette.secondary,
            onSecondary = palette.onSecondary,
            secondaryContainer = palette.secondaryButton,
            onSecondaryContainer = palette.ink,
            tertiary = palette.tertiary,
            onTertiary = palette.onTertiary,
            tertiaryContainer = palette.tertiaryContainer,
            onTertiaryContainer = palette.onTertiaryContainer,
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
            inverseSurface = palette.inverseSurface,
            inverseOnSurface = palette.inverseOnSurface,
            inversePrimary = palette.inversePrimary,
            outline = palette.borderStrong,
            outlineVariant = palette.border,
            error = palette.error,
            onError = palette.onError,
            errorContainer = palette.errorContainer,
            onErrorContainer = palette.onErrorContainer,
            scrim = palette.scrim,
        )
    } else {
        lightColorScheme(
            primary = palette.accent,
            onPrimary = palette.onAccent,
            primaryContainer = primaryContainer,
            onPrimaryContainer = onPrimaryContainer,
            secondary = palette.secondary,
            onSecondary = palette.onSecondary,
            secondaryContainer = palette.secondaryButton,
            onSecondaryContainer = palette.ink,
            tertiary = palette.tertiary,
            onTertiary = palette.onTertiary,
            tertiaryContainer = palette.tertiaryContainer,
            onTertiaryContainer = palette.onTertiaryContainer,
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
            inverseSurface = palette.inverseSurface,
            inverseOnSurface = palette.inverseOnSurface,
            inversePrimary = palette.inversePrimary,
            outline = palette.borderStrong,
            outlineVariant = palette.border,
            error = palette.error,
            onError = palette.onError,
            errorContainer = palette.errorContainer,
            onErrorContainer = palette.onErrorContainer,
            scrim = palette.scrim,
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
    val amoled = effectiveDark && themeConfig.mode == StillThemeMode.Amoled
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
    val systemMotion = rememberSystemAnimationsEnabled()
    val effectiveMotion = motionEnabled && themeConfig.expressiveMotion && systemMotion

    CompositionLocalProvider(
        LocalStillPalette provides palette,
        LocalStillThemeConfig provides themeConfig,
        LocalStillMotionEnabled provides effectiveMotion,
        LocalStillHapticsEnabled provides themeConfig.hapticsEnabled,
        LocalStillPlaybackPreferences provides playbackPreferences,
        LocalTonalElevationEnabled provides !amoled,
    ) {
        MaterialExpressiveTheme(
            colorScheme = colorScheme,
            motionScheme = if (effectiveMotion) MotionScheme.expressive() else MotionScheme.standard(),
            shapes = StillShapes,
            typography = StillTypography,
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
        targetValue = if (pressed) 15.dp else 7.dp,
        animationSpec = if (motion) StillMotion.dpSpatial else tween(0),
        label = "Split button inner radius",
    )
    val shape: Shape = when {
        solo -> RoundedCornerShape(percent = 50)
        primary -> RoundedCornerShape(topStart = 24.dp, bottomStart = 24.dp, topEnd = innerRadius, bottomEnd = innerRadius)
        else -> RoundedCornerShape(topStart = innerRadius, bottomStart = innerRadius, topEnd = 24.dp, bottomEnd = 24.dp)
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
                .padding(horizontal = 18.dp),
            horizontalArrangement = Arrangement.spacedBy(7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (!trailingIcon) StillIcon(glyph, tint, Modifier.size(17.dp))
            BasicText(
                text,
                style = TextStyle(color = tint, fontSize = 14.sp, fontFamily = StillTitleFont, fontWeight = FontWeight.Bold),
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
            style = TextStyle(
                color = palette.ink,
                fontFamily = StillTitleFont,
                fontSize = 22.sp,
                fontWeight = FontWeight.ExtraBold,
                letterSpacing = (-0.99).sp,
            ),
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

internal enum class StillStatusTone { Neutral, Error, Offline, Positive, Empty }

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun StillStatusCard(
    title: String,
    subtitle: String? = null,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    isError: Boolean = false,
    tone: StillStatusTone = if (isError) StillStatusTone.Error else StillStatusTone.Neutral,
    icon: AlphaIcon? = null,
) {
    val palette = LocalStillPalette.current
    val bg = when (tone) {
        StillStatusTone.Error -> palette.errorContainer.copy(alpha = 0.72f)
        StillStatusTone.Positive -> palette.positiveContainer.copy(alpha = 0.65f)
        StillStatusTone.Offline -> palette.surfaceHighest
        StillStatusTone.Empty -> palette.surface
        StillStatusTone.Neutral -> palette.surfaceHigh
    }
    val titleColor = when (tone) {
        StillStatusTone.Error -> palette.onErrorContainer
        StillStatusTone.Positive -> palette.onPositiveContainer
        else -> palette.ink
    }
    val iconColor = when (tone) {
        StillStatusTone.Error -> palette.error
        StillStatusTone.Positive -> palette.positive
        StillStatusTone.Empty -> palette.accent
        else -> palette.muted
    }
    val resolvedIcon = icon ?: when (tone) {
        StillStatusTone.Error -> AlphaIcon.Error
        StillStatusTone.Positive -> AlphaIcon.CheckCircle
        StillStatusTone.Offline -> AlphaIcon.Info
        StillStatusTone.Empty -> AlphaIcon.Search
        StillStatusTone.Neutral -> null
    }
    val shape = RoundedCornerShape(24.dp)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(bg)
            .semantics { liveRegion = LiveRegionMode.Polite }
            .padding(horizontal = 18.dp, vertical = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.Top,
    ) {
        if (resolvedIcon != null) {
            val seatShape = if (tone == StillStatusTone.Empty) {
                MaterialShapes.SoftBurst.toShape()
            } else {
                RoundedCornerShape(14.dp)
            }
            Box(
                Modifier
                    .size(40.dp)
                    .background(iconColor.copy(alpha = 0.14f), seatShape),
                contentAlignment = Alignment.Center,
            ) {
                StillIcon(resolvedIcon, iconColor, Modifier.size(20.dp))
            }
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            BasicText(
                title,
                style = StillTextStyles.cardTitle.copy(color = titleColor),
            )
            if (!subtitle.isNullOrBlank()) {
                BasicText(
                    subtitle,
                    style = StillTextStyles.description.copy(color = if (tone == StillStatusTone.Error) palette.onErrorContainer.copy(alpha = 0.85f) else palette.muted, fontSize = 13.sp, lineHeight = 18.sp),
                )
            }
            if (actionLabel != null && onAction != null) {
                Box(Modifier.padding(top = 4.dp)) {
                    StillChip(label = actionLabel, selected = true, onClick = onAction)
                }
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
    showCheck: Boolean = false,
) {
    val palette = LocalStillPalette.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val motion = LocalStillMotionEnabled.current
    val haptics = rememberStillHaptics()
    val bg by animateColorAsState(
        targetValue = when {
            !enabled -> palette.surfaceHigh.copy(alpha = 0.5f)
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
    val corner by animateDpAsState(
        targetValue = when {
            pressed -> 12.dp
            selected -> 20.dp
            else -> 14.dp
        },
        animationSpec = if (motion) StillMotion.dpSpatial else tween(0),
        label = "Chip corner",
    )
    val shape = RoundedCornerShape(corner)
    Box(
        modifier = modifier
            .heightIn(min = 48.dp)
            .clickable(
                enabled = enabled,
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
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
                .heightIn(min = 38.dp)
                .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
        ) {
            if (showCheck && selected) {
                StillIcon(AlphaIcon.Check, fg, Modifier.size(15.dp))
            }
            BasicText(
                label,
                style = TextStyle(
                    fontFamily = StillTitleFont,
                    color = fg,
                    fontSize = 12.5.sp,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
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
    val motion = LocalStillMotionEnabled.current
    val rowBg by animateColorAsState(
        targetValue = if (selected) palette.accent else if (pressed) palette.surfaceHigh else palette.surface,
        animationSpec = if (motion) StillMotion.colorEffect else tween(0),
        label = "Action row bg",
    )
    val titleColor = if (selected) palette.onAccent else palette.ink
    val descColor = if (selected) palette.onAccent.copy(alpha = 0.85f) else (descriptionTint ?: palette.muted)
    val iconColor = if (selected) palette.onAccent else palette.accent
    val iconBg = if (selected) palette.onAccent.copy(alpha = 0.14f) else palette.accent.copy(alpha = 0.12f)
    val trailingColor = if (selected) palette.onAccent else palette.muted
    val rowShape = if (selected) RoundedCornerShape(22.dp) else stillGroupedItemShape(index, count, pressed)
    Row(
        Modifier.fillMaxWidth()
            .heightIn(min = minHeight)
            .clip(rowShape)
            .background(rowBg)
            .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick)
            .semantics { this.selected = selected }
            .padding(horizontal = 14.dp, vertical = 9.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(42.dp).background(iconBg, RoundedCornerShape(15.dp)),
            contentAlignment = Alignment.Center,
        ) {
            StillIcon(icon, iconColor, Modifier.size(20.dp))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            BasicText(
                title,
                style = TextStyle(fontFamily = StillTitleFont, color = titleColor, fontSize = 15.sp, fontWeight = FontWeight.Bold),
            )
            if (!description.isNullOrBlank()) {
                BasicText(description, style = TextStyle(fontFamily = StillTitleFont, color = descColor, fontSize = 12.sp, lineHeight = 16.sp))
            }
        }
        StillIcon(if (selected) AlphaIcon.Check else AlphaIcon.Right, trailingColor, Modifier.size(18.dp))
    }
}

@Composable
internal fun stillGroupedItemShape(index: Int, count: Int, pressed: Boolean = false): Shape {
    val animation = if (LocalStillMotionEnabled.current) StillMotion.dpMorph else tween<Dp>(0)
    val top by animateDpAsState(
        if (pressed) 22.dp else if (index == 0 || count == 1) 26.dp else 8.dp,
        animation,
        label = "Group top corners",
    )
    val bottom by animateDpAsState(
        if (pressed) 22.dp else if (index == count - 1 || count == 1) 26.dp else 8.dp,
        animation,
        label = "Group bottom corners",
    )
    return RoundedCornerShape(topStart = top, topEnd = top, bottomStart = bottom, bottomEnd = bottom)
}

@Composable
internal fun stillConnectedButtonShape(index: Int, count: Int, selected: Boolean, vertical: Boolean = false): Shape {
    val motion = LocalStillMotionEnabled.current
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
    val start = corner(if (index == 0) 24.dp else 8.dp)
    val end = corner(if (index == count - 1) 24.dp else 8.dp)
    return if (vertical) {
        RoundedCornerShape(topStart = start, topEnd = start, bottomStart = end, bottomEnd = end)
    } else {
        RoundedCornerShape(topStart = start, bottomStart = start, topEnd = end, bottomEnd = end)
    }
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
    val haptics = rememberStillHaptics()
    BoxWithConstraints(modifier.fillMaxWidth().selectableGroup()) {
        val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
        val stacked = options.size > 1 && maxWidth / options.size < (76 * fontScale).dp
        val segment: @Composable (Int, Modifier) -> Unit = { index, itemModifier ->
            val item = options[index]
            val active = item == selected
            val enabled = isEnabled(item)
            val shape = stillConnectedButtonShape(index, options.size, active, vertical = stacked)
            val bg by animateColorAsState(
                targetValue = when {
                    !enabled -> palette.surfaceHigh.copy(alpha = 0.45f)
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
                modifier = itemModifier
                    .heightIn(min = 48.dp)
                    .clip(shape)
                    .background(bg)
                    .selectable(selected = active, enabled = enabled, role = Role.RadioButton) {
                        haptics(StillHaptic.Tap)
                        onSelect(item)
                    }
                    .padding(horizontal = 8.dp, vertical = 10.dp),
                contentAlignment = Alignment.Center,
            ) {
                BasicText(
                    text = labelOf(item),
                    style = TextStyle(
                        fontFamily = StillTitleFont,
                        color = fg,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        textAlign = TextAlign.Center,
                    ),
                )
            }
        }
        if (stacked) {
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                options.indices.forEach { index -> segment(index, Modifier.fillMaxWidth()) }
            }
        } else {
            Row(
                Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                horizontalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                options.indices.forEach { index ->
                    segment(index, Modifier.weight(1f).fillMaxHeight())
                }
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
    grouped: Boolean = false,
    onCheckedChange: (Boolean) -> Unit,
) {
    val palette = LocalStillPalette.current
    val haptics = rememberStillHaptics()
    val containerModifier = if (grouped) {
        Modifier.fillMaxWidth().heightIn(min = 52.dp)
    } else {
        Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(palette.surfaceHigh)
            .padding(horizontal = 14.dp, vertical = 6.dp)
    }
    Row(
        containerModifier
            .toggleable(value = checked, enabled = enabled, role = Role.Switch) {
                haptics(if (it) StillHaptic.Start else StillHaptic.Stop)
                onCheckedChange(it)
            },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            BasicText(
                label,
                style = TextStyle(
                    fontFamily = StillTitleFont,
                    color = if (enabled) palette.ink else palette.subtle,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                ),
            )
            if (!subtitle.isNullOrBlank()) {
                BasicText(
                    subtitle,
                    style = StillTextStyles.description.copy(color = palette.muted),
                )
            }
        }
        Switch(
            checked = checked,
            onCheckedChange = null,
            thumbContent = if (checked) {
                { StillIcon(AlphaIcon.Check, palette.accent, Modifier.size(15.dp)) }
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
        modifier = modifier.heightIn(min = 48.dp),
        enabled = enabled,
        thumb = {
            Box(
                Modifier.size(5.dp, 28.dp)
                    .background(if (enabled) palette.accent else palette.muted, CircleShape),
            )
        },
        track = { state ->
            Canvas(Modifier.fillMaxWidth().height(16.dp)) {
                val span = valueRange.endInclusive - valueRange.start
                val fraction = if (span > 0f) ((state.value - valueRange.start) / span).coerceIn(0f, 1f) else 0f
                val rtl = layoutDirection == LayoutDirection.Rtl
                val thumbX = size.width * if (rtl) 1f - fraction else fraction
                val gap = 4.dp.toPx()
                val leftEnd = (thumbX - gap).coerceAtLeast(0f)
                val rightStart = (thumbX + gap).coerceAtMost(size.width)
                val active = if (enabled) palette.accent else palette.muted
                val trackBg = palette.surfaceHighest
                val radius = CornerRadius(size.height / 2f)
                if (leftEnd > 0f) {
                    drawRoundRect(
                        color = if (rtl) trackBg else active,
                        size = Size(leftEnd, size.height),
                        cornerRadius = radius,
                    )
                }
                if (size.width - rightStart > 0f) {
                    drawRoundRect(
                        color = if (rtl) active else trackBg,
                        topLeft = Offset(rightStart, 0f),
                        size = Size(size.width - rightStart, size.height),
                        cornerRadius = radius,
                    )
                }
                // M3E end stop dot.
                val stopDotX = if (rtl) 6.dp.toPx() else size.width - 6.dp.toPx()
                drawCircle(
                    color = if (enabled) palette.accent.copy(alpha = 0.7f) else palette.subtle,
                    radius = 2.5.dp.toPx(),
                    center = Offset(stopDotX, size.height / 2f),
                )
            }
        },
    )
}

/**
 * Unified expressive in-composition modal sheet used across Catalog, Settings, EpisodeBrowser,
 * SourceSelector, and Player. Avoids separate Dialog window focus loops and cross-window blur jank.
 */
@Composable
internal fun StillSheet(
    onDismiss: () -> Unit,
    portraitHeightFraction: Float = 0.86f,
    scrimAlpha: Float = 0.48f,
    eyebrow: String? = null,
    title: String? = null,
    scrollableContent: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    val palette = LocalStillPalette.current
    val motion = LocalStillMotionEnabled.current
    val config = LocalConfiguration.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val isLandscape = config.orientation == Configuration.ORIENTATION_LANDSCAPE ||
        config.screenWidthDp > config.screenHeightDp
    val surfaceColor = palette.sheetFallbackBg.copy(alpha = 0.96f)

    val enterProgress = remember { Animatable(if (motion) 0f else 1f) }
    val dragOffsetY = remember { Animatable(0f) }
    var sheetHeightPx by remember { mutableFloatStateOf(with(density) { 360.dp.toPx() }) }
    var dismissing by remember { mutableStateOf(false) }
    val currentOnDismiss by rememberUpdatedState(onDismiss)
    val slideDistancePx = with(density) { 64.dp.toPx() }
    val dismissThresholdPx = minOf(with(density) { 110.dp.toPx() }, (sheetHeightPx * 0.28f).coerceAtLeast(with(density) { 64.dp.toPx() }))

    fun animateDismiss() {
        if (dismissing) return
        dismissing = true
        scope.launch {
            if (motion) {
                enterProgress.animateTo(0f, tween(durationMillis = StillMotion.PlayerHudMs))
            }
            currentOnDismiss()
        }
    }

    fun settleOrDismiss(velocityY: Float) {
        if (dismissing) return
        if (dragOffsetY.value > dismissThresholdPx || velocityY > 1100f) {
            animateDismiss()
        } else {
            scope.launch {
                if (motion) {
                    dragOffsetY.animateTo(0f, StillMotion.spatialDefault, initialVelocity = velocityY)
                } else {
                    dragOffsetY.snapTo(0f)
                }
            }
        }
    }

    LaunchedEffect(motion) {
        if (!dismissing) {
            if (motion) {
                enterProgress.animateTo(1f, tween(durationMillis = StillMotion.SheetMs))
            } else {
                enterProgress.snapTo(1f)
            }
        }
    }

    val nestedScrollConnection = remember(dismissThresholdPx, motion) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (isLandscape || dismissing || source != NestedScrollSource.UserInput) return Offset.Zero
                val current = dragOffsetY.value
                if (current > 0f && available.y < 0f) {
                    val consumedY = available.y.coerceAtLeast(-current)
                    scope.launch(start = CoroutineStart.UNDISPATCHED) {
                        dragOffsetY.snapTo((current + consumedY).coerceAtLeast(0f))
                    }
                    return Offset(0f, consumedY)
                }
                return Offset.Zero
            }

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (isLandscape || dismissing || source != NestedScrollSource.UserInput) return Offset.Zero
                if (available.y > 0f) {
                    scope.launch(start = CoroutineStart.UNDISPATCHED) {
                        dragOffsetY.snapTo((dragOffsetY.value + available.y).coerceAtLeast(0f))
                    }
                    return Offset(0f, available.y)
                }
                return Offset.Zero
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                if (!isLandscape && dragOffsetY.value > 0f) {
                    settleOrDismiss(available.y)
                    return available
                }
                return Velocity.Zero
            }

            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                if (!isLandscape && dragOffsetY.value > 0f) {
                    settleOrDismiss(available.y)
                    return available
                }
                return Velocity.Zero
            }
        }
    }

    BackHandler(onBack = ::animateDismiss)
    val setDockSuppressed = LocalStillModalSuppressDock.current
    androidx.compose.runtime.DisposableEffect(setDockSuppressed) {
        setDockSuppressed(true)
        onDispose { setDockSuppressed(false) }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer { alpha = enterProgress.value }
            .background(Color.Black.copy(alpha = scrimAlpha))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = ::animateDismiss,
            )
            .safeDrawingPadding()
            .then(if (isLandscape) Modifier else Modifier.padding(top = 12.dp)),
        contentAlignment = if (isLandscape) Alignment.CenterEnd else Alignment.BottomCenter,
    ) {
        val headerBlock: @Composable () -> Unit = {
            if (!eyebrow.isNullOrBlank() || !title.isNullOrBlank()) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        if (!eyebrow.isNullOrBlank()) {
                            BasicText(
                                text = eyebrow.uppercase(),
                                style = StillTextStyles.eyebrow.copy(color = palette.accent),
                                maxLines = 1,
                            )
                        }
                        if (!title.isNullOrBlank()) {
                            BasicText(
                                text = title,
                                style = TextStyle(
                                    fontFamily = StillTitleFont,
                                    color = palette.ink,
                                    fontSize = 23.sp,
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = (-0.9).sp,
                                ),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    StillIconButton(
                        description = "Close",
                        onClick = ::animateDismiss,
                        size = if (scrollableContent) 48.dp else 40.dp,
                        border = false,
                        containerColor = palette.surfaceHighest,
                    ) {
                        StillIcon(AlphaIcon.Close, palette.ink, Modifier.size(19.dp))
                    }
                }
            }
        }

        if (isLandscape) {
            val panelShape = RoundedCornerShape(topStart = 28.dp, bottomStart = 28.dp)
            val maxPanelWidth = (config.screenWidthDp.dp * 0.48f).coerceIn(300.dp, 410.dp)
            Column(
                modifier = Modifier
                    .fillMaxHeight()
                    .widthIn(min = 280.dp, max = maxPanelWidth)
                    .graphicsLayer {
                        translationX = (1f - enterProgress.value) * slideDistancePx
                    }
                    .clip(panelShape)
                    .background(surfaceColor, panelShape)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {},
                    )
                    .padding(horizontal = 20.dp, vertical = 18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                headerBlock()
                if (scrollableContent) {
                    Column(
                        Modifier.weight(1f, fill = false).fillMaxWidth().verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        content = content,
                    )
                } else {
                    content()
                }
            }
        } else {
            val sheetShape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
            val maxSheetHeight = (config.screenHeightDp * portraitHeightFraction).dp.coerceAtLeast(240.dp)
            val velocityTracker = remember { VelocityTracker() }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = maxSheetHeight)
                    .graphicsLayer {
                        translationY = (1f - enterProgress.value) * slideDistancePx + dragOffsetY.value.coerceAtLeast(0f)
                    }
                    .clip(sheetShape)
                    .background(surfaceColor, sheetShape)
                    .onSizeChanged { sheetHeightPx = it.height.toFloat() }
                    .nestedScroll(nestedScrollConnection)
                    .pointerInput(dismissThresholdPx, motion) {
                        detectVerticalDragGestures(
                            onDragStart = {
                                if (!dismissing) {
                                    velocityTracker.resetTracking()
                                    scope.launch(start = CoroutineStart.UNDISPATCHED) { dragOffsetY.stop() }
                                }
                            },
                            onDragCancel = { settleOrDismiss(0f) },
                            onDragEnd = { settleOrDismiss(velocityTracker.calculateVelocity().y) },
                            onVerticalDrag = { change, dragAmount ->
                                if (!dismissing && (dragAmount > 0f || dragOffsetY.value > 0f)) {
                                    change.consume()
                                    velocityTracker.addPosition(change.uptimeMillis, change.position)
                                    scope.launch(start = CoroutineStart.UNDISPATCHED) {
                                        dragOffsetY.snapTo((dragOffsetY.value + dragAmount).coerceAtLeast(0f))
                                    }
                                }
                            },
                        )
                    }
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {},
                    )
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterHorizontally)
                        .padding(bottom = 2.dp)
                        .width(38.dp)
                        .height(4.dp)
                        .clip(CircleShape)
                        .background(palette.sheetHandle)
                        .semantics { contentDescription = "Drag down to dismiss" },
                )
                headerBlock()
                if (scrollableContent) {
                    Column(
                        Modifier.weight(1f, fill = false).fillMaxWidth().verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        content = content,
                    )
                } else {
                    content()
                }
            }
        }
    }
}

/**
 * Expressive confirmation dialog for irreversible actions (clear history, remove repo, reset theme).
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun StillConfirmDialog(
    title: String,
    message: String,
    confirmLabel: String,
    cancelLabel: String = "Cancel",
    destructive: Boolean = true,
    icon: AlphaIcon = if (destructive) AlphaIcon.Delete else AlphaIcon.Info,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = LocalStillPalette.current
    val haptics = rememberStillHaptics()
    StillSheet(onDismiss = onDismiss, portraitHeightFraction = 0.5f) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            val iconTint = if (destructive) palette.error else palette.accent
            Box(
                Modifier
                    .size(48.dp)
                    .background(iconTint.copy(alpha = 0.14f), MaterialShapes.Cookie7Sided.toShape()),
                contentAlignment = Alignment.Center,
            ) {
                StillIcon(icon, iconTint, Modifier.size(22.dp))
            }
            BasicText(
                text = title,
                style = TextStyle(
                    fontFamily = StillTitleFont,
                    color = palette.ink,
                    fontSize = 21.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = (-0.5).sp,
                ),
                modifier = Modifier.weight(1f),
            )
        }
        BasicText(
            text = message,
            style = StillTextStyles.description.copy(color = palette.muted, fontSize = 13.5.sp, lineHeight = 19.sp),
        )
        Row(
            Modifier.fillMaxWidth().padding(top = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val cancelInteraction = remember { MutableInteractionSource() }
            Box(
                Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .stillSpringPress(cancelInteraction, 0.96f)
                    .clip(CircleShape)
                    .background(palette.surfaceHigh)
                    .clickable(interactionSource = cancelInteraction, indication = null, role = Role.Button) {
                        haptics(StillHaptic.Tap)
                        onDismiss()
                    },
                contentAlignment = Alignment.Center,
            ) {
                BasicText(
                    cancelLabel,
                    style = TextStyle(fontFamily = StillTitleFont, color = palette.ink, fontSize = 14.sp, fontWeight = FontWeight.Bold),
                )
            }
            val confirmInteraction = remember { MutableInteractionSource() }
            val confirmBg = if (destructive) palette.error else palette.accent
            val confirmFg = if (destructive) palette.onError else palette.onAccent
            Box(
                Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .stillSpringPress(confirmInteraction, 0.96f)
                    .clip(CircleShape)
                    .background(confirmBg)
                    .clickable(interactionSource = confirmInteraction, indication = null, role = Role.Button) {
                        haptics(if (destructive) StillHaptic.Reject else StillHaptic.Confirm)
                        onConfirm()
                    },
                contentAlignment = Alignment.Center,
            ) {
                BasicText(
                    confirmLabel,
                    style = TextStyle(fontFamily = StillTitleFont, color = confirmFg, fontSize = 14.sp, fontWeight = FontWeight.Bold),
                )
            }
        }
    }
}

@Composable
internal fun StillBanner(
    title: String,
    subtitle: String? = null,
    icon: AlphaIcon = AlphaIcon.Info,
    tone: StillStatusTone = StillStatusTone.Neutral,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val palette = LocalStillPalette.current
    val bg = when (tone) {
        StillStatusTone.Error -> palette.errorContainer.copy(alpha = 0.72f)
        StillStatusTone.Positive -> palette.positiveContainer.copy(alpha = 0.65f)
        StillStatusTone.Offline -> palette.surfaceHighest
        StillStatusTone.Empty -> palette.accentDim
        StillStatusTone.Neutral -> palette.accentDim
    }
    val iconColor = when (tone) {
        StillStatusTone.Error -> palette.error
        StillStatusTone.Positive -> palette.positive
        StillStatusTone.Offline -> palette.muted
        else -> palette.accent
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(bg)
            .padding(horizontal = 14.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        StillIcon(icon, iconColor, Modifier.size(19.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            BasicText(
                text = title,
                style = TextStyle(fontFamily = StillTitleFont, color = palette.ink, fontSize = 13.5.sp, fontWeight = FontWeight.Bold),
            )
            if (!subtitle.isNullOrBlank()) {
                BasicText(
                    text = subtitle,
                    style = StillTextStyles.description.copy(color = palette.muted),
                )
            }
        }
        if (actionLabel != null && onAction != null) {
            StillChip(label = actionLabel, selected = false, onClick = onAction)
        }
    }
}

/** Callback provided by CatalogBody so open modals smoothly hide and disable the floating dock. */
internal val LocalStillModalSuppressDock = staticCompositionLocalOf<(Boolean) -> Unit> { {} }

/** Shared STILL brand mark used at the same horizontal inset and baseline across root screens. */
@Composable
internal fun StillBrandMark(
    modifier: Modifier = Modifier,
    inkColor: Color = LocalStillPalette.current.ink,
    accentColor: Color = LocalStillPalette.current.accent,
) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        StillIcon(AlphaIcon.Brand, accentColor, Modifier.size(22.dp))
        BasicText(
            text = "still.",
            style = StillTextStyles.brandWordmark.copy(color = inkColor),
        )
    }
}

/**
 * Solid Material 3 Expressive tonal surface helper.
 * Avoids Liquid Glass, backdrop blur, and unnecessary decorative borders across all screens.
 */
@Composable
internal fun Modifier.stillGlassSurface(
    shape: Shape,
    fallbackColor: Color = LocalStillPalette.current.surfaceHigh,
    borderColor: Color = Color.Transparent,
    @Suppress("UNUSED_PARAMETER") hazeState: dev.chrisbanes.haze.HazeState? = null,
    @Suppress("UNUSED_PARAMETER") blurEnabled: Boolean = false,
): Modifier {
    val solidSurface = fallbackColor.copy(alpha = 1f)
    return this
        .clip(shape)
        .background(solidSurface, shape)
        .then(
            if (borderColor != Color.Transparent) {
                Modifier.border(0.75.dp, borderColor, shape)
            } else {
                Modifier
            },
        )
}

/**
 * Expressive animated rounded corner shape that responds cleanly to press/active states
 * without altering sibling layout bounds.
 */
@Composable
internal fun rememberStillMorphShape(
    pressed: Boolean,
    active: Boolean = false,
    restingRadius: Dp = 18.dp,
    activeRadius: Dp = 24.dp,
    pressedRadius: Dp = 11.dp,
): Shape {
    val motion = LocalStillMotionEnabled.current
    val target = when {
        pressed -> pressedRadius
        active -> activeRadius
        else -> restingRadius
    }
    val radius by animateDpAsState(
        targetValue = target,
        animationSpec = if (motion) StillMotion.dpMorph else tween(0),
        label = "Morph corner radius",
    )
    return RoundedCornerShape(radius)
}

/**
 * Item for a connected floating control group whose outer group boundaries remain stationary
 * during press compression, color shifts, and internal corner morphing.
 */
@Composable
internal fun StillConnectedDockButton(
    label: String,
    icon: AlphaIcon,
    index: Int,
    count: Int,
    modifier: Modifier = Modifier,
    tonal: Boolean = false,
    accent: Boolean = false,
    active: Boolean = false,
    fillSlotWidth: Boolean = false,
    contentDescriptionText: String = label,
    onClick: () -> Unit,
) {
    val palette = LocalStillPalette.current
    val motion = LocalStillMotionEnabled.current
    val haptics = rememberStillHaptics()
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()

    val outerRadius = 22.dp
    val innerBase = if (active) 16.dp else 7.dp
    val innerRadius by animateDpAsState(
        targetValue = if (pressed) 14.dp else innerBase,
        animationSpec = if (motion) StillMotion.dpMorph else tween(0),
        label = "Dock item inner corner",
    )
    val startRadius = if (index == 0) outerRadius else innerRadius
    val endRadius = if (index == count - 1) outerRadius else innerRadius
    val shape = RoundedCornerShape(
        topStart = startRadius,
        bottomStart = startRadius,
        topEnd = endRadius,
        bottomEnd = endRadius,
    )
    val baseBg = when {
        accent -> palette.accent
        active -> palette.accentDim
        tonal -> palette.surfaceHigh
        else -> Color(0xC2131C20)
    }
    val pressedBg = when {
        accent -> lerp(palette.accent, palette.onAccent, 0.14f)
        tonal -> palette.surfaceHighest
        else -> Color(0xE01F2C32)
    }
    val bg by animateColorAsState(
        targetValue = if (pressed) pressedBg else baseBg,
        animationSpec = if (motion) StillMotion.colorEffect else tween(0),
        label = "Dock item bg",
    )
    val tint = when {
        accent -> palette.onAccent
        active -> palette.accent
        tonal -> palette.ink
        else -> Color(0xFFF2F4F1)
    }
    // Outer touch slot is strictly bounded (min 48dp touch height, content-aware min/max width when not weighted).
    // Inner visible pill never calls fillMaxWidth() inside an unbounded Row so neighboring controls stay visible.
    val outerSlotModifier = if (fillSlotWidth) {
        modifier.heightIn(min = 48.dp)
    } else {
        modifier
            .heightIn(min = 48.dp)
            .widthIn(min = 58.dp, max = 96.dp)
    }
    val innerPillModifier = if (fillSlotWidth) {
        Modifier
            .fillMaxWidth()
            .heightIn(min = 46.dp)
    } else {
        Modifier
            .widthIn(min = 58.dp, max = 96.dp)
            .height(46.dp)
    }
    Box(
        modifier = outerSlotModifier
            .clickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                onClick = {
                    haptics(if (accent) StillHaptic.Tap else StillHaptic.Tick)
                    onClick()
                },
            )
            .semantics {
                contentDescription = contentDescriptionText
                this.selected = active
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = innerPillModifier
                .stillSpringPress(interaction, pressedScale = 0.94f)
                .clip(shape)
                .background(bg)
                .padding(horizontal = 10.dp, vertical = 5.dp),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                StillIcon(icon, tint, Modifier.size(19.dp))
                BasicText(
                    text = label,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    style = TextStyle(
                        fontFamily = StillTitleFont,
                        color = tint,
                        fontSize = 10.sp,
                        fontWeight = if (accent || active) FontWeight.ExtraBold else FontWeight.SemiBold,
                    ),
                )
            }
        }
    }
}

