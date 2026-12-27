package dev.nativeanime.alpha

import androidx.media3.common.PlaybackException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import uniffi.native_anime_core.Airing
import uniffi.native_anime_core.AnikotoEpisodeInfo
import uniffi.native_anime_core.AnikotoSeriesEpisodes
import uniffi.native_anime_core.AnikotoSeriesMatch
import uniffi.native_anime_core.CatalogException
import uniffi.native_anime_core.Details
import uniffi.native_anime_core.ReleaseDate
import uniffi.native_anime_core.Titles

class PlaybackAndProviderTest {

    @Test
    fun mpvReportsHttpRejectionSeparatelyFromDecoding() {
        assertEquals(PlayerErrorKind.Unauthorized, MpvErrorPolicy.classify("ffmpeg: HTTP error 403 Forbidden"))
        assertEquals(PlayerErrorKind.Expired, MpvErrorPolicy.classify("ffmpeg: Server returned 410 Gone"))
        assertEquals(PlayerErrorKind.Network, MpvErrorPolicy.classify("ffmpeg: HTTP/1.1 503 Service Unavailable"))
        assertEquals(PlayerErrorKind.Unknown, MpvErrorPolicy.classify("loading failed"))
        assertEquals(PlayerErrorKind.DecoderInit, MpvErrorPolicy.classify("mediacodec: decoder initialization failed"))
    }

    @Test
    fun media3DistinguishesMalformedManifestAndDrm() {
        assertEquals(PlayerErrorKind.UnsupportedFormat, PlaybackErrorPolicy.classifyErrorKind(
            PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED,
        ))
        assertEquals(PlayerErrorKind.ProtectedMedia, PlaybackErrorPolicy.classifyErrorKind(
            PlaybackException.ERROR_CODE_DRM_LICENSE_ACQUISITION_FAILED,
        ))
    }


    private fun sampleDetails(
        id: UInt = 191656u,
        format: String? = "TV",
        status: String? = "RELEASING",
        episodes: UInt? = null,
        duration: UInt? = 24u,
        nextAiringEpisode: Airing? = null,
    ): Details = Details(
        id = id,
        title = Titles(
            english = "Still Sample",
            romaji = "Still Sample Romaji",
            native = "テスト",
        ),
        synonyms = listOf("Sample Alt"),
        description = "Test synopsis",
        format = format,
        status = status,
        duration = duration,
        season = null,
        seasonYear = 2026u,
        genres = listOf("Drama"),
        studios = listOf("Studio Test"),
        episodes = episodes,
        averageScore = 84u,
        startDate = ReleaseDate(year = 2026u, month = 4u, day = 1u),
        coverImage = null,
        bannerImage = null,
        trailer = null,
        nextAiringEpisode = nextAiringEpisode,
        related = emptyList(),
        hasPrequel = false,
    )

    private class FakeGateway(
        private val match: AnikotoSeriesMatch? = null,
        private val episodes: List<AnikotoEpisodeInfo> = emptyList(),
        private val lookupError: CatalogException? = null,
        private val loadError: CatalogException? = null,
    ) : ProviderCatalog.Gateway {
        var lookupCalls = 0
        var loadCalls = 0

        override suspend fun lookupSeries(
            anilistId: UInt,
            titleHints: List<String>,
            seasonYear: UShort?,
            format: String?,
        ): AnikotoSeriesMatch? {
            lookupCalls++
            lookupError?.let { throw it }
            return match
        }

        override suspend fun loadEpisodes(seriesId: UInt): AnikotoSeriesEpisodes {
            loadCalls++
            loadError?.let { throw it }
            return AnikotoSeriesEpisodes(
                series = match ?: error("missing match"),
                episodes = episodes,
            )
        }
    }

    @Test
    fun decouplesWatchAvailabilityFromNullEpisodesAndPopulatesEmbedOnlyEpisodesHonestly() = runBlocking {
        val anime = sampleDetails(
            format = "TV",
            status = "RELEASING",
            episodes = null,
            nextAiringEpisode = Airing(airingAt = 1_800_000_000L, episode = 4u),
        )
        val match = AnikotoSeriesMatch(
            seriesId = 9039u,
            anilistId = 191656u,
            title = "Still Sample",
            slug = "still-sample",
            subCount = 3u,
            dubCount = 1u,
            totalEpisodes = null,
            status = "Currently Airing",
            isMovieOrSingle = false,
        )
        val gateway = FakeGateway(
            match = match,
            episodes = listOf(
                AnikotoEpisodeInfo(
                    id = 101u,
                    number = 1u,
                    title = "Arrival",
                    jpTitle = "第一話",
                    hasSub = true,
                    hasDub = true,
                    updatedAt = "2026-10-03 18:55:03",
                    hasNativeSource = false,
                    hasEmbedOnly = true,
                ),
                AnikotoEpisodeInfo(
                    id = 102u,
                    number = 2u,
                    title = "Departure",
                    jpTitle = null,
                    hasSub = true,
                    hasDub = false,
                    updatedAt = "2026-10-10 17:01:59",
                    hasNativeSource = false,
                    hasEmbedOnly = true,
                ),
            ),
        )

        val availability = ProviderCatalog.loadAnimeAvailability(anime, gateway)
        assertEquals(1, gateway.lookupCalls)
        assertEquals(1, gateway.loadCalls)
        assertEquals(PlaybackAvailabilityStatus.EmbedOnlyBlocked, availability.status)
        assertEquals(ProviderCatalog.EMBED_ONLY_MESSAGE, availability.statusMessage)
        assertTrue(availability.anikotoMatched)
        assertEquals(2, availability.episodes.size)
        assertEquals("al-191656-ep-1", availability.episodes[0].key)
        assertEquals("Arrival", availability.episodes[0].title)
        assertEquals("第一話", availability.episodes[0].jpTitle)
        assertEquals("2026-10-03", availability.episodes[0].releaseLabel)
        assertTrue(availability.episodes[0].hasSub)
        assertTrue(availability.episodes[0].hasDub)
        assertFalse(availability.episodes[0].isPlayableNatively)
        assertTrue(ProviderCatalog.selectPlayableItems(availability).isEmpty())
    }

    @Test
    fun notYetReleasedAnimeReturnsNotYetAiredWithoutCallingProvider() = runBlocking {
        val gateway = FakeGateway()
        val upcoming = sampleDetails(status = "NOT_YET_RELEASED", episodes = null)

        val availability = ProviderCatalog.loadAnimeAvailability(upcoming, gateway)
        assertEquals(0, gateway.lookupCalls)
        assertEquals(PlaybackAvailabilityStatus.NotYetAired, availability.status)
        assertTrue(availability.episodes.isEmpty())
    }

    @Test
    fun moviesOvasAndDirectNativeStreamsMapToPlayableItemsCleanly() = runBlocking {
        val movie = sampleDetails(
            id = 555u,
            format = "MOVIE",
            status = "FINISHED",
            episodes = 1u,
            duration = 110u,
        )
        val match = AnikotoSeriesMatch(
            seriesId = 4401u,
            anilistId = 555u,
            title = "Still Movie",
            slug = "still-movie",
            subCount = 1u,
            dubCount = 1u,
            totalEpisodes = 1u,
            status = "Finished Airing",
            isMovieOrSingle = true,
        )
        val gateway = FakeGateway(
            match = match,
            episodes = listOf(
                AnikotoEpisodeInfo(
                    id = 801u,
                    number = 1u,
                    title = "Feature Film",
                    jpTitle = "劇場版",
                    hasSub = true,
                    hasDub = true,
                    updatedAt = "2026-05-01 00:00:00",
                    hasNativeSource = true,
                    hasEmbedOnly = false,
                ),
                AnikotoEpisodeInfo(
                    id = 802u,
                    number = 2u,
                    title = "Blocked Insecure",
                    jpTitle = null,
                    hasSub = true,
                    hasDub = false,
                    updatedAt = null,
                    hasNativeSource = false,
                    hasEmbedOnly = false,
                ),
            ),
        )

        val availability = ProviderCatalog.loadAnimeAvailability(movie, gateway)
        assertEquals(PlaybackAvailabilityStatus.Available, availability.status)
        assertTrue(availability.isMovieOrSingle)
        assertEquals(2, availability.episodes.size)
        val playable = ProviderCatalog.selectPlayableItems(availability)
        assertEquals(1, playable.size)
        assertEquals(110L * 60_000L, playable[0].durationMs)
    }

    @Test
    fun requestedEpisodeMustMatchUniqueKey() {
        val keys = listOf("al-5-ep-1", "al-5-ep-4-32", "al-5-ep-4-33")
        assertEquals(0, ProviderCatalog.episodeIndex(keys, null))
        assertEquals(2, ProviderCatalog.episodeIndex(keys, "al-5-ep-4-33"))
        assertEquals(null, ProviderCatalog.episodeIndex(keys, "al-5-ep-4"))
        assertEquals(null, ProviderCatalog.episodeIndex(keys + keys[0], keys[0]))
    }

    @Test
    fun choosesProviderVariantFromConfiguredAudioLanguage() {
        assertEquals("dub", ProviderCatalog.audioVariant("en"))
        assertEquals("sub", ProviderCatalog.audioVariant("ja"))
        assertEquals("", ProviderCatalog.audioVariant(null))
    }

    @Test
    fun rateLimitAndOfflineErrorsMapToRetryableError() = runBlocking {
        val rateLimited = ProviderCatalog.loadAnimeAvailability(
            sampleDetails(),
            FakeGateway(lookupError = CatalogException.RateLimited()),
        )
        assertEquals(PlaybackAvailabilityStatus.RetryableError, rateLimited.status)

        val offline = ProviderCatalog.loadAnimeAvailability(
            sampleDetails(),
            FakeGateway(lookupError = CatalogException.Offline()),
        )
        assertEquals(PlaybackAvailabilityStatus.RetryableError, offline.status)
    }

    @Test
    fun engineSelectorErrorClassificationAndSnapshotContractsWorkDeterministically() {
        assertEquals(
            PlayerEngineKind.Media3,
            PlaybackEngineSelector.resolveInitialEngine(PlayerEnginePreference.Auto, mpvAvailable = true),
        )
        assertEquals(
            PlayerEngineKind.LibMpv,
            PlaybackEngineSelector.resolveInitialEngine(PlayerEnginePreference.LibMpv, mpvAvailable = true),
        )
        assertEquals(
            PlayerEngineKind.Media3,
            PlaybackEngineSelector.resolveInitialEngine(PlayerEnginePreference.LibMpv, mpvAvailable = false),
        )

        assertEquals(
            PlayerErrorKind.Unauthorized,
            PlaybackErrorPolicy.classifyErrorKind(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, httpStatus = 403),
        )
        assertEquals(
            PlayerErrorKind.Expired,
            PlaybackErrorPolicy.classifyErrorKind(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, httpStatus = 410),
        )
        assertEquals(
            PlayerErrorKind.Network,
            PlaybackErrorPolicy.classifyErrorKind(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT),
        )
        assertEquals(
            PlayerErrorKind.DecoderInit,
            PlaybackErrorPolicy.classifyErrorKind(PlaybackException.ERROR_CODE_DECODER_INIT_FAILED),
        )
        assertEquals(
            PlayerErrorKind.UnsupportedFormat,
            PlaybackErrorPolicy.classifyErrorKind(PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED),
        )

        val snapshot = PlayerPlaybackSnapshot(
            qualityOptions = listOf(
                PlayerQualityOption("v1", "1080p", heightPx = 1080, bitrateBps = 4_000_000, selected = true),
                PlayerQualityOption("v2", "720p", heightPx = 720, bitrateBps = 2_000_000, selected = false),
            ),
            activeQualityLabel = "1080p",
            errorKind = PlayerErrorKind.None,
            loadingStage = "Buffering",
            isFallbackEligible = true,
        )
        assertEquals(2, snapshot.qualityOptions.size)
        assertEquals("1080p", snapshot.activeQualityLabel)
        assertEquals("Buffering", snapshot.loadingStage)
        assertTrue(snapshot.isFallbackEligible)
    }
}
