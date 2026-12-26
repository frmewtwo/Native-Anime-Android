package dev.nativeanime.alpha

import org.junit.Assert.assertEquals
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
        // Clamps safely at ends
        assertEquals(0, resolveSnappedTabIndex(currentFraction = 0f, velocityX = -999f, tabCount = 3))
        assertEquals(2, resolveSnappedTabIndex(currentFraction = 2f, velocityX = 999f, tabCount = 3))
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
}
