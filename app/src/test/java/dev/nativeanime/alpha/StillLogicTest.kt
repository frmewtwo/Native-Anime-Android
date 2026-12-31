package dev.nativeanime.alpha

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StillLogicTest {

    @Test
    fun navigationSnapFollowsPositionAndVelocity() {
        assertEquals(0, resolveSnappedTabIndex(currentFraction = 0.2f, velocityX = 0f, tabCount = 3))
        assertEquals(1, resolveSnappedTabIndex(currentFraction = 0.6f, velocityX = 0f, tabCount = 3))
        assertEquals(2, resolveSnappedTabIndex(currentFraction = 1.8f, velocityX = 0f, tabCount = 3))
        // Flick forward advances even before halfway
        assertEquals(1, resolveSnappedTabIndex(currentFraction = 0.25f, velocityX = 700f, tabCount = 3))
        assertEquals(2, resolveSnappedTabIndex(currentFraction = 1.15f, velocityX = 900f, tabCount = 3))
        // Flick backward steps back cleanly
        assertEquals(0, resolveSnappedTabIndex(currentFraction = 0.85f, velocityX = -700f, tabCount = 3))
        assertEquals(1, resolveSnappedTabIndex(currentFraction = 1.9f, velocityX = -650f, tabCount = 3))
        assertEquals(1, snapNavigationTab(currentFraction = 2.0f, velocityX = -700f, tabCount = 3, selectedIndex = 2))
        // Clamps safely at ends
        assertEquals(0, resolveSnappedTabIndex(currentFraction = 0f, velocityX = -999f, tabCount = 3))
        assertEquals(2, resolveSnappedTabIndex(currentFraction = 2f, velocityX = 999f, tabCount = 3))
        // Cancelled drag restores currently selected tab regardless of position or velocity
        assertEquals(0, snapNavigationTab(currentFraction = 1.85f, velocityX = 900f, tabCount = 3, selectedIndex = 0, cancelled = true))
        assertEquals(2, snapNavigationTab(currentFraction = 0.1f, velocityX = -900f, tabCount = 3, selectedIndex = 2, cancelled = true))
        // Clamps out-of-range selectedIndex on cancel
        assertEquals(2, snapNavigationTab(currentFraction = 0.5f, velocityX = 0f, tabCount = 3, selectedIndex = 9, cancelled = true))
    }

    @Test
    fun episodeRangesSplitLongRunningAnimeCleanly() {
        assertTrue(buildEpisodeRanges(0).isEmpty())
        assertTrue(buildEpisodeRanges(12).isEmpty())
        assertTrue(buildEpisodeRanges(24).isEmpty())
        assertEquals(listOf(1..24, 25..25), buildEpisodeRanges(25))
        assertEquals(listOf(1..24, 25..48, 49..72, 73..96, 97..100), buildEpisodeRanges(100))
    }

    @Test
    fun playerTimeAndSpeedFormatCorrectly() {
        assertEquals("0:00", formatPlayerTime(-5_000L))
        assertEquals("0:00", formatPlayerTime(0L))
        assertEquals("0:42", formatPlayerTime(42_000L))
        assertEquals("14:05", formatPlayerTime(845_000L))
        assertEquals("1:02:03", formatPlayerTime(3_723_000L))
        assertEquals("0.5×", formatPlaybackSpeed(0.5f))
        assertEquals("1×", formatPlaybackSpeed(1f))
        assertEquals("1.25×", formatPlaybackSpeed(1.25f))
        assertEquals("2×", formatPlaybackSpeed(2f))
    }

    @Test
    fun materialSymbolsVectorsParseCleanly() {
        AlphaIcon.entries.forEach { icon ->
            val outlined = resolveStillIconVector(icon, filled = false)
            val filled = resolveStillIconVector(icon, filled = true)
            if (icon == AlphaIcon.Brand) {
                assertEquals(24f, outlined.viewportWidth)
                assertEquals(24f, outlined.viewportHeight)
                assertEquals(24f, filled.viewportWidth)
            } else {
                assertEquals(960f, outlined.viewportWidth)
                assertEquals(960f, outlined.viewportHeight)
                assertEquals(960f, filled.viewportWidth)
                assertEquals(960f, filled.viewportHeight)
                assertTrue("${icon.name} should have child group/path", outlined.root.size > 0)
                assertTrue("${icon.name} filled should have child group/path", filled.root.size > 0)
            }
        }
    }

    @Test
    fun heroMetadataFallsBackToGenresWhenStatsMissing() {
        assertEquals(
            "84% · 2026 · 12 episodes",
            heroMetadata(score = 84, year = 2026, episodeCount = 12, genres = listOf("Action", "Drama")),
        )
        assertEquals(
            "Action · Fantasy",
            heroMetadata(score = null, year = null, episodeCount = null, genres = listOf("Action", "Fantasy", "Comedy")),
        )
        assertEquals(
            "Sci-Fi",
            heroMetadata(score = null, year = null, episodeCount = null, genres = listOf("", "Sci-Fi")),
        )
    }

    @Test
    fun generateStillPaletteSupportsAllModesPresetsCustomAndAccessibleContrast() {
        // Default fallback (without dynamic color) uses Periwinkle dark pastel palette
        val defaultPalette = generateStillPalette(StillThemeConfig(), systemDark = true, dynamicScheme = null)
        assertEquals(Color(0xFFC9BFFF), defaultPalette.accent)
        assertTrue(defaultPalette.isDark)
        assertTrue(contrastRatio(defaultPalette.onAccent, defaultPalette.accent) >= 4.5f)

        // AMOLED true black neutral surface ladder
        val amoled = generateStillPalette(StillThemeConfig(mode = StillThemeMode.Amoled), systemDark = false)
        assertEquals(Color(0xFF000000), amoled.background)
        assertEquals(Color(0xFF0B0B0B), amoled.surface)
        assertTrue(amoled.isDark)

        // Light mode soft Periwinkle surfaces + high-contrast ink
        val light = generateStillPalette(StillThemeConfig(mode = StillThemeMode.Light), systemDark = true)
        assertFalse(light.isDark)
        assertEquals(Color(0xFF5D4EA3), light.accent)
        assertTrue(contrastRatio(light.ink, light.surface) >= 12f)

        // System mode follows systemDark
        val systemDarkPalette = generateStillPalette(StillThemeConfig(mode = StillThemeMode.System), systemDark = true)
        val systemLightPalette = generateStillPalette(StillThemeConfig(mode = StillThemeMode.System), systemDark = false)
        assertTrue(systemDarkPalette.isDark)
        assertFalse(systemLightPalette.isDark)

        // Material You uses dynamicScheme when present and falls back to Periwinkle when null
        val customDynamic = darkColorScheme(primary = Color(0xFF88D498))
        val matYouDark = generateStillPalette(
            StillThemeConfig(mode = StillThemeMode.StillDark, accentSource = StillAccentSource.MaterialYou),
            systemDark = true,
            dynamicScheme = customDynamic,
        )
        assertEquals(Color(0xFF88D498), matYouDark.accent)
        val matYouFallback = generateStillPalette(
            StillThemeConfig(mode = StillThemeMode.StillDark, accentSource = StillAccentSource.MaterialYou),
            systemDark = true,
            dynamicScheme = null,
        )
        assertEquals(Color(0xFFC9BFFF), matYouFallback.accent)

        // Every mode x every preset guarantees >= 4.5:1 accent/onAccent contrast + Material scheme parity
        for (mode in StillThemeMode.entries) {
            for (systemDark in listOf(true, false)) {
                for (preset in StillAccentPreset.entries) {
                    val palette = generateStillPalette(
                        StillThemeConfig(mode = mode, accentSource = StillAccentSource.Preset, accentPreset = preset),
                        systemDark = systemDark,
                    )
                    val ratio = contrastRatio(palette.accent, palette.onAccent)
                    assertTrue(
                        "Expected >= 4.5 contrast for $mode/$preset (systemDark=$systemDark), got $ratio",
                        ratio >= 4.5f,
                    )
                    assertTrue(contrastRatio(palette.ink, palette.background) >= 7.0f)
                    val material = toMaterialColorScheme(palette)
                    assertEquals(palette.accent, material.primary)
                    assertEquals(palette.onAccent, material.onPrimary)
                    assertEquals(palette.background, material.background)
                }
            }
        }

        // Custom extreme colors (white, black, saturated orange, deep purple) also guarantee >= 4.5:1 onAccent
        val extremeCustomColors = listOf(0xFFFFFFFFL, 0xFF000000L, 0xFFFF6D00L, 0xFF6200EAL, 0xFF00E5FFL)
        for (mode in listOf(StillThemeMode.StillDark, StillThemeMode.Amoled, StillThemeMode.Light)) {
            for (argb in extremeCustomColors) {
                val palette = generateStillPalette(
                    StillThemeConfig(mode = mode, accentSource = StillAccentSource.Custom, customAccentArgb = argb),
                    systemDark = true,
                )
                val ratio = contrastRatio(palette.accent, palette.onAccent)
                assertTrue("Expected >= 4.5 contrast for custom 0x${argb.toString(16)} on $mode, got $ratio", ratio >= 4.5f)
                assertTrue("Expected accent visible on surface for 0x${argb.toString(16)} on $mode", contrastRatio(palette.accent, palette.surface) >= 2.5f)
            }
        }
        // Light scheme mapping check (Material You dynamic scheme surfaces pass through)
        val mockDynamicLight = lightColorScheme()
        val lightScheme = toMaterialColorScheme(generateStillPalette(StillThemeConfig(mode = StillThemeMode.Light), systemDark = false, dynamicScheme = mockDynamicLight))
        assertEquals(mockDynamicLight.background, lightScheme.background)
    }

    @Test
    fun settingsDeepSearchReturnsExactPrefKeysAndCategories() {
        assertTrue(StillSettingsIndex.search("   ").isEmpty())

        val amoledResults = StillSettingsIndex.search("AMOLED")
        assertTrue(amoledResults.isNotEmpty())
        assertEquals("appearance.theme_mode", amoledResults.first().prefKey)
        assertEquals(SettingsPage.Appearance, amoledResults.first().category)

        val subtitleColorResults = StillSettingsIndex.search("subtitle color")
        assertEquals("tracks.subtitle_color", subtitleColorResults.first().prefKey)
        assertEquals(SettingsPage.Tracks, subtitleColorResults.first().category)

        val tmdbResults = StillSettingsIndex.search("TMDB token")
        assertEquals("sources.tmdb_token", tmdbResults.first().prefKey)
        assertEquals(SettingsPage.Sources, tmdbResults.first().category)

        val mpvResults = StillSettingsIndex.search("libmpv")
        assertEquals("watching.engine", mpvResults.first().prefKey)
        assertEquals(SettingsPage.Watching, mpvResults.first().category)

        val seekResults = StillSettingsIndex.search("seek interval")
        assertEquals("controls.seek_interval", seekResults.first().prefKey)
        assertEquals(SettingsPage.Controls, seekResults.first().category)

        val cacheResults = StillSettingsIndex.search("Coil metadata")
        assertEquals("storage.cache_sizes", cacheResults.first().prefKey)
        assertEquals(SettingsPage.Storage, cacheResults.first().category)

        val licenseResults = StillSettingsIndex.search("licenses")
        assertEquals("about.licenses", licenseResults.first().prefKey)
        assertEquals(SettingsPage.About, licenseResults.first().category)

        // All 7 categories are covered in the deep search index
        assertEquals(SettingsPage.entries.toSet(), StillSettingsIndex.entries.map { it.category }.toSet())
    }

    @Test
    fun hexColorParserAndCacheSizeFormatterHandleEdgeCases() {
        assertEquals(0xFFC4E7DEL, parseHexColorArgb("#C4E7DE"))
        assertEquals(0xFF1C6B5DL, parseHexColorArgb("1c6b5d"))
        assertEquals(0xFFFF6D00L, parseHexColorArgb("00FF6D00")) // forces opaque alpha
        assertNull(parseHexColorArgb(""))
        assertNull(parseHexColorArgb("#12345"))
        assertNull(parseHexColorArgb("#ZZZZZZ"))

        assertEquals("#C4E7DE", formatHexColor(0xFFC4E7DEL))
        assertEquals("0 B", formatCacheBytes(-10L))
        assertEquals("512 B", formatCacheBytes(512L))
        assertEquals("1.5 KB", formatCacheBytes(1536L))
        assertEquals("2.0 MB", formatCacheBytes(2L * 1024L * 1024L))
    }
}
