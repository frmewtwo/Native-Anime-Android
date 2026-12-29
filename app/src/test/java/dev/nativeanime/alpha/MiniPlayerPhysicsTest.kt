package dev.nativeanime.alpha

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MiniPlayerPhysicsTest {

    @Test
    fun expandProgressTracksFingerDragContinuouslyAndClamps() {
        assertEquals(1f, MiniPlayerPhysics.computeExpandProgressAfterDrag(1f, 0f, 500f), 0.001f)
        assertEquals(0.5f, MiniPlayerPhysics.computeExpandProgressAfterDrag(1f, 250f, 500f), 0.001f)
        assertEquals(0f, MiniPlayerPhysics.computeExpandProgressAfterDrag(1f, 700f, 500f), 0.001f)
        assertEquals(1f, MiniPlayerPhysics.computeExpandProgressAfterDrag(0.6f, -400f, 500f), 0.001f)
        assertEquals(0.4f, MiniPlayerPhysics.computeExpandProgressAfterDrag(0f, -200f, 500f), 0.001f)
    }

    @Test
    fun minimizeSettleHonorsVelocityAndPositionThreshold() {
        // Fast downward fling minimizes even above threshold.
        assertTrue(MiniPlayerPhysics.shouldSettleToMini(progress = 0.88f, velocityY = 1200f))
        // Fast upward fling expands even below threshold.
        assertFalse(MiniPlayerPhysics.shouldSettleToMini(progress = 0.40f, velocityY = -1200f))
        // Slow release uses position threshold.
        assertTrue(MiniPlayerPhysics.shouldSettleToMini(progress = 0.60f, velocityY = 50f))
        assertFalse(MiniPlayerPhysics.shouldSettleToMini(progress = 0.82f, velocityY = 50f))
    }

    @Test
    fun dismissMiniHonorsHorizontalVerticalDistanceAndVelocity() {
        assertFalse(MiniPlayerPhysics.shouldDismissMini(20f, 10f, 400f, 100f, 50f))
        assertTrue(MiniPlayerPhysics.shouldDismissMini(180f, 0f, 400f, 0f, 0f))
        assertTrue(MiniPlayerPhysics.shouldDismissMini(-180f, 0f, 400f, 0f, 0f))
        assertTrue(MiniPlayerPhysics.shouldDismissMini(0f, 160f, 400f, 0f, 0f))
        assertTrue(MiniPlayerPhysics.shouldDismissMini(10f, 0f, 400f, 1400f, 0f))
        assertTrue(MiniPlayerPhysics.shouldDismissMini(0f, 10f, 400f, 0f, 1400f))
    }

    @Test
    fun interpolatesRectAndCornerRadiusSmoothly() {
        val mini = Rect(left = 12f, top = 700f, right = 388f, bottom = 768f)
        val expanded = Rect(left = 0f, top = 0f, right = 400f, bottom = 860f)
        val start = MiniPlayerPhysics.interpolateRect(mini, expanded, 0f)
        val mid = MiniPlayerPhysics.interpolateRect(mini, expanded, 0.5f)
        val end = MiniPlayerPhysics.interpolateRect(mini, expanded, 1f)
        assertEquals(mini, start)
        assertEquals(expanded, end)
        assertEquals(6f, mid.left, 0.001f)
        assertEquals(350f, mid.top, 0.001f)
        assertEquals(394f, mid.right, 0.001f)
        assertEquals(814f, mid.bottom, 0.001f)

        assertEquals(20.dp, MiniPlayerPhysics.interpolateRadius(20.dp, 0.dp, 0f))
        assertEquals(10.dp, MiniPlayerPhysics.interpolateRadius(20.dp, 0.dp, 0.5f))
        assertEquals(0.dp, MiniPlayerPhysics.interpolateRadius(20.dp, 0.dp, 1f))
    }

    @Test
    fun presentationModesReserveCatalogSpaceOnlyWhenDockedOrTransitioning() {
        assertFalse(PlayerPresentationMode.Closed.reservesCatalogSpace)
        assertFalse(PlayerPresentationMode.Expanded.reservesCatalogSpace)
        assertTrue(PlayerPresentationMode.Mini.reservesCatalogSpace)
        assertTrue(PlayerPresentationMode.Minimizing.reservesCatalogSpace)
        assertTrue(PlayerPresentationMode.Dragging.reservesCatalogSpace)
        assertTrue(PlayerPresentationMode.Dismissing.reservesCatalogSpace)
    }

    @Test
    fun heroFeaturedCountMatchesVerifiedUpstreamNuvioLimit() {
        assertEquals(8, HOME_HERO_FEATURED_LIMIT)
    }
}
