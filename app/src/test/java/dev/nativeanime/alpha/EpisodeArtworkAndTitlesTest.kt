package dev.nativeanime.alpha

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EpisodeArtworkAndTitlesTest {

    @Test
    fun episodeArtworkFollowsStrictPriorityAndNeverTreatsSeriesPosterAsEpisodeArt() {
        val aniZip = "https://cdn.anizip.example/ep5.jpg"
        val provider = "https://cdn.provider.example/ep5.jpg"
        val tmdb = "https://image.tmdb.org/t/p/w300/ep5.jpg"
        val backdrop = "https://cdn.anilist.example/banner.jpg"
        val poster = "https://cdn.anilist.example/cover.jpg"

        val p1 = EpisodeDisplayResolver.resolveEpisodeArtwork(aniZip, provider, tmdb, backdrop, poster)
        assertEquals(EpisodeArtworkSource.AniZip, p1.source)
        assertTrue(p1.isEpisodeSpecific)
        assertEquals(aniZip, p1.url)

        val p2 = EpisodeDisplayResolver.resolveEpisodeArtwork(null, provider, tmdb, backdrop, poster)
        assertEquals(EpisodeArtworkSource.ProviderCatalog, p2.source)
        assertTrue(p2.isEpisodeSpecific)

        // If a provider accidentally returns the series poster as an episode thumbnail, skip it.
        val p2RejectedPoster = EpisodeDisplayResolver.resolveEpisodeArtwork(poster, poster, tmdb, backdrop, poster)
        assertEquals(EpisodeArtworkSource.TmdbEpisode, p2RejectedPoster.source)
        assertTrue(p2RejectedPoster.isEpisodeSpecific)

        val p3 = EpisodeDisplayResolver.resolveEpisodeArtwork(null, null, null, backdrop, poster)
        assertEquals(EpisodeArtworkSource.Backdrop, p3.source)
        assertFalse(p3.isEpisodeSpecific)
        assertTrue(p3.isLandscapeFallback)

        val p4 = EpisodeDisplayResolver.resolveEpisodeArtwork(null, null, null, null, poster)
        assertEquals(EpisodeArtworkSource.Poster, p4.source)
        assertFalse(p4.isEpisodeSpecific)
        assertFalse(p4.isLandscapeFallback)

        val p5 = EpisodeDisplayResolver.resolveEpisodeArtwork(null, null, null, null, null)
        assertEquals(EpisodeArtworkSource.None, p5.source)
        assertNull(p5.url)
    }

    @Test
    fun continueWatchingTextHierarchyMatchesExactSpecification() {
        val parsed = EpisodeDisplayResolver.parseEpisodeKey("al-12345-ep-5", 12345L)
        assertEquals(5, parsed.episodeNumber)
        assertFalse(parsed.isSpecial)

        val meta = AniZipEpisodeMeta(
            number = 5,
            absoluteEpisodeNumber = 5,
            title = "The Singing Crystal",
            image = "https://cdn.anizip.example/ep5.jpg",
            overview = null,
            runtimeMinutes = 24,
        )
        val labels = EpisodeDisplayResolver.resolveContinueWatchingLabels(
            savedTitle = "Episode 5",
            parsed = parsed,
            animeTitle = "Reborn as a Space Mercenary",
            aniZipMeta = meta,
            providerEpisodeTitle = "Full",
            positionMs = 4 * 60_000L,
            durationMs = 24 * 60_000L,
            isMovie = false,
        )
        assertEquals("The Singing Crystal", labels.primaryTitle)
        assertEquals("Reborn as a Space Mercenary", labels.secondaryTitle)
        assertEquals("E5 · 20 min left", labels.supportingMeta)
        assertEquals("EP 5", labels.badgeLabel)
    }

    @Test
    fun missingMetadataFallsBackToEpisodeNumberAndNeverRawKey() {
        val parsed = EpisodeDisplayResolver.parseEpisodeKey("al-77-ep-5-prov-xyz", 77L)
        assertEquals(5, parsed.episodeNumber)
        assertFalse(parsed.isSpecial)
        assertEquals("prov-xyz", parsed.providerEpisodeId)

        val labels = EpisodeDisplayResolver.resolveContinueWatchingLabels(
            savedTitle = "al-77-ep-5-prov-xyz",
            parsed = parsed,
            animeTitle = "Reborn as a Space Mercenary",
            aniZipMeta = null,
            providerEpisodeTitle = null,
            positionMs = 5 * 60_000L,
            durationMs = 25 * 60_000L,
            isMovie = false,
        )
        assertEquals("Episode 5", labels.primaryTitle)
        assertEquals("Reborn as a Space Mercenary", labels.secondaryTitle)
        assertEquals("E5 · 20 min left", labels.supportingMeta)
    }

    @Test
    fun moviesDisplayMovieTitleInsteadOfGenericFullLabels() {
        val parsed = EpisodeDisplayResolver.parseEpisodeKey("al-999-ep-1", 999L)
        val cw = EpisodeDisplayResolver.resolveContinueWatchingLabels(
            savedTitle = "Full",
            parsed = parsed,
            animeTitle = "Suzume",
            aniZipMeta = AniZipEpisodeMeta(1, 1, "Full Feature", null, null, 122),
            providerEpisodeTitle = "Full Movie",
            positionMs = 80 * 60_000L,
            durationMs = 122 * 60_000L,
            isMovie = true,
        )
        assertEquals("Suzume", cw.primaryTitle)
        assertEquals("Movie", cw.secondaryTitle)
        assertEquals("42 min left", cw.supportingMeta)
        assertEquals("MOVIE", cw.badgeLabel)

        val header = EpisodeDisplayResolver.resolvePlayerHeaderLabels(
            animeTitle = "Suzume",
            episodeNumber = 1,
            episodeTitle = "Full",
            totalEpisodes = 1,
            isMovie = true,
        )
        assertEquals("Suzume", header.primaryTitle)
        assertEquals("Movie", header.secondaryTitle)
    }

    @Test
    fun specialsAndSeasonsNeverBorrowRegularEpisodeMetadata() {
        assertFalse(AniZipClient.shouldIncludeEpisode(epNum = 2, seasonNum = 0))
        assertTrue(AniZipClient.shouldIncludeEpisode(epNum = 1, seasonNum = 2))

        val parsedMap = AniZipMapping(
            anilistId = 123L,
            malId = 500,
            tvdbId = 600,
            tmdbId = 700,
            episodes = mapOf(
                1 to AniZipEpisodeMeta(
                    number = 1,
                    absoluteEpisodeNumber = 13,
                    title = "New Horizon",
                    image = "https://cdn.anizip.example/s2e1.jpg",
                    overview = null,
                    runtimeMinutes = 24,
                ),
            ),
            specials = mapOf(
                "S1" to AniZipEpisodeMeta(
                    number = 1,
                    absoluteEpisodeNumber = null,
                    title = "Beach Special",
                    image = "https://cdn.anizip.example/sp1.jpg",
                    overview = null,
                    runtimeMinutes = 22,
                ),
            ),
        )

        val specialKey = EpisodeDisplayResolver.parseEpisodeKey("al-123-ep-0-S1", 123L)
        assertTrue(specialKey.isSpecial)
        assertNull(specialKey.episodeNumber)
        assertEquals("S1", specialKey.specialCode)

        val specialMeta = EpisodeDisplayResolver.findAniZipMeta(parsedMap, specialKey)
        assertEquals("Beach Special", specialMeta?.title)
        assertEquals("https://cdn.anizip.example/sp1.jpg", specialMeta?.image)

        val unmappedOva = EpisodeDisplayResolver.parseEpisodeKey("al-123-ep-1-ova1", 123L)
        assertTrue(unmappedOva.isSpecial)
        assertNull(EpisodeDisplayResolver.findAniZipMeta(parsedMap, unmappedOva))

        val s2Ep1 = EpisodeDisplayResolver.parseEpisodeKey("al-123-ep-1", 123L)
        assertFalse(s2Ep1.isSpecial)
        assertEquals("New Horizon", EpisodeDisplayResolver.findAniZipMeta(parsedMap, s2Ep1)?.title)
    }

    @Test
    fun playerHeadersUseReadableAnimeAndEpisodeTitles() {
        val headers = EpisodeDisplayResolver.resolvePlayerHeaderLabels(
            animeTitle = "Reborn as a Space Mercenary",
            episodeNumber = 5,
            episodeTitle = "The Singing Crystal",
            totalEpisodes = 12,
            isMovie = false,
        )
        assertEquals("Reborn as a Space Mercenary", headers.primaryTitle)
        assertEquals("Episode 5 · The Singing Crystal", headers.secondaryTitle)

        val fallback = EpisodeDisplayResolver.resolvePlayerHeaderLabels(
            animeTitle = "Reborn as a Space Mercenary",
            episodeNumber = 5,
            episodeTitle = "Episode 5",
            totalEpisodes = 12,
            isMovie = false,
        )
        assertEquals("Reborn as a Space Mercenary", fallback.primaryTitle)
        assertEquals("Episode 5 of 12", fallback.secondaryTitle)
    }

    @Test
    fun remainingTimeFormatsCleanlyAcrossRanges() {
        assertEquals("20 min left", EpisodeDisplayResolver.formatRemainingTime(4 * 60_000L, 24 * 60_000L))
        assertEquals("20 min left", EpisodeDisplayResolver.formatRemainingTime(4 * 60_000L + 15_000L, 24 * 60_000L))
        assertEquals("< 1 min left", EpisodeDisplayResolver.formatRemainingTime(23 * 60_000L + 30_000L, 24 * 60_000L))
        assertEquals("1 hr 12 min left", EpisodeDisplayResolver.formatRemainingTime(0L, 72 * 60_000L))
        assertEquals("From 4:00", EpisodeDisplayResolver.formatRemainingTime(4 * 60_000L, 0L))
    }

    @Test
    fun titleLogoValidatorRejectsPostersCoversBackdropsAndJpegs() {
        val poster = "https://s4.anilist.co/file/anilistcdn/media/anime/cover/large/bx123.png"
        val backdrop = "https://image.tmdb.org/t/p/w780/backdrop.png"
        val validPng = "https://image.tmdb.org/t/p/w500/clearlogo.png"
        val validSvg = "https://art.anizip.example/logo.svg"
        val validWebp = "https://art.anizip.example/logo.webp?v=2"
        val jpegLogo = "https://image.tmdb.org/t/p/w500/logo.jpg"

        assertTrue(isLikelyTitleLogoUrl(validPng, listOf(poster, backdrop)))
        assertTrue(isLikelyTitleLogoUrl(validSvg, listOf(poster, backdrop)))
        assertTrue(isLikelyTitleLogoUrl(validWebp, listOf(poster, backdrop)))

        assertFalse(isLikelyTitleLogoUrl(poster))
        assertFalse(isLikelyTitleLogoUrl(backdrop, listOf(backdrop)))
        assertFalse(isLikelyTitleLogoUrl("https://cdn.example.com/poster/show.png"))
        assertFalse(isLikelyTitleLogoUrl("https://cdn.example.com/banner/show.webp"))
        assertFalse(isLikelyTitleLogoUrl(jpegLogo))
        assertFalse(isLikelyTitleLogoUrl("http://art.anizip.example/logo.png"))
        assertFalse(isLikelyTitleLogoUrl(null))
    }
}
