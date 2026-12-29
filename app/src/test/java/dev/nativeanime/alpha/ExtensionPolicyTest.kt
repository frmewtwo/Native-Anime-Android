package dev.nativeanime.alpha

import androidx.media3.common.MimeTypes
import kotlinx.coroutines.async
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

    private fun sampleAnime(id: UInt = 21u, status: String = "FINISHED"): uniffi.native_anime_core.Details =
        uniffi.native_anime_core.Details(
            id = id,
            title = uniffi.native_anime_core.Titles(english = "Sample Anime", romaji = "Sample Anime", native = null),
            synonyms = emptyList(),
            description = null,
            format = "TV",
            status = status,
            duration = 24u,
            season = null,
            seasonYear = 2024u,
            genres = emptyList(),
            studios = emptyList(),
            episodes = 12u,
            averageScore = 80u,
            startDate = uniffi.native_anime_core.ReleaseDate(year = 2024u, month = 1u, day = 1u),
            coverImage = null,
            bannerImage = null,
            trailer = null,
            nextAiringEpisode = null,
            related = emptyList(),
            hasPrequel = false,
        )

    @Test
    fun extensionAvailabilityRestoresWatchAndPreservesContinueWatchingKeys() = kotlinx.coroutines.runBlocking {
        val gateway = object : ProviderCatalog.ExtensionGateway {
            override suspend fun listEnabledProviders() = listOf("ext.a" to "Provider A", "ext.b" to "Provider B")
            override suspend fun loadEpisodes(
                providerId: String,
                anime: uniffi.native_anime_core.Details,
            ): Result<List<uniffi.native_anime_core.ExtensionEpisode>> =
                if (providerId == "ext.a") {
                    Result.failure(ExtensionException.AnimeNotFound("Not found on A"))
                } else {
                    Result.success(
                        listOf(
                            uniffi.native_anime_core.ExtensionEpisode(
                                id = "ep-1",
                                number = 1u,
                                title = "Pilot",
                                thumbnailUrl = null,
                                hasSub = true,
                                hasDub = false,
                                releaseInfo = null,
                            ),
                        ),
                    )
                }
        }
        val anime = sampleAnime()
        val availability = ProviderCatalog.loadAnimeAvailability(anime, gateway)
        assertEquals(PlaybackAvailabilityStatus.Available, availability.status)
        assertEquals("ext.b", availability.activeProviderId)
        assertEquals("Provider B", availability.activeProviderName)
        assertEquals(true, availability.hasEnabledExtensions)

        val playable = ProviderCatalog.selectPlayableItems(availability)
        assertEquals(1, playable.size)
        assertEquals("al-21-ep-1", playable[0].key)
        assertEquals("ext.b", playable[0].extensionProviderId)
        assertEquals(true, playable[0].isPlayableNatively)
        assertEquals("ep-1", playable[0].extensionEpisodeId)
    }

    @Test
    fun availabilityReturnsFastProviderWhilePreferredProviderIsWaiting() = kotlinx.coroutines.runBlocking {
        val slowStarted = kotlinx.coroutines.CompletableDeferred<Unit>()
        val releaseCleanup = kotlinx.coroutines.CompletableDeferred<Unit>()
        val firstPublished = kotlinx.coroutines.CompletableDeferred<ProviderAnimeAvailability>()
        val slowCancelled = kotlinx.coroutines.CompletableDeferred<Unit>()
        val gateway = object : ProviderCatalog.ExtensionGateway {
            override suspend fun listEnabledProviders() = listOf("slow" to "Slow", "second-slow" to "Second Slow", "fast" to "Fast")

            override suspend fun loadEpisodes(
                providerId: String,
                anime: uniffi.native_anime_core.Details,
            ): Result<List<uniffi.native_anime_core.ExtensionEpisode>> {
                if (providerId == "slow") {
                    slowStarted.complete(Unit)
                    try {
                        kotlinx.coroutines.awaitCancellation()
                    } finally {
                        kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { releaseCleanup.await() }
                        slowCancelled.complete(Unit)
                    }
                }
                if (providerId == "second-slow") kotlinx.coroutines.awaitCancellation()
                slowStarted.await()
                return Result.success(listOf(uniffi.native_anime_core.ExtensionEpisode(
                    id = "episode-1",
                    number = 1u,
                    title = "Pilot",
                    thumbnailUrl = null,
                    hasSub = true,
                    hasDub = false,
                    releaseInfo = null,
                )))
            }
        }

        val result = async {
            ProviderCatalog.loadAnimeAvailability(
                sampleAnime(), gateway, preferredProviderId = "slow",
                onFirstEpisodes = { firstPublished.complete(it) },
            )
        }
        try {
            val first = kotlinx.coroutines.withTimeout(2_000) { firstPublished.await() }
            assertEquals("fast", first.activeProviderId)
            assertTrue(!slowCancelled.isCompleted)
        } finally {
            releaseCleanup.complete(Unit)
        }
        assertEquals("fast", result.await().activeProviderId)
        assertTrue(slowCancelled.isCompleted)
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
    fun zeroEnabledExtensionsExplainsHowToEnableProviders() = kotlinx.coroutines.runBlocking {
        val gateway = object : ProviderCatalog.ExtensionGateway {
            override suspend fun listEnabledProviders() = emptyList<Pair<String, String>>()
            override suspend fun loadEpisodes(providerId: String, anime: uniffi.native_anime_core.Details) =
                Result.success(emptyList<uniffi.native_anime_core.ExtensionEpisode>())
        }
        val availability = ProviderCatalog.loadAnimeAvailability(sampleAnime(), gateway)
        assertEquals(PlaybackAvailabilityStatus.Unavailable, availability.status)
        assertEquals(false, availability.hasEnabledExtensions)
        assertEquals(ProviderCatalog.NO_EXTENSIONS_ENABLED_MESSAGE, availability.statusMessage)
    }

    @Test
    fun retryableExtensionErrorSurfacesHonestlyWhenNoProviderMatches() = kotlinx.coroutines.runBlocking {
        val gateway = object : ProviderCatalog.ExtensionGateway {
            override suspend fun listEnabledProviders() = listOf("ext.slow" to "Slow Provider")
            override suspend fun loadEpisodes(providerId: String, anime: uniffi.native_anime_core.Details) =
                Result.failure<List<uniffi.native_anime_core.ExtensionEpisode>>(
                    ExtensionException.NetworkTimeout("Timed out"),
                )
        }
        val availability = ProviderCatalog.loadAnimeAvailability(sampleAnime(), gateway)
        assertEquals(PlaybackAvailabilityStatus.RetryableError, availability.status)
        assertEquals(true, availability.hasEnabledExtensions)
        assertEquals("Timed out", availability.statusMessage)
    }

    @Test
    fun initFailedDisplaysTypedErrorInsteadOfNoMatch() = kotlinx.coroutines.runBlocking {
        val gateway = object : ProviderCatalog.ExtensionGateway {
            override suspend fun listEnabledProviders() = listOf("ext.bad" to "Broken Provider")
            override suspend fun loadEpisodes(providerId: String, anime: uniffi.native_anime_core.Details) =
                Result.failure<List<uniffi.native_anime_core.ExtensionEpisode>>(
                    ExtensionException.InitFailed("SyntaxError: unexpected token"),
                )
        }
        val availability = ProviderCatalog.loadAnimeAvailability(sampleAnime(), gateway)
        assertEquals(PlaybackAvailabilityStatus.Unavailable, availability.status)
        assertEquals("InitFailed", availability.errorKind)
        assertEquals("Extension failed to initialize", availability.errorTitle)
        assertEquals(false, availability.canRetry)
        assertEquals(true, availability.openExtensionsSettings)
        assertTrue(availability.statusMessage.contains("Broken Provider"))
        assertTrue(!availability.statusMessage.contains("No enabled extension matched"))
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
    fun aniZipParserIgnoresSeasonZeroAndPreservesAbsoluteEpisodeNumber() {
        val json = """
            {
              "mappings": { "mal_id": 5114, "thetvdb_id": 85249, "themoviedb_id": 31911 },
              "episodes": {
                "0": { "seasonNumber": 0, "title": { "en": "Special" } },
                "1": { "seasonNumber": 1, "absoluteEpisodeNumber": 13, "title": { "en": "Pilot" }, "image": "https://cdn.example/1.jpg", "runtime": 24 },
                "2": { "seasonNumber": 0, "title": { "en": "Recap" } }
              }
            }
        """.trimIndent()
        val parsed = AniZipClient.parseMappingJson(5114L, json)!!
        assertEquals(5114, parsed.malId)
        assertEquals(1, parsed.episodes.size)
        assertEquals(13, parsed.episodes[1]?.absoluteEpisodeNumber)
        assertEquals("Pilot", parsed.episodes[1]?.title)
    }
}
