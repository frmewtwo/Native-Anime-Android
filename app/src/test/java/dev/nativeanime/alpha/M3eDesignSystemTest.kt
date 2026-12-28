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
            assertEquals(StillTitleFont, base.fontFamily)
            assertEquals(StillTitleFont, emphasized.fontFamily)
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
}
