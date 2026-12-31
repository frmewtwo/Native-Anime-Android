package dev.nativeanime.alpha

import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class M3eDesignSystemTest {

    @Test
    fun posterLayoutDefaultsToPortraitAndRoundTripsKeys() {
        assertEquals(PosterLayoutMode.Portrait, StillThemeConfig().posterLayout)
        assertEquals("portrait", PosterLayoutMode.Portrait.key)
        assertEquals("landscape", PosterLayoutMode.Landscape.key)
        val parsedUnknown = PosterLayoutMode.entries.firstOrNull { it.key == "grid_unknown" }
            ?: PosterLayoutMode.Portrait
        assertEquals(PosterLayoutMode.Portrait, parsedUnknown)
    }

    @Test
    fun extendedPaletteRolesMeetMinimumContrastAcrossThemes() {
        val configs = listOf(
            StillThemeConfig(mode = StillThemeMode.StillDark),
            StillThemeConfig(mode = StillThemeMode.Amoled),
            StillThemeConfig(mode = StillThemeMode.Light),
            StillThemeConfig(
                mode = StillThemeMode.StillDark,
                accentSource = StillAccentSource.Preset,
                accentPreset = StillAccentPreset.Amber,
            ),
            StillThemeConfig(
                mode = StillThemeMode.Light,
                accentSource = StillAccentSource.Preset,
                accentPreset = StillAccentPreset.Mint,
            ),
        )
        for (config in configs) {
            val palette = generateStillPalette(config, systemDark = config.mode != StillThemeMode.Light)
            val label = "${config.mode}/${config.accentSource}/${config.accentPreset}"
            assertTrue("$label onAccent/accent contrast", contrastRatio(palette.onAccent, palette.accent) >= 4.5f)
            assertTrue("$label onError/error contrast", contrastRatio(palette.onError, palette.error) >= 3.0f)
            assertTrue("$label onErrorContainer/errorContainer contrast", contrastRatio(palette.onErrorContainer, palette.errorContainer) >= 3.0f)
            assertTrue("$label onTertiary/tertiary contrast", contrastRatio(palette.onTertiary, palette.tertiary) >= 3.0f)
            assertTrue("$label onPositiveContainer/positiveContainer contrast", contrastRatio(palette.onPositiveContainer, palette.positiveContainer) >= 3.0f)
            assertTrue("$label onHighlight/highlight contrast", contrastRatio(palette.onHighlight, palette.highlight) >= 4.5f)
        }
    }

    @Test
    fun resolveAccessibleOnAccentHandlesExtremeColors() {
        assertTrue(contrastRatio(resolveAccessibleOnAccent(Color.White), Color.White) >= 4.5f)
        assertTrue(contrastRatio(resolveAccessibleOnAccent(Color.Black), Color.Black) >= 4.5f)
        assertTrue(contrastRatio(resolveAccessibleOnAccent(Color(0xFFF2CA85)), Color(0xFFF2CA85)) >= 4.5f)
    }

    @OptIn(ExperimentalMaterial3ExpressiveApi::class)
    @Test
    fun expressiveTypographyUsesStillTitleFontAndHeavierEmphasizedWeights() {
        val pairs = listOf(
            StillTypography.displayLarge to StillTypography.displayLargeEmphasized,
            StillTypography.headlineLarge to StillTypography.headlineLargeEmphasized,
            StillTypography.titleLarge to StillTypography.titleLargeEmphasized,
            StillTypography.titleMedium to StillTypography.titleMediumEmphasized,
            StillTypography.bodyLarge to StillTypography.bodyLargeEmphasized,
            StillTypography.labelLarge to StillTypography.labelLargeEmphasized,
        )
        assertNotNull(StillTitleFont)
        for ((base, emphasized) in pairs) {
            assertNotNull(base.fontFamily)
            assertEquals(base.fontFamily, emphasized.fontFamily)
            val baseWeight = base.fontWeight?.weight ?: 400
            val empWeight = emphasized.fontWeight?.weight ?: 400
            assertTrue("Expected emphasized weight ($empWeight) >= base ($baseWeight)", empWeight >= baseWeight)
        }
    }

    @Test
    fun playerSheetWidthClampsWithinLandscapeBounds() {
        assertEquals(300.dp, playerSheetWidth(480.dp))
        assertEquals(384.dp, playerSheetWidth(800.dp))
        assertEquals(410.dp, playerSheetWidth(1200.dp))
    }

    @Test
    fun defaultPlayerOrientationDefaultsToLandscapeAndMapsCorrectly() {
        assertEquals(DefaultPlayerOrientation.Landscape, StillPlaybackPreferences().defaultOrientation)
        assertEquals("portrait", DefaultPlayerOrientation.Portrait.key)
        assertEquals("landscape", DefaultPlayerOrientation.Landscape.key)
        assertEquals(
            android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT,
            resolveActivityOrientationForDefault(DefaultPlayerOrientation.Portrait),
        )
        assertEquals(
            android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE,
            resolveActivityOrientationForDefault(DefaultPlayerOrientation.Landscape),
        )
    }

    @Test
    fun subtitleBottomMarginAndMpvSubPosAreMonotonicWithoutDoubleAdding() {
        assertEquals(0f, resolveEffectiveSubtitleBottomMargin(0f, 0f), 0.0001f)
        assertEquals(0.06f, resolveEffectiveSubtitleBottomMargin(0.06f, 0f), 0.0001f)
        assertEquals(0.15f, resolveEffectiveSubtitleBottomMargin(0.15f, 0f), 0.0001f)
        assertEquals(0.25f, resolveEffectiveSubtitleBottomMargin(0.25f, 0f), 0.0001f)
        // HUD clearance wins when larger than user margin, without adding both together.
        assertEquals(0.22f, resolveEffectiveSubtitleBottomMargin(0.10f, 0.22f), 0.0001f)
        // User margin wins when larger than HUD clearance.
        assertEquals(0.25f, resolveEffectiveSubtitleBottomMargin(0.25f, 0.12f), 0.0001f)
        assertEquals(100, resolveMpvSubPos(0f))
        assertEquals(94, resolveMpvSubPos(0.06f))
        assertEquals(85, resolveMpvSubPos(0.15f))
        assertEquals(75, resolveMpvSubPos(0.25f))
        assertEquals(30, resolveMpvSubPos(0.95f))
    }

    @Test
    fun themeModeLabelsAreConciseToAvoidTruncation() {
        assertEquals(listOf("Still Dark", "AMOLED", "Light", "System"), StillThemeMode.entries.map { it.label })
    }

    @Test
    fun m3eDefaultsUseMaterialYouPeriwinkleFallbackAndSolidSurfaces() {
        val defaults = StillThemeConfig()
        assertEquals(StillThemeMode.System, defaults.mode)
        assertEquals(StillSurfaceSource.MaterialYou, defaults.surfaceSource)
        assertEquals(StillAccentSource.MaterialYou, defaults.accentSource)
        assertEquals(StillAccentPreset.Periwinkle, defaults.accentPreset)
        assertEquals(false, defaults.blurEnabled)
        assertEquals(false, defaults.ambientGlow)
    }

    @Test
    fun allCuratedPastelPalettesMeetContrastAcrossDarkLightAndAmoled() {
        val curated = listOf(
            StillAccentPreset.Periwinkle,
            StillAccentPreset.Sakura,
            StillAccentPreset.Apricot,
            StillAccentPreset.Ocean,
            StillAccentPreset.Matcha,
            StillAccentPreset.Mint,
        )
        val modes = listOf(StillThemeMode.StillDark, StillThemeMode.Amoled, StillThemeMode.Light)
        for (mode in modes) {
            for (preset in curated) {
                val config = StillThemeConfig(
                    mode = mode,
                    surfaceSource = StillSurfaceSource.StillOriginal,
                    accentSource = StillAccentSource.Preset,
                    accentPreset = preset,
                )
                val palette = generateStillPalette(config, systemDark = mode != StillThemeMode.Light)
                val label = "$mode/$preset"
                assertTrue("$label onAccent/accent contrast", contrastRatio(palette.onAccent, palette.accent) >= 4.5f)
                assertTrue("$label onSecondary/secondary contrast", contrastRatio(palette.onSecondary, palette.secondary) >= 4.5f)
                assertTrue("$label onTertiary/tertiary contrast", contrastRatio(palette.onTertiary, palette.tertiary) >= 4.5f)
                assertTrue("$label onHighlight/highlight contrast", contrastRatio(palette.onHighlight, palette.highlight) >= 4.5f)
            }
        }
    }

    @Test
    fun amoledUsesNeutralSurfaceLadder() {
        val palette = generateStillPalette(
            StillThemeConfig(mode = StillThemeMode.Amoled, surfaceSource = StillSurfaceSource.StillOriginal),
            systemDark = true,
        )
        assertEquals(Color(0xFF000000), palette.background)
        assertEquals(Color(0xFF0B0B0B), palette.surface)
        assertEquals(Color(0xFF141414), palette.surfaceHigh)
        assertEquals(Color(0xFF1E1E1E), palette.surfaceHighest)
        assertEquals(Color(0xFF282828), palette.secondaryButton)
    }

    @Test
    fun landscapeViewportCentersHudWhenSidePanelOpenAndLeftCutoutPresent() {
        val geometry = computeLandscapeViewportGeometry(
            windowWidthDp = 915.dp,
            windowHeightDp = 412.dp,
            leftInsetDp = 36.dp,
            rightInsetDp = 0.dp,
            topInsetDp = 0.dp,
            bottomInsetDp = 0.dp,
            baseEdgePaddingDp = 16.dp,
            sidePanelWidthDp = 340.dp,
        )
        assertEquals(geometry.videoCenterXDp.value, geometry.hudCenterXDp.value, 0.01f)
    }
}
