package dev.nativeanime.alpha

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import uniffi.native_anime_core.Details
import uniffi.native_anime_core.ExtensionEpisode
import uniffi.native_anime_core.ExtensionException
import uniffi.native_anime_core.ReleaseDate
import uniffi.native_anime_core.Titles

class ColdStartDiscoveryRegressionTest {

    private fun sampleAnime(id: UInt = 21u): Details = Details(
        id = id,
        title = Titles(romaji = "One Piece", english = "One Piece", native = "ワンピース"),
        synonyms = emptyList(),
        description = null,
        format = "TV",
        status = "RELEASING",
        duration = 24u,
        season = null,
        seasonYear = 2024u,
        genres = listOf("Action"),
        studios = emptyList(),
        episodes = 12u,
        averageScore = 88u,
        startDate = ReleaseDate(year = 2024u, month = 1u, day = 1u),
        coverImage = null,
        bannerImage = null,
        trailer = null,
        nextAiringEpisode = null,
        related = emptyList(),
        hasPrequel = false,
    )

    @Test
    fun speculativePromotionExpandsToFullRosterWithoutRerunningFirstProvider() = runBlocking {
        val miruroCalls = AtomicInteger(0)
        val anikotoCalls = AtomicInteger(0)
        val miruroStarted = CompletableDeferred<Unit>()
        val releaseMiruro = CompletableDeferred<Unit>()

        val gateway = object : ProviderCatalog.ExtensionGateway {
            override suspend fun listEnabledProviders() = listOf(
                "still.miruro" to "Miruro",
                "still.anikoto" to "AniKoto",
            )

            override suspend fun loadEpisodes(
                providerId: String,
                anime: Details,
            ): Result<List<ExtensionEpisode>> = when (providerId) {
                "still.miruro" -> {
                    miruroCalls.incrementAndGet()
                    miruroStarted.complete(Unit)
                    releaseMiruro.await()
                    Result.failure(ExtensionException.Timeout("Miruro slow"))
                }
                else -> {
                    anikotoCalls.incrementAndGet()
                    Result.success(
                        listOf(ExtensionEpisode("ep-1", 1u, "Episode 1", null, true, false, null)),
                    )
                }
            }
        }

        val expansion = CompletableDeferred<List<Pair<String, String>>>()
        val expandedFlag = java.util.concurrent.atomic.AtomicBoolean(false)
        val lookup = async(Dispatchers.Default) {
            ProviderCatalog.loadAnimeAvailability(
                anime = sampleAnime(),
                extensionGateway = gateway,
                providers = listOf("still.miruro" to "Miruro"),
                expansionProviders = expansion,
                allProviderNames = listOf("Miruro", "AniKoto"),
                onExpanded = { expandedFlag.set(true) },
            )
        }

        miruroStarted.await()
        // Foreground promotes speculative request and expands roster while Miruro is still blocked.
        expansion.complete(listOf("still.anikoto" to "AniKoto"))
        val availability = lookup.await()
        releaseMiruro.complete(Unit)

        assertEquals(PlaybackAvailabilityStatus.Available, availability.status)
        assertEquals("still.anikoto", availability.activeProviderId)
        assertEquals(listOf("Miruro", "AniKoto"), availability.availableProviders)
        assertEquals(1, miruroCalls.get())
        assertEquals(1, anikotoCalls.get())
        assertTrue(expandedFlag.get())
    }

    @Test
    fun unpromotedSpeculativeLookupFinishesAfterFirstProviderWithoutHanging() = runBlocking {
        val calls = AtomicInteger(0)
        val gateway = object : ProviderCatalog.ExtensionGateway {
            override suspend fun listEnabledProviders() = listOf(
                "still.miruro" to "Miruro",
                "still.anikoto" to "AniKoto",
            )

            override suspend fun loadEpisodes(providerId: String, anime: Details): Result<List<ExtensionEpisode>> {
                calls.incrementAndGet()
                return Result.failure(ExtensionException.Timeout("Timeout"))
            }
        }

        val neverExpanded = CompletableDeferred<List<Pair<String, String>>>()
        val result = ProviderCatalog.loadAnimeAvailability(
            anime = sampleAnime(),
            extensionGateway = gateway,
            providers = listOf("still.miruro" to "Miruro"),
            expansionProviders = neverExpanded,
            allProviderNames = listOf("Miruro", "AniKoto"),
        )
        assertEquals(PlaybackAvailabilityStatus.RetryableError, result.status)
        assertEquals(1, calls.get())
    }

    @Test
    fun multipleProvidersWithOneFailingStillReturnsEpisodes() = runBlocking {
        val gateway = object : ProviderCatalog.ExtensionGateway {
            override suspend fun listEnabledProviders() = listOf(
                "still.miruro" to "Miruro",
                "still.anikoto" to "AniKoto",
            )

            override suspend fun loadEpisodes(providerId: String, anime: Details): Result<List<ExtensionEpisode>> =
                if (providerId == "still.miruro") {
                    Result.failure(ExtensionException.NetworkTimeout("Timed out"))
                } else {
                    Result.success(listOf(ExtensionEpisode("ep-1", 1u, "Ep 1", null, true, false, null)))
                }
        }

        val result = ProviderCatalog.loadAnimeAvailability(sampleAnime(), gateway)
        assertEquals(PlaybackAvailabilityStatus.Available, result.status)
        assertEquals("still.anikoto", result.activeProviderId)
        assertEquals(1, result.episodes.size)
    }

    @Test
    fun initFailureDistinguishedFromNoExtensionsEnabled() {
        val failed = ProviderCatalog.initFailureAvailability("Storage unavailable", isMovieOrSingle = false)
        assertEquals(PlaybackAvailabilityStatus.RetryableError, failed.status)
        assertEquals("InitFailed", failed.errorKind)
        assertTrue(failed.canRetry)
        assertTrue(failed.hasEnabledExtensions)
        assertTrue(failed.statusMessage.contains("Storage unavailable"))
        assertFalse(failed.statusMessage == ProviderCatalog.NO_EXTENSIONS_ENABLED_MESSAGE)
    }

    @Test
    fun cachedEpisodesSurviveTransientTimeout() {
        val cached = ProviderAnimeAvailability(
            status = PlaybackAvailabilityStatus.Available,
            statusMessage = "1 episode(s) ready via Miruro",
            episodes = listOf(
                ProviderEpisodeItem(
                    key = "al-21-ep-1",
                    number = 1,
                    title = "Ep 1",
                    hasSub = true,
                    hasDub = false,
                    isPlayableNatively = true,
                    extensionProviderId = "still.miruro",
                    extensionProviderName = "Miruro",
                    extensionEpisodeId = "ep-1",
                ),
            ),
            activeProviderId = "still.miruro",
            activeProviderName = "Miruro",
            hasEnabledExtensions = true,
        )
        val timeout = ProviderAnimeAvailability(
            status = PlaybackAvailabilityStatus.RetryableError,
            statusMessage = "Episode lookup timed out",
            hasEnabledExtensions = true,
            canRetry = true,
        )
        val kept = ProviderCatalog.preserveStaleEpisodes(cached, timeout)
        assertEquals(cached, kept)
    }

    @Test
    fun perProviderRequestKeysDoNotCollideAndDeadlineExceedsRustBudget() {
        val miruroKey = ProviderCatalog.episodeRequestKey("episode:1:21", "still.miruro")
        val anikotoKey = ProviderCatalog.episodeRequestKey("episode:1:21", "still.anikoto")
        assertTrue(miruroKey != anikotoKey)
        assertTrue(miruroKey.startsWith("episode:1:21|"))
        assertTrue(anikotoKey.startsWith("episode:1:21|"))
        // Strictly above Rust's 12s EPISODE_LOOKUP_BUDGET so Rust emits exact stage timeout diagnostics.
        assertTrue(ProviderCatalog.EPISODE_LOOKUP_TIMEOUT_MS > 12_000L)
    }

    @Test
    fun cancellationPropagatesToGatewayCancelProvider() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val cancelledProviders = java.util.Collections.synchronizedList(mutableListOf<String>())
        val gateway = object : ProviderCatalog.ExtensionGateway {
            override suspend fun listEnabledProviders() = listOf("still.miruro" to "Miruro")
            override fun cancelProvider(providerId: String) {
                cancelledProviders += providerId
            }

            override suspend fun loadEpisodes(providerId: String, anime: Details): Result<List<ExtensionEpisode>> {
                started.complete(Unit)
                delay(10_000)
                return Result.success(emptyList())
            }
        }

        val job = launch(Dispatchers.Default) {
            ProviderCatalog.loadAnimeAvailability(sampleAnime(), gateway)
        }
        started.await()
        job.cancel()
        job.join()
        assertEquals(listOf("still.miruro"), cancelledProviders)
    }

    @Test
    fun concurrentSingleFlightInitRetriesAfterTransientFailure() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val init = StartupSingleFlight(scope)
        val attempts = AtomicInteger(0)

        // First attempt fails transiently; concurrent callers share that failure.
        val firstWave = (1..4).map {
            async { init.await { attempts.incrementAndGet() > 1 } }
        }.awaitAll()
        assertTrue(firstWave.all { !it })
        assertEquals(1, attempts.get())

        // Retry succeeds once and caches Ready across all concurrent callers.
        val secondWave = (1..4).map {
            async { init.await { attempts.incrementAndGet() > 1 } }
        }.awaitAll()
        assertTrue(secondWave.all { it })
        assertEquals(2, attempts.get())
    }
}
