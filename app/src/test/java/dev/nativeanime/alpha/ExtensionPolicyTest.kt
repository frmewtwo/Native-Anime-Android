package dev.nativeanime.alpha

import androidx.media3.common.MimeTypes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import uniffi.native_anime_core.AudioVariant
import uniffi.native_anime_core.ExtensionException
import uniffi.native_anime_core.ExtensionHeader
import uniffi.native_anime_core.PlaybackSource
import uniffi.native_anime_core.StreamTransport

class ExtensionPolicyTest {

    @Test
    fun mapsAudioPreferencesStrictly() {
        assertEquals(AudioVariant.SUB, ExtensionSourcePolicy.audioVariantForPreference("sub"))
        assertEquals(AudioVariant.SUB, ExtensionSourcePolicy.audioVariantForPreference("ja"))
        assertEquals(AudioVariant.DUB, ExtensionSourcePolicy.audioVariantForPreference("dub"))
        assertEquals(AudioVariant.DUB, ExtensionSourcePolicy.audioVariantForPreference("en"))
        assertEquals(AudioVariant.UNKNOWN, ExtensionSourcePolicy.audioVariantForPreference(""))
        assertEquals(AudioVariant.UNKNOWN, ExtensionSourcePolicy.audioVariantForPreference(null))
    }

    @Test
    fun mapsNativeTransportsAndMimeTypes() {
        assertEquals(MimeTypes.APPLICATION_M3U8, ExtensionSourcePolicy.mimeTypeForTransport(StreamTransport.HLS))
        assertEquals(MimeTypes.APPLICATION_MPD, ExtensionSourcePolicy.mimeTypeForTransport(StreamTransport.DASH))
        assertEquals(MimeTypes.VIDEO_MP4, ExtensionSourcePolicy.mimeTypeForTransport(StreamTransport.MP4))
        assertEquals("HLS", ExtensionSourcePolicy.transportLabel(StreamTransport.HLS))
        assertEquals("DASH", ExtensionSourcePolicy.transportLabel(StreamTransport.DASH))
        assertEquals("MP4", ExtensionSourcePolicy.transportLabel(StreamTransport.MP4))
    }

    @Test
    fun rejectsEmbedAndNonHttpsPlaybackSources() {
        val embed = PlaybackSource(
            providerId = "demo",
            providerName = "Demo",
            url = "https://site.example/embed/1234",
            transport = StreamTransport.HLS,
            audio = AudioVariant.SUB,
            serverId = "s1",
            serverName = "Embed",
            quality = null,
            headers = emptyList(),
            subtitles = emptyList(),
            expiresAtMs = null,
            refreshToken = null,
            canRefresh = false,
        )
        assertNull(ExtensionSourcePolicy.mapPlaybackSource(embed))

        val http = embed.copy(url = "http://cdn.example/video.mp4", transport = StreamTransport.MP4)
        assertNull(ExtensionSourcePolicy.mapPlaybackSource(http))

        val valid = embed.copy(
            url = "https://cdn.example/master.m3u8",
            headers = listOf(ExtensionHeader("Referer", "https://cdn.example/")),
            quality = "1080p",
        )
        val mapped = ExtensionSourcePolicy.mapPlaybackSource(valid)
        assertNotNull(mapped)
        assertEquals("HLS", mapped?.transportLabel)
        assertEquals("SUB", mapped?.audioLabel)
        assertEquals("https://cdn.example/", mapped?.headers?.get("Referer"))
    }

    @Test
    fun formatsExtensionErrorsClearly() {
        assertEquals(
            "Domain blocked",
            ExtensionSourcePolicy.formatExtensionError(ExtensionException.PermissionViolation("Domain blocked")),
        )
        assertEquals(
            "Cancelled",
            ExtensionSourcePolicy.formatExtensionError(ExtensionException.Cancelled("aborted")),
        )
    }

    @Test
    fun mapsRustAvailableDiscoverySnapshotAndPreservesContinueWatchingKeys() {
        val snapshot = uniffi.native_anime_core.EpisodeDiscoverySnapshot(
            requestKey = "ep:1:21",
            operationGeneration = 3uL,
            status = uniffi.native_anime_core.EpisodeAvailabilityStatus.AVAILABLE,
            statusMessage = "1 episode(s) ready via Provider B",
            animeMatch = null,
            episodes = listOf(
                uniffi.native_anime_core.DiscoveredEpisodeItem(
                    key = "al-21-ep-1",
                    number = 1u,
                    title = "Pilot",
                    thumbnailUrl = "https://cdn.example/1.jpg",
                    durationMs = 1_440_000uL,
                    releaseLabel = "2024",
                    hasSub = true,
                    hasDub = false,
                    providerId = "ext.b",
                    providerName = "Provider B",
                    providerEpisodeId = "ep-1",
                    catalogReference = 42uL,
                ),
            ),
            isMovieOrSingle = false,
            activeProviderId = "ext.b",
            activeProviderName = "Provider B",
            hasEnabledExtensions = true,
            availableProviderIds = listOf("ext.a", "ext.b"),
            availableProviderNames = listOf("Provider A", "Provider B"),
            cacheFreshness = uniffi.native_anime_core.EpisodeCacheFreshness.FRESH,
            isInitializing = false,
            errorTitle = null,
            errorKind = null,
            canRetry = false,
            openExtensionsSettings = false,
            providerOutcomes = emptyList(),
            cancelled = false,
            firstCatalogMs = 12uL,
            totalMs = 12uL,
        )
        val availability = ProviderCatalog.mapDiscoverySnapshot(snapshot)
        assertEquals(PlaybackAvailabilityStatus.Available, availability.status)
        assertEquals("ext.b", availability.activeProviderId)
        assertEquals("Provider B", availability.activeProviderName)
        assertEquals(true, availability.hasEnabledExtensions)
        assertEquals(listOf("Provider A", "Provider B"), availability.availableProviders)

        val playable = ProviderCatalog.selectPlayableItems(availability)
        assertEquals(1, playable.size)
        assertEquals("al-21-ep-1", playable[0].key)
        assertEquals("ext.b", playable[0].extensionProviderId)
        assertEquals(true, playable[0].isPlayableNatively)
        assertEquals("ep-1", playable[0].extensionEpisodeId)
        assertEquals(42uL, playable[0].extensionCatalogReference)
    }

    @Test
    fun refreshPreservesCachedEpisodesOnTransientFailure() {
        val cached = ProviderAnimeAvailability(
            PlaybackAvailabilityStatus.Available, "Cached",
            episodes = listOf(ProviderEpisodeItem("episode-1", 1, "Pilot")),
        )
        val failed = ProviderAnimeAvailability(PlaybackAvailabilityStatus.RetryableError, "Try again")
        val empty = ProviderAnimeAvailability(PlaybackAvailabilityStatus.Unavailable, "Disabled")
        assertEquals(cached, ProviderCatalog.preserveStaleEpisodes(cached, failed))
        assertEquals(empty, ProviderCatalog.preserveStaleEpisodes(cached, empty))
    }

    @Test
    fun mapsZeroEnabledAndTypedErrorSnapshotsFromRust() {
        val emptySnap = uniffi.native_anime_core.EpisodeDiscoverySnapshot(
            requestKey = "ep:2:21",
            operationGeneration = 1uL,
            status = uniffi.native_anime_core.EpisodeAvailabilityStatus.UNAVAILABLE,
            statusMessage = ProviderCatalog.NO_EXTENSIONS_ENABLED_MESSAGE,
            animeMatch = null,
            episodes = emptyList(),
            isMovieOrSingle = false,
            activeProviderId = null,
            activeProviderName = null,
            hasEnabledExtensions = false,
            availableProviderIds = emptyList(),
            availableProviderNames = emptyList(),
            cacheFreshness = uniffi.native_anime_core.EpisodeCacheFreshness.NONE,
            isInitializing = false,
            errorTitle = null,
            errorKind = null,
            canRetry = false,
            openExtensionsSettings = false,
            providerOutcomes = emptyList(),
            cancelled = false,
            firstCatalogMs = null,
            totalMs = 1uL,
        )
        val noExt = ProviderCatalog.mapDiscoverySnapshot(emptySnap)
        assertEquals(PlaybackAvailabilityStatus.Unavailable, noExt.status)
        assertEquals(false, noExt.hasEnabledExtensions)
        assertEquals(ProviderCatalog.NO_EXTENSIONS_ENABLED_MESSAGE, noExt.statusMessage)

        val retryable = ProviderCatalog.mapDiscoverySnapshot(
            emptySnap.copy(
                status = uniffi.native_anime_core.EpisodeAvailabilityStatus.RETRYABLE_ERROR,
                statusMessage = "Timed out",
                hasEnabledExtensions = true,
                errorTitle = "Temporary provider error",
                canRetry = true,
            ),
        )
        assertEquals(PlaybackAvailabilityStatus.RetryableError, retryable.status)
        assertEquals(true, retryable.hasEnabledExtensions)
        assertEquals("Timed out", retryable.statusMessage)

        val initFailed = ProviderCatalog.mapDiscoverySnapshot(
            emptySnap.copy(
                status = uniffi.native_anime_core.EpisodeAvailabilityStatus.UNAVAILABLE,
                statusMessage = "Broken Provider failed to start: SyntaxError: unexpected token.",
                hasEnabledExtensions = true,
                errorTitle = "Extension failed to initialize",
                errorKind = "InitFailed",
                canRetry = false,
                openExtensionsSettings = true,
            ),
        )
        assertEquals(PlaybackAvailabilityStatus.Unavailable, initFailed.status)
        assertEquals("InitFailed", initFailed.errorKind)
        assertEquals("Extension failed to initialize", initFailed.errorTitle)
        assertEquals(false, initFailed.canRetry)
        assertEquals(true, initFailed.openExtensionsSettings)
        assertTrue(initFailed.statusMessage.contains("Broken Provider"))
        assertTrue(!initFailed.statusMessage.contains("No enabled extension matched"))
    }

    @Test
    fun inferCanonicalSeasonHandlesExplicitAndUnknownSeasons() {
        assertEquals(2u, ProviderCatalog.inferCanonicalSeason("The Apothecary Diaries Season 2"))
        assertEquals(2u, ProviderCatalog.inferCanonicalSeason("Solo Leveling S2"))
        assertEquals(3u, ProviderCatalog.inferCanonicalSeason("Overlord III"))
        assertEquals(4u, ProviderCatalog.inferCanonicalSeason("Attack on Titan 4th Season"))
        assertNull(ProviderCatalog.inferCanonicalSeason("Blue Box", format = "TV"))
        assertNull(ProviderCatalog.inferCanonicalSeason("Suzume", format = "MOVIE"))
    }

    @Test
    fun aniZipFilterIgnoresSeasonZeroAndNonPositiveEpisodes() {
        assertTrue(!AniZipClient.shouldIncludeEpisode(epNum = 0, seasonNum = 1))
        assertTrue(!AniZipClient.shouldIncludeEpisode(epNum = 1, seasonNum = 0))
        assertTrue(!AniZipClient.shouldIncludeEpisode(epNum = -1, seasonNum = 1))
        assertTrue(AniZipClient.shouldIncludeEpisode(epNum = 1, seasonNum = 1))
        assertTrue(AniZipClient.shouldIncludeEpisode(epNum = 13, seasonNum = -1))
    }
}
