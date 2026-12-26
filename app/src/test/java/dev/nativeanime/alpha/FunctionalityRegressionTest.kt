package dev.nativeanime.alpha

import androidx.media3.common.PlaybackException
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FunctionalityRegressionTest {

    @Test
    fun playerTransportValidationAndSanitizationWorkAcrossEdgeCases() {
        assertEquals(1f, sanitizePlaybackSpeed(Float.NaN))
        assertEquals(1f, sanitizePlaybackSpeed(Float.POSITIVE_INFINITY))
        assertEquals(1f, sanitizePlaybackSpeed(0f))
        assertEquals(1f, sanitizePlaybackSpeed(-1.5f))
        assertEquals(MIN_PLAYBACK_SPEED, sanitizePlaybackSpeed(0.1f))
        assertEquals(MAX_PLAYBACK_SPEED, sanitizePlaybackSpeed(10f))
        assertEquals(1.25f, sanitizePlaybackSpeed(1.25f))

        assertEquals("1×", formatPlaybackSpeed(Float.NaN))
        assertEquals("4×", formatPlaybackSpeed(10f))
        assertEquals("1.1×", formatPlaybackSpeed(1.10f))
        assertEquals("0.25×", formatPlaybackSpeed(0.25f))

        assertEquals(0L, clampSeekPosition(-500L, 120_000L))
        assertEquals(45_000L, clampSeekPosition(45_000L, 120_000L))
        assertEquals(120_000L, clampSeekPosition(200_000L, 120_000L))
        assertEquals(15_000L, clampSeekPosition(15_000L, 0L))
        assertEquals(0L, clampSeekPosition(-10L, 0L))

        assertEquals(0L, computeResumePosition(90_000L, 120_000L, completed = true))
        assertEquals(90_000L, computeResumePosition(90_000L, 120_000L, completed = false))
        assertEquals(120_000L, computeResumePosition(150_000L, 120_000L, completed = false))

        assertTrue(isValidStreamUri("https://cdn.example.com/master.m3u8"))
        assertTrue(isValidStreamUri("asset:///playback/episode-1.mp4"))
        assertTrue(isValidStreamUri("file:///data/local/tmp/sample.mp4"))
        assertTrue(isValidStreamUri("content://media/external/video/1"))
        assertFalse(isValidStreamUri("http://insecure.example.com/video.mp4"))
        assertFalse(isValidStreamUri("https:///missing-host.mp4"))
        assertFalse(isValidStreamUri("https://token@cdn.example.com/video.mp4"))
        assertFalse(isValidStreamUri("javascript:alert(1)"))
        assertFalse(isValidStreamUri("   "))
        assertFalse(isValidStreamUri(null))

        val snapshot = PlayerPlaybackSnapshot(
            tracks = listOf(
                PlayerTrackOption("a1", PlayerTrackKind.Audio, "Japanese", "ja", selected = true),
                PlayerTrackOption("t1", PlayerTrackKind.Text, "English", "en", selected = true),
            ),
        )
        assertEquals(1, snapshot.audioTracks.size)
        assertEquals(1, snapshot.textTracks.size)
    }

    @Test
    fun mpvBridgeAndPolicyStayDisabledWithoutVerifiedNativeSymbols() {
        assertFalse(MpvEngineBridge.probe())
        assertFalse(MpvEngineBridge.isAvailable)
        assertFalse(MpvEngineBridge.isPlayable)
        assertFalse(MpvEngineBridge.isUserSelectable)

        assertFalse(
            MpvFallbackPolicy.shouldOfferFallbackForTarget(
                currentEngine = PlayerEngineKind.Media3,
                alreadyAttempted = false,
                errorCode = PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
                scheme = "https",
                host = "cdn.example.com",
                path = "/stream.m3u8",
                bridgeAvailable = false,
            ),
        )
    }

    @Test
    fun mpvPolicyEnforcesSingleFallbackEligibleTransportAndDecoderErrorsOnly() {
        assertTrue(
            MpvFallbackPolicy.shouldOfferFallbackForTarget(
                currentEngine = PlayerEngineKind.Media3,
                alreadyAttempted = false,
                errorCode = PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
                scheme = "https",
                host = "cdn.example.com",
                path = "/ep1.mkv",
                bridgeAvailable = true,
            ),
        )
        assertTrue(
            MpvFallbackPolicy.shouldOfferFallbackForTarget(
                currentEngine = PlayerEngineKind.Media3,
                alreadyAttempted = false,
                errorCode = PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
                scheme = "asset",
                host = null,
                path = "/playback/episode-1.mp4",
                bridgeAvailable = true,
            ),
        )
        // Rejects second fallback attempt or when already on LibMpv.
        assertFalse(
            MpvFallbackPolicy.shouldOfferFallbackForTarget(
                currentEngine = PlayerEngineKind.Media3,
                alreadyAttempted = true,
                errorCode = PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
                scheme = "https",
                host = "cdn.example.com",
                path = "/ep1.mkv",
                bridgeAvailable = true,
            ),
        )
        assertFalse(
            MpvFallbackPolicy.shouldOfferFallbackForTarget(
                currentEngine = PlayerEngineKind.LibMpv,
                alreadyAttempted = false,
                errorCode = PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
                scheme = "https",
                host = "cdn.example.com",
                path = "/ep1.mkv",
                bridgeAvailable = true,
            ),
        )
        // Rejects network, HTTP auth, and DRM failures.
        for (nonFallbackCode in listOf(
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
            PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
            PlaybackException.ERROR_CODE_DRM_SCHEME_UNSUPPORTED,
        )) {
            assertFalse(
                MpvFallbackPolicy.shouldOfferFallbackForTarget(
                    currentEngine = PlayerEngineKind.Media3,
                    alreadyAttempted = false,
                    errorCode = nonFallbackCode,
                    scheme = "https",
                    host = "cdn.example.com",
                    path = "/ep1.mkv",
                    bridgeAvailable = true,
                ),
            )
        }
        // Rejects cleartext, blank host, and embedded credential URIs.
        assertFalse(MpvEngineBridge.isEligibleTarget("http", "cdn.example.com", "/ep1.mp4"))
        assertFalse(MpvEngineBridge.isEligibleTarget("https", "", "/ep1.mp4"))
        assertFalse(MpvEngineBridge.isEligibleTarget("https", "cdn.example.com", "/ep1.mp4", userInfo = "secret"))
        assertFalse(MpvEngineBridge.isEligibleTarget("rtmp", "cdn.example.com", "/live"))
    }

    @Test
    fun continueWatchingFiltersFixturesUnplayableIdsCompletedAndDeduplicatesByAnime() {
        val rows = listOf(
            EpisodeProgress("fixture-1", animeId = 101L, title = "Synthetic 1", positionMs = 15_000L, durationMs = 60_000L, completed = false, updatedAtMs = 9_000L),
            EpisodeProgress("al-999-ep-1", animeId = null, title = "Orphan", positionMs = 20_000L, durationMs = 60_000L, completed = false, updatedAtMs = 8_500L),
            EpisodeProgress("al-0-ep-1", animeId = 0L, title = "Zero ID", positionMs = 20_000L, durationMs = 60_000L, completed = false, updatedAtMs = 8_400L),
            EpisodeProgress("   ", animeId = 102L, title = "Blank key", positionMs = 20_000L, durationMs = 60_000L, completed = false, updatedAtMs = 8_300L),
            EpisodeProgress("al-100-ep-1", animeId = 100L, title = "Ep 1", positionMs = 45_000L, durationMs = 120_000L, completed = false, updatedAtMs = 5_000L),
            // Same timestamp tie on anime 100 -> deterministic tie-breaker picks ep-2 over ep-1.
            EpisodeProgress("al-100-ep-2", animeId = 100L, title = "Ep 2", positionMs = 30_000L, durationMs = 120_000L, completed = false, updatedAtMs = 5_000L),
            EpisodeProgress("al-100-ep-3", animeId = 100L, title = "Ep 3", positionMs = 0L, durationMs = 120_000L, completed = true, updatedAtMs = 6_000L),
            EpisodeProgress("al-200-ep-4", animeId = 200L, title = "Ep 4", positionMs = 90_000L, durationMs = 120_000L, completed = false, updatedAtMs = 7_000L),
            EpisodeProgress("al-300-ep-1", animeId = 300L, title = "Zero pos", positionMs = 0L, durationMs = 120_000L, completed = false, updatedAtMs = 7_500L),
        )

        val cw = StillProgressPolicy.selectContinueWatching(rows, limit = 12)
        assertEquals(listOf("al-200-ep-4", "al-100-ep-2"), cw.map { it.episodeKey })

        val anime100Map = StillProgressPolicy.filterProgressForAnime(rows + EpisodeProgress("fixture-2", 100L, "F2", 10_000L, 60_000L, false, 9999L), 100L)
        assertEquals(setOf("al-100-ep-1", "al-100-ep-2", "al-100-ep-3"), anime100Map.keys)
        assertEquals("al-100-ep-2", StillProgressPolicy.selectLatestEpisodeForAnime(rows, 100L)?.episodeKey)
        assertNull(StillProgressPolicy.selectLatestEpisodeForAnime(rows, -1L))
        assertTrue(StillProgressPolicy.filterProgressForAnime(rows, 0L).isEmpty())
    }

    @Test
    fun legacyMigrationHelperParsesValidPositivePositionsAndSkipsFixtures() {
        val legacyEntries = mapOf(
            StillProgressPolicy.LEGACY_MIGRATED_KEY to true,
            "fixture-1" to 42_000L,
            "" to 10_000L,
            "al-55-ep-1" to 0L,
            "al-55-ep-2" to -100L,
            "al-55-ep-3" to "not-a-number",
            "al-55-ep-4" to 125_000,
            "al-77-ep-1" to 33_500L,
        )
        val migrated = StillProgressPolicy.parseLegacyProgress(legacyEntries, nowMs = 1_700_000_000_000L)
        assertEquals(2, migrated.size)
        val byKey = migrated.associateBy { it.episodeKey }
        assertEquals(125_000L, byKey["al-55-ep-4"]?.positionMs)
        assertEquals(33_500L, byKey["al-77-ep-1"]?.positionMs)
        assertEquals(1_700_000_000_000L, byKey["al-77-ep-1"]?.updatedAtMs)
        assertFalse(byKey.getValue("al-55-ep-4").completed)
    }

    @Test
    fun artworkMappingsEnforce500RowCapDeduplicationAndConcurrentDeterminism() {
        val mappings = (1..550).map { idx ->
            StoredArtworkMapping(
                anilistId = idx.toLong(),
                rulesVersion = 2,
                mediaKind = "tv",
                externalId = "tmdb-$idx",
                seasonNumber = 1,
                validatedAtMs = idx.toLong() * 1000L,
            )
        } + StoredArtworkMapping(
            anilistId = 550L,
            rulesVersion = 2,
            mediaKind = "tv",
            externalId = "tmdb-550-updated",
            seasonNumber = 1,
            validatedAtMs = 999_999L,
        ) + StoredArtworkMapping(
            anilistId = -5L,
            rulesVersion = 2,
            mediaKind = "tv",
            externalId = "invalid",
            seasonNumber = null,
            validatedAtMs = 999_999L,
        )

        val retained = StillProgressPolicy.retainBoundedArtworkMappings(mappings)
        assertEquals(StillProgressPolicy.MAX_ARTWORK_MAPPINGS, retained.size)
        assertEquals("tmdb-550-updated", retained.first().externalId)
        assertEquals(51L, retained.last().anilistId)

        val pool = Executors.newFixedThreadPool(4)
        try {
            val tasks = (1..16).map {
                Callable {
                    assertFalse(MpvEngineBridge.isAvailable)
                    assertEquals(StillProgressPolicy.MAX_ARTWORK_MAPPINGS, StillProgressPolicy.retainBoundedArtworkMappings(mappings).size)
                    true
                }
            }
            for (future in pool.invokeAll(tasks)) {
                assertTrue(future.get())
            }
        } finally {
            pool.shutdownNow()
        }

        assertTrue(ArtworkCredential.isValidScope("a1b2c3d4-e5f6-7890-abcd-ef1234567890"))
        assertTrue(ArtworkCredential.isValidScope("legacy"))
        assertFalse(ArtworkCredential.isValidScope(""))
        assertFalse(ArtworkCredential.isValidScope("../escape"))
        assertFalse(ArtworkCredential.isValidScope("x".repeat(65)))
        assertNotNull(StillProgressPolicy)
    }

    @Test
    fun playbackErrorClassificationAndPermanentHttpRetryPolicyAreHonest() {
        for (code in listOf(401, 403, 404, 410)) {
            assertTrue("Expected $code to be permanent", PlaybackErrorPolicy.isPermanentHttpStatus(code))
        }
        for (code in listOf(408, 429, 500, 502, 503, 504)) {
            assertFalse("Expected $code to allow bounded retry", PlaybackErrorPolicy.isPermanentHttpStatus(code))
        }

        assertEquals(
            "Playback authorization failed.",
            PlaybackErrorPolicy.classifyErrorMessage(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, httpStatus = 403),
        )
        assertEquals(
            "This stream is no longer available.",
            PlaybackErrorPolicy.classifyErrorMessage(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, httpStatus = 404),
        )
        assertEquals(
            "Too many requests. Please try again shortly.",
            PlaybackErrorPolicy.classifyErrorMessage(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, httpStatus = 429),
        )
        assertEquals(
            "Connection interrupted. Retry playback.",
            PlaybackErrorPolicy.classifyErrorMessage(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED),
        )
        assertEquals(
            "This video cannot be played on this device.",
            PlaybackErrorPolicy.classifyErrorMessage(PlaybackException.ERROR_CODE_DECODER_INIT_FAILED, fallbackAvailable = false),
        )
        assertEquals(
            "Protected media is not supported.",
            PlaybackErrorPolicy.classifyErrorMessage(PlaybackException.ERROR_CODE_DRM_LICENSE_ACQUISITION_FAILED),
        )
    }
}
