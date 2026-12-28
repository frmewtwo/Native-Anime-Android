package dev.nativeanime.alpha

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ColdStartMediaRegressionTest {
    @Test
    fun foregroundAndWarmupShareInitialization() = runBlocking {
        val started = CountDownLatch(1)
        val finish = CountDownLatch(1)
        val executions = AtomicInteger()
        val flight = StartupSingleFlight(CoroutineScope(coroutineContext + Dispatchers.IO))
        val warmup = async(Dispatchers.Default) {
            flight.await {
                executions.incrementAndGet()
                started.countDown()
                finish.await(3, TimeUnit.SECONDS)
            }
        }
        try {
            assertTrue(started.await(3, TimeUnit.SECONDS))
            val foreground = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                flight.await { executions.incrementAndGet(); true }
            }
            assertFalse(foreground.isCompleted)
            finish.countDown()
            assertTrue(foreground.await())
            assertTrue(warmup.await())
            assertTrue(flight.await { executions.incrementAndGet(); true })
            assertEquals(1, executions.get())
        } finally {
            finish.countDown()
        }
    }

    @Test
    fun bufferingPreservesTransportOnlyAfterEngineVideoReadiness() {
        val opening = PlayerPlaybackSnapshot(state = PlayerPlaybackState.Buffering, loadingStage = "Finding source")
        assertEquals(PlayerCenterState.Resolving, opening.centerState())
        val prepared = opening.copy(state = PlayerPlaybackState.Ready, loadingStage = "Preparing video")
        assertFalse(prepared.centerState().showsTransport)
        val media3 = prepared.copy(firstFrameRendered = true)
        assertEquals(PlayerCenterState.Ready, media3.centerState())
        val mpvRebuffer = prepared.copy(
            engine = PlayerEngineKind.LibMpv,
            state = PlayerPlaybackState.Buffering,
            videoOutputReady = true,
        )
        assertEquals(PlayerCenterState.Rebuffering, mpvRebuffer.centerState())
        assertTrue(mpvRebuffer.centerState().showsTransport)
        val switchingSource = mpvRebuffer.copy(videoOutputReady = false)
        assertEquals(PlayerCenterState.Preparing, switchingSource.centerState())
        assertFalse(switchingSource.centerState().showsTransport)
        assertEquals(PlayerCenterState.Error, switchingSource.copy(errorMessage = "Failed").centerState())
        assertEquals(PlayerCenterState.Ended, media3.copy(state = PlayerPlaybackState.Ended).centerState())
    }

    @Test
    fun heroOrdersVerifiedArtworkAndFallsBackToAniListWhenEnhancementIsOff() {
        val backdrop = "https://example.org/backdrop"
        val banner = "https://example.org/banner"
        val poster = "https://example.org/poster"
        val cover = "https://example.org/cover"
        assertEquals(listOf(backdrop, banner, poster, cover), heroArtworkCandidates(backdrop, banner, poster, cover).map { it.url })
        assertEquals(listOf(banner, cover), heroArtworkCandidates(null, banner, null, cover).map { it.url })
        assertEquals(listOf(poster, cover), heroArtworkCandidates(null, "http://invalid/banner", poster, cover).map { it.url })
        assertEquals(emptyList<HeroArtworkCandidate>(), heroArtworkCandidates(null, null, null, null))
    }
    @Test
    fun credentialChangeAndCacheClearDiscardHeroResults() = runBlocking {
        val first = VisiblePosters("credential-a", this)
        val next = VisiblePosters("credential-b", this)
        val art = uniffi.native_anime_core.Artwork(
            "https://example.org/poster", "https://example.org/backdrop", null, emptyList(),
        )
        first.cacheHero(42u, "Fixture", art)
        assertEquals(art, first.hero(42u))
        assertEquals(null, next.hero(42u))
        first.clear()
        assertEquals(null, first.hero(42u))
    }

}
