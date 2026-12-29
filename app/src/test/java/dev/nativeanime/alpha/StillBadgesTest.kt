package dev.nativeanime.alpha

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StillBadgesTest {

    @Test
    fun formatsValidCommunityRatingsAndHidesMissingOrInvalid() {
        assertEquals("8.6", formatCommunityRating(86))
        assertEquals("10.0", formatCommunityRating(100))
        assertEquals("0.1", formatCommunityRating(1))
        assertNull(formatCommunityRating(null))
        assertNull(formatCommunityRating(0))
        assertNull(formatCommunityRating(-5))
        assertNull(formatCommunityRating(105))
    }

    @Test
    fun mapsAnimeFormatLabelsCleanly() {
        assertEquals("TV", formatAnimeFormatLabel("TV"))
        assertEquals("SHORT", formatAnimeFormatLabel("TV_SHORT"))
        assertEquals("MOVIE", formatAnimeFormatLabel("movie"))
        assertEquals("OVA", formatAnimeFormatLabel("OVA"))
        assertEquals("ONA", formatAnimeFormatLabel("ONA"))
        assertEquals("SPECIAL", formatAnimeFormatLabel("SPECIAL"))
        assertNull(formatAnimeFormatLabel(null))
        assertNull(formatAnimeFormatLabel("  "))
    }

    @Test
    fun mapsAnimeStatusesToSemanticTones() {
        assertEquals("Airing" to StillBadgeTone.Airing, formatAnimeStatusInfo("RELEASING"))
        assertEquals("Upcoming" to StillBadgeTone.Upcoming, formatAnimeStatusInfo("NOT_YET_RELEASED"))
        assertEquals("Finished" to StillBadgeTone.Finished, formatAnimeStatusInfo("FINISHED"))
        assertEquals("Hiatus" to StillBadgeTone.Paused, formatAnimeStatusInfo("HIATUS"))
        assertEquals("Cancelled" to StillBadgeTone.Paused, formatAnimeStatusInfo("CANCELLED"))
        assertNull(formatAnimeStatusInfo(null))
        assertNull(formatAnimeStatusInfo("UNKNOWN"))
    }

    @Test
    fun normalizesConfirmedVideoCodecs() {
        assertEquals("HEVC", normalizeVideoCodecLabel("hvc1.1.6.L120.90"))
        assertEquals("HEVC", normalizeVideoCodecLabel("hevc (Main 10)"))
        assertEquals("H.264", normalizeVideoCodecLabel("avc1.640028"))
        assertEquals("AV1", normalizeVideoCodecLabel("av01.0.08M.08"))
        assertEquals("VP9", normalizeVideoCodecLabel("vp09.00.31.08"))
        assertNull(normalizeVideoCodecLabel(null))
        assertNull(normalizeVideoCodecLabel("unknown"))
    }

    @Test
    fun connectedBadgeShapesReturnPillForSingleAndDistinctEndsForGroups() {
        assertEquals(StillPillBadgeShape, stillConnectedBadgeShape(0, 1))
        val first = stillConnectedBadgeShape(0, 3)
        val middle = stillConnectedBadgeShape(1, 3)
        val last = stillConnectedBadgeShape(2, 3)
        assertNotNull(first)
        assertNotNull(middle)
        assertNotNull(last)
        assertTrue(first != middle)
        assertTrue(middle != last)
    }

    @Test
    fun metadataAndPlayerBadgePrefsDefaultEnabled() {
        val meta = MetadataBadgePrefs()
        assertTrue(meta.showRatings && meta.showCertifications && meta.showEpisodeCounts && meta.showGenres)
        assertTrue(meta.showStatus && meta.showFormat && meta.showYear)

        val player = PlayerInfoBadgePrefs()
        assertTrue(player.showQuality && player.showCodec && player.showAudio && player.showEngine && player.showProvider)
    }
}
