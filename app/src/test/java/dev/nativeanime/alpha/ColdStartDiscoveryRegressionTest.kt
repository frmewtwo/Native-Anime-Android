package dev.nativeanime.alpha

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import uniffi.native_anime_core.DiscoveredEpisodeItem
import uniffi.native_anime_core.EpisodeAvailabilityStatus
import uniffi.native_anime_core.EpisodeCacheFreshness
import uniffi.native_anime_core.EpisodeDiscoverySnapshot

class ColdStartDiscoveryRegressionTest {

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
    fun perProviderRequestKeysDoNotCollideAndBridgeWatchdogLeavesFullRustBudget() {
        val miruroKey = ProviderCatalog.episodeRequestKey("episode:1:21", "still.miruro")
        val anikotoKey = ProviderCatalog.episodeRequestKey("episode:1:21", "still.anikoto")
        assertTrue(miruroKey != anikotoKey)
        assertTrue(miruroKey.startsWith("episode:1:21|"))
        assertTrue(anikotoKey.startsWith("episode:1:21|"))
        // Emergency bridge watchdog must leave generous headroom above cold registry init + Rust's 12s budget.
        assertTrue(ProviderCatalog.BRIDGE_HANG_WATCHDOG_MS >= 20_000L)
        assertEquals(ProviderCatalog.BRIDGE_HANG_WATCHDOG_MS, ProviderCatalog.EPISODE_LOOKUP_TIMEOUT_MS)
    }

    @Test
    fun defaultRegistryStatusStartsUninitializedAndPreservesReadinessErrors() {
        val initial = defaultRegistryStatus()
        assertEquals(uniffi.native_anime_core.RegistryReadiness.UNINITIALIZED, initial.readiness)
        val corrupt = defaultRegistryStatus(
            readiness = uniffi.native_anime_core.RegistryReadiness.CORRUPTED_REGISTRY,
            detail = "state.json invalid",
        )
        assertEquals(uniffi.native_anime_core.RegistryReadiness.CORRUPTED_REGISTRY, corrupt.readiness)
        assertEquals("state.json invalid", corrupt.detail)
    }

    @Test
    fun mapsRustAvailableSnapshotWithFullProviderRosterAndMetadata() {
        val snap = EpisodeDiscoverySnapshot(
            requestKey = "episode:1:21",
            operationGeneration = 7uL,
            status = EpisodeAvailabilityStatus.AVAILABLE,
            statusMessage = "1 episode(s) ready via AniKoto",
            animeMatch = null,
            episodes = listOf(
                DiscoveredEpisodeItem(
                    key = "al-21-ep-1",
                    number = 1u,
                    title = "Episode 1",
                    thumbnailUrl = "https://cdn.example/ep1.jpg",
                    durationMs = 1_440_000uL,
                    releaseLabel = "2024",
                    hasSub = true,
                    hasDub = true,
                    providerId = "still.anikoto",
                    providerName = "AniKoto",
                    providerEpisodeId = "ep-1",
                    catalogReference = 99uL,
                ),
            ),
            isMovieOrSingle = false,
            activeProviderId = "still.anikoto",
            activeProviderName = "AniKoto",
            hasEnabledExtensions = true,
            availableProviderIds = listOf("still.miruro", "still.anikoto"),
            availableProviderNames = listOf("Miruro", "AniKoto"),
            cacheFreshness = EpisodeCacheFreshness.STALE,
            isInitializing = false,
            errorTitle = null,
            errorKind = null,
            canRetry = false,
            openExtensionsSettings = false,
            providerOutcomes = emptyList(),
            cancelled = false,
            firstCatalogMs = 24uL,
            totalMs = 24uL,
        )
        val availability = ProviderCatalog.mapDiscoverySnapshot(snap)
        assertEquals(PlaybackAvailabilityStatus.Available, availability.status)
        assertEquals("still.anikoto", availability.activeProviderId)
        assertEquals(listOf("Miruro", "AniKoto"), availability.availableProviders)
        assertEquals(1, availability.episodes.size)
        assertEquals(99uL, availability.episodes[0].extensionCatalogReference)
        assertTrue(availability.episodes[0].hasSub && availability.episodes[0].hasDub)
    }

    @Test
    fun concurrentSingleFlightInitRetriesAfterTransientFailure() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val init = StartupSingleFlight(scope)
        val attempts = AtomicInteger(0)

        // Hold the first attempt briefly so all 4 callers deterministically coalesce onto it.
        val firstWave = (1..4).map {
            async(Dispatchers.Default) {
                init.await {
                    val attempt = attempts.incrementAndGet()
                    if (attempt == 1) Thread.sleep(80)
                    attempt > 1
                }
            }
        }.awaitAll()
        assertTrue(firstWave.all { !it })
        assertEquals(1, attempts.get())

        // Retry succeeds once and caches Ready across all concurrent callers.
        val secondWave = (1..4).map {
            async(Dispatchers.Default) {
                init.await {
                    val attempt = attempts.incrementAndGet()
                    if (attempt == 2) Thread.sleep(80)
                    attempt > 1
                }
            }
        }.awaitAll()
        assertTrue(secondWave.all { it })
        assertEquals(2, attempts.get())
    }
}
