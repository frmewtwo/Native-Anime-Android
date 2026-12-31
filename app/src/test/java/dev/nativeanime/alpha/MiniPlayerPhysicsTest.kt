package dev.nativeanime.alpha

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MiniPlayerPhysicsTest {

    @Test
    fun dragProgressClampsCleanlyBetweenMiniAndExpanded() {
        assertEquals(0f, MiniPlayerPhysics.computeExpandProgressAfterDrag(0f, 100f, 400f), 0.001f)
        assertEquals(1f, MiniPlayerPhysics.computeExpandProgressAfterDrag(1f, -100f, 400f), 0.001f)
        assertEquals(0.5f, MiniPlayerPhysics.computeExpandProgressAfterDrag(1f, 200f, 400f), 0.001f)
        assertEquals(0.5f, MiniPlayerPhysics.computeExpandProgressAfterDrag(0f, -200f, 400f), 0.001f)
    }

    @Test
    fun settleToMiniRespectsVelocityAndProgressThresholds() {
        assertTrue(MiniPlayerPhysics.shouldSettleToMini(progress = 0.85f, velocityY = 1200f))
        assertFalse(MiniPlayerPhysics.shouldSettleToMini(progress = 0.25f, velocityY = -1200f))
        assertTrue(MiniPlayerPhysics.shouldSettleToMini(progress = 0.60f, velocityY = 0f))
        assertFalse(MiniPlayerPhysics.shouldSettleToMini(progress = 0.80f, velocityY = 0f))
    }

    @Test
    fun dismissMiniHandlesHorizontalDownwardAndVelocityFling() {
        assertFalse(MiniPlayerPhysics.shouldDismissMini(20f, 20f, 360f, 100f, 50f))
        assertTrue(MiniPlayerPhysics.shouldDismissMini(140f, 0f, 360f, 0f, 0f))
        assertTrue(MiniPlayerPhysics.shouldDismissMini(-140f, 0f, 360f, 0f, 0f))
        assertTrue(MiniPlayerPhysics.shouldDismissMini(0f, 150f, 360f, 0f, 0f))
        assertTrue(MiniPlayerPhysics.shouldDismissMini(10f, 0f, 360f, -1200f, 0f))
        assertTrue(MiniPlayerPhysics.shouldDismissMini(0f, 10f, 360f, 0f, 1100f))
    }

    @Test
    fun normalizeVelocityScalesWithTravelAndClamps() {
        assertEquals(-2f, MiniPlayerPhysics.normalizeVelocity(1000f, 500f), 0.001f)
        assertEquals(6f, MiniPlayerPhysics.normalizeVelocity(-10_000f, 400f), 0.001f)
        assertEquals(-6f, MiniPlayerPhysics.normalizeVelocity(10_000f, 400f), 0.001f)
    }

    @Test
    fun interpolateRectAndRadiusStayExactAtEndpointsAndMidpoint() {
        val mini = Rect(20f, 800f, 124f, 858f)
        val expanded = Rect(0f, 100f, 400f, 325f)
        assertEquals(mini, MiniPlayerPhysics.interpolateRect(mini, expanded, 0f))
        assertEquals(expanded, MiniPlayerPhysics.interpolateRect(mini, expanded, 1f))
        val mid = MiniPlayerPhysics.interpolateRect(mini, expanded, 0.5f)
        assertEquals(10f, mid.left, 0.001f)
        assertEquals(450f, mid.top, 0.001f)
        assertEquals(14.dp, MiniPlayerPhysics.interpolateRadius(14.dp, 22.dp, 0f))
        assertEquals(22.dp, MiniPlayerPhysics.interpolateRadius(14.dp, 22.dp, 1f))
        assertEquals(18.dp, MiniPlayerPhysics.interpolateRadius(14.dp, 22.dp, 0.5f))
    }

    @Test
    fun playerDestinationFlagsAndSpaceReservationAreExplicit() {
        assertFalse(PlayerDestination.Closed.isExpanded)
        assertFalse(PlayerDestination.Closed.reservesCatalogSpace)
        assertFalse(PlayerDestination.Mini.isExpanded)
        assertTrue(PlayerDestination.Mini.reservesCatalogSpace)
        assertTrue(PlayerDestination.ExpandedPortrait.isExpanded)
        assertFalse(PlayerDestination.ExpandedPortrait.reservesCatalogSpace)
        assertTrue(PlayerDestination.ExpandedLandscape.isExpanded)
        assertFalse(PlayerDestination.ExpandedLandscape.reservesCatalogSpace)
    }

    @Test
    fun resolveMiniCardBoundsRejectsStalePreRotationCoordinates() {
        val staleLandscape = Rect(24f, 900f, 2300f, 1080f)
        val resolved = MiniPlayerPhysics.resolveMiniCardBounds(
            measured = staleLandscape,
            rootWidthPx = 1080f,
            rootHeightPx = 2400f,
            horizontalMarginPx = 36f,
            cardHeightPx = 204f,
            bottomClearancePx = 246f,
        )
        assertEquals(36f, resolved.left, 0.01f)
        assertEquals(1044f, resolved.right, 0.01f)
        assertEquals(2154f, resolved.bottom, 0.01f)
        assertEquals(204f, resolved.height, 0.01f)
    }

    @Test
    fun landscapeViewportGeometryKeepsExactZeroDeviationForLeftRightAndNoCutout() {
        val scenarios = listOf(
            // (windowW, leftInset, rightInset)
            Triple(915.dp, 36.dp, 0.dp),   // left camera cutout
            Triple(915.dp, 0.dp, 36.dp),   // right camera cutout (rotated 180 deg)
            Triple(915.dp, 0.dp, 0.dp),    // no cutout
            Triple(800.dp, 48.dp, 24.dp),  // cutout + 3-button nav bar
            Triple(1024.dp, 28.dp, 28.dp), // tablet symmetrical insets
        )
        scenarios.forEach { (winW, left, right) ->
            val g = computeLandscapeViewportGeometry(
                windowWidthDp = winW,
                windowHeightDp = 412.dp,
                leftInsetDp = left,
                rightInsetDp = right,
                topInsetDp = 0.dp,
                bottomInsetDp = 16.dp,
                baseEdgePaddingDp = 18.dp,
                sidePanelWidthDp = 0.dp,
            )
            assertEquals(g.hudStartPaddingDp.value, g.hudEndPaddingDp.value, 0.01f)
            assertTrue(g.hudStartPaddingDp >= maxOf(left, right) + 18.dp)
            assertTrue("Center deviation must be <= 1dp", abs((g.hudCenterXDp - g.videoCenterXDp).value) <= 1.0f)
            assertTrue("Video center must match window center", abs((g.videoCenterXDp - winW / 2f).value) <= 1.0f)
        }
    }

    @Test
    fun landscapeViewportGeometryRecentersOnUsableViewportWithSubtitleStudioPanel() {
        val g = computeLandscapeViewportGeometry(
            windowWidthDp = 915.dp,
            windowHeightDp = 412.dp,
            leftInsetDp = 36.dp,
            rightInsetDp = 0.dp,
            topInsetDp = 0.dp,
            bottomInsetDp = 16.dp,
            baseEdgePaddingDp = 18.dp,
            sidePanelWidthDp = 320.dp,
        )
        assertTrue(g.hasSidePanel)
        assertEquals(595.dp.value, g.videoViewportWidthDp.value, 0.01f)
        assertEquals(297.5f, g.videoCenterXDp.value, 0.01f)
        assertTrue(g.hudStartPaddingDp.value >= 54f)
        assertEquals(g.hudStartPaddingDp.value, g.hudEndPaddingDp.value, 0.01f)
        assertEquals(g.videoCenterXDp.value, g.hudCenterXDp.value, 0.01f)
    }

    @Test
    fun homeHeroFeaturedLimitMatchesVerifiedNuvioMobileCount() {
        assertEquals(8, HOME_HERO_FEATURED_LIMIT)
    }
}
