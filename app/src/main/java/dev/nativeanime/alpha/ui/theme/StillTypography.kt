package dev.nativeanime.alpha.ui.theme

import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Typography
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontSynthesis
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import dev.nativeanime.alpha.R
import java.util.concurrent.ConcurrentHashMap

/**
 * Variable font preset options for STILL's Google Sans Flex typography engine.
 * Inspired by Petal's VariableFontFactory.kt, using the officially licensed
 * Google Sans Flex variable font (OFL-1.1) with cached FontFamily instances.
 */
internal enum class StillFontPreset(val key: String, val label: String, val description: String) {
    Expressive("expressive", "Expressive", "Soft rounded Google Sans Flex headings with crisp readable body"),
    Editorial("editorial", "Editorial", "Wider display headings with refined optical sizing"),
    Compact("compact", "Compact", "Tighter width for denser metadata and lists"),
    System("system", "System", "Device default sans-serif typeface"),
}

@OptIn(ExperimentalTextApi::class)
internal object StillVariableFontFactory {
    const val FLEX_FEATURES = "kern, liga, calt, ccmp"
    const val TABULAR_FEATURES = "tnum, kern, liga"

    private data class FamilyKey(
        val preset: StillFontPreset,
        val opticalSize: Int,
        val width: Int,
        val roundness: Int,
    )

    private val familyCache = ConcurrentHashMap<FamilyKey, FontFamily>()
    private val weights = intArrayOf(400, 500, 600, 700, 800)

    /**
     * Returns a cached variable FontFamily for Google Sans Flex pinned to the requested
     * optical size, width, and roundness axes. Falls back cleanly to system SansSerif
     * if variation font loading is unavailable on a given device/runtime.
     */
    fun familyFor(
        preset: StillFontPreset,
        opticalSize: Float,
        width: Float,
        roundness: Float,
    ): FontFamily {
        if (preset == StillFontPreset.System) return FontFamily.SansSerif
        val clampedOpsz = opticalSize.coerceIn(6f, 144f)
        val clampedWidth = width.coerceIn(75f, 125f)
        val clampedRound = roundness.coerceIn(0f, 100f)
        val key = FamilyKey(preset, clampedOpsz.toInt(), clampedWidth.toInt(), clampedRound.toInt())
        return familyCache.getOrPut(key) {
            runCatching {
                FontFamily(
                    weights.map { w ->
                        Font(
                            resId = R.font.google_sans_flex,
                            weight = FontWeight(w),
                            style = FontStyle.Normal,
                            variationSettings = FontVariation.Settings(
                                FontVariation.weight(w),
                                FontVariation.Setting("opsz", clampedOpsz),
                                FontVariation.Setting("wdth", clampedWidth),
                                FontVariation.Setting("ROND", clampedRound),
                            ),
                        )
                    },
                )
            }.getOrElse {
                FontFamily.SansSerif
            }
        }
    }

    /** Primary UI font family cached at default body optical size. */
    val defaultFamily: FontFamily
        get() = familyFor(
            preset = StillFontPreset.Expressive,
            opticalSize = 18f,
            width = 100f,
            roundness = 25f,
        )

    private data class RoleAxes(val width: Float, val roundness: Float)

    private fun axesFor(preset: StillFontPreset): Triple<RoleAxes, RoleAxes, RoleAxes> = when (preset) {
        StillFontPreset.Expressive -> Triple(
            RoleAxes(width = 106f, roundness = 65f), // Display
            RoleAxes(width = 102f, roundness = 45f), // Headings
            RoleAxes(width = 100f, roundness = 18f), // Body & labels
        )
        StillFontPreset.Editorial -> Triple(
            RoleAxes(width = 116f, roundness = 20f),
            RoleAxes(width = 106f, roundness = 12f),
            RoleAxes(width = 100f, roundness = 0f),
        )
        StillFontPreset.Compact -> Triple(
            RoleAxes(width = 88f, roundness = 35f),
            RoleAxes(width = 92f, roundness = 25f),
            RoleAxes(width = 96f, roundness = 10f),
        )
        StillFontPreset.System -> Triple(
            RoleAxes(100f, 0f),
            RoleAxes(100f, 0f),
            RoleAxes(100f, 0f),
        )
    }

    @OptIn(ExperimentalMaterial3ExpressiveApi::class)
    fun buildTypography(preset: StillFontPreset = StillFontPreset.Expressive): Typography {
        val (displayAxes, headingAxes, bodyAxes) = axesFor(preset)

        fun style(
            axes: RoleAxes,
            sizeSp: Float,
            lineHeightSp: Float,
            weight: Int,
            letterSpacingSp: Float,
            features: String = FLEX_FEATURES,
        ): TextStyle = TextStyle(
            fontFamily = familyFor(preset, sizeSp, axes.width, axes.roundness),
            fontWeight = FontWeight(weight),
            fontSynthesis = FontSynthesis.None,
            fontFeatureSettings = features,
            fontSize = sizeSp.sp,
            lineHeight = lineHeightSp.sp,
            letterSpacing = letterSpacingSp.sp,
        )

        return Typography(
            displayLarge = style(displayAxes, 48f, 54f, 700, -0.75f),
            displayMedium = style(displayAxes, 42f, 48f, 700, -0.5f),
            displaySmall = style(displayAxes, 34f, 40f, 700, -0.25f),
            headlineLarge = style(headingAxes, 32f, 38f, 700, -0.4f),
            headlineMedium = style(headingAxes, 28f, 34f, 650, -0.2f),
            headlineSmall = style(headingAxes, 24f, 30f, 650, -0.1f),
            titleLarge = style(headingAxes, 22f, 28f, 650, -0.1f),
            titleMedium = style(bodyAxes, 17f, 23f, 600, 0.0f),
            titleSmall = style(bodyAxes, 14f, 20f, 600, 0.05f),
            bodyLarge = style(bodyAxes, 16f, 24f, 400, 0.0f),
            bodyMedium = style(bodyAxes, 14f, 20f, 400, 0.15f),
            bodySmall = style(bodyAxes, 12f, 16f, 400, 0.3f),
            labelLarge = style(bodyAxes, 14f, 20f, 600, 0.1f),
            labelMedium = style(bodyAxes, 12f, 16f, 600, 0.4f),
            labelSmall = style(bodyAxes, 11f, 15f, 600, 0.45f),
            displayLargeEmphasized = style(displayAxes, 48f, 54f, 800, -0.75f),
            displayMediumEmphasized = style(displayAxes, 42f, 48f, 800, -0.5f),
            displaySmallEmphasized = style(displayAxes, 34f, 40f, 800, -0.25f),
            headlineLargeEmphasized = style(headingAxes, 32f, 38f, 800, -0.4f),
            headlineMediumEmphasized = style(headingAxes, 28f, 34f, 750, -0.2f),
            headlineSmallEmphasized = style(headingAxes, 24f, 30f, 750, -0.1f),
            titleLargeEmphasized = style(headingAxes, 22f, 28f, 750, -0.2f),
            titleMediumEmphasized = style(bodyAxes, 17f, 23f, 700, -0.1f),
            titleSmallEmphasized = style(bodyAxes, 14f, 20f, 700, 0.05f),
            bodyLargeEmphasized = style(bodyAxes, 16f, 24f, 500, 0.0f),
            bodyMediumEmphasized = style(bodyAxes, 14f, 20f, 500, 0.15f),
            bodySmallEmphasized = style(bodyAxes, 12f, 16f, 500, 0.3f),
            labelLargeEmphasized = style(bodyAxes, 14f, 20f, 700, 0.1f),
            labelMediumEmphasized = style(bodyAxes, 12f, 16f, 700, 0.4f),
            labelSmallEmphasized = style(bodyAxes, 11f, 15f, 700, 0.45f),
        )
    }
}
