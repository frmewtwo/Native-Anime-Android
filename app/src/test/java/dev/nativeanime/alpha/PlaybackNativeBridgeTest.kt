package dev.nativeanime.alpha

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import uniffi.native_anime_core.PlaybackEpisodeIdentity
import uniffi.native_anime_core.PlaybackLoadEvent
import uniffi.native_anime_core.beginPlaybackLoad
import uniffi.native_anime_core.completePlaybackLoad
import uniffi.native_anime_core.createPlaybackSession
import uniffi.native_anime_core.releasePlaybackSession
import uniffi.native_anime_core.reportPlaybackLoadEvent
import uniffi.native_anime_core.retirePlaybackLoad

class PlaybackNativeBridgeTest {
    @Test
    fun obsoleteCallbacksCannotCompleteTheReplacementEpisode() {
        val session = checkNotNull(createPlaybackSession(
            listOf(PlaybackEpisodeIdentity("one", 1), PlaybackEpisodeIdentity("two", 2)),
            initialIndex = 0u,
            restoredKey = "one",
        ))
        var current = session.load
        try {
            val old = checkNotNull(beginPlaybackLoad(current))
            current = old
            assertTrue(reportPlaybackLoadEvent(old, PlaybackLoadEvent.PREPARING))
            assertTrue(reportPlaybackLoadEvent(old, PlaybackLoadEvent.READY))
            current = checkNotNull(retirePlaybackLoad(old, nextIndex = 1u))
            current = checkNotNull(beginPlaybackLoad(current))
            assertNull(completePlaybackLoad(old, autoNext = true))
            assertFalse(reportPlaybackLoadEvent(old, PlaybackLoadEvent.FAILED))
            assertTrue(reportPlaybackLoadEvent(current, PlaybackLoadEvent.PREPARING))
            assertTrue(reportPlaybackLoadEvent(current, PlaybackLoadEvent.READY))
            assertNull(checkNotNull(completePlaybackLoad(current, autoNext = true)).nextEpisodeIndex)
            assertNull(completePlaybackLoad(current, autoNext = true))
        } finally {
            releasePlaybackSession(current)
        }
        assertNull(beginPlaybackLoad(current))
    }

    @Test
    fun playbackCoreAndPoliciesRoundTripThroughUniFfi() {
        val core = checkNotNull(
            uniffi.native_anime_core.playbackCoreCreateSession(
                episodes = listOf(
                    PlaybackEpisodeIdentity("al-1-ep-1", 1),
                    PlaybackEpisodeIdentity("al-1-ep-2", 2),
                ),
                initialIndex = 0u,
                restoredKey = null,
                preferredEngine = uniffi.native_anime_core.PlaybackEngineKind.SPYOU_MPV,
                manualEngine = false,
                speed = 1.0f,
            ),
        )
        val sid = core.load.sessionId
        try {
            val selected = uniffi.native_anime_core.playbackCoreDispatch(
                sid,
                uniffi.native_anime_core.PlaybackCoreCommand.SelectEpisode(
                    index = 0u,
                    resumePositionMs = 0L,
                    preferredProvider = null,
                ),
            )
            val load = checkNotNull(selected.snapshot).load
            val vo = uniffi.native_anime_core.playbackCoreDispatch(
                sid,
                uniffi.native_anime_core.PlaybackCoreCommand.ReportMpvFailure(
                    load = load,
                    kind = uniffi.native_anime_core.PlaybackErrorCategory.DECODER_INIT,
                    httpStatus = null,
                    fileLoaded = false,
                    voFallbackAvailable = true,
                    hwdecFallbackAvailable = true,
                ),
            )
            assertTrue(vo.effects.single() is uniffi.native_anime_core.PlaybackCoreEffect.RetryMpvVo)
            val hw = uniffi.native_anime_core.playbackCoreDispatch(
                sid,
                uniffi.native_anime_core.PlaybackCoreCommand.ReportMpvFailure(
                    load = load,
                    kind = uniffi.native_anime_core.PlaybackErrorCategory.DECODER_INIT,
                    httpStatus = null,
                    fileLoaded = false,
                    voFallbackAvailable = true,
                    hwdecFallbackAvailable = true,
                ),
            )
            assertTrue(hw.effects.single() is uniffi.native_anime_core.PlaybackCoreEffect.RetryMpvHwdec)
            assertTrue(uniffi.native_anime_core.isLegacyCanonicalEpisodeKey(154587u, 1u, "al-154587-ep-1"))
            assertFalse(uniffi.native_anime_core.shouldPersistSubtitleSelection(isAss = true, autoSelectAss = false))
            assertTrue(uniffi.native_anime_core.shouldPersistSubtitleSelection(isAss = true, autoSelectAss = true))
            val assProps = uniffi.native_anime_core.mpvAssOverrideProperties(true).associate { it.name to it.value }
            org.junit.Assert.assertEquals("strip", assProps["sub-ass-override"])
            org.junit.Assert.assertEquals("strip", assProps["secondary-sub-ass-override"])
            org.junit.Assert.assertEquals("", assProps["sub-ass-style-overrides"])
            assertTrue(uniffi.native_anime_core.shouldPrefetchNextEpisode(92_000L, 100_000L, 1.0f, 3_000uL, false))
            assertFalse(uniffi.native_anime_core.shouldPrefetchNextEpisode(40_000L, 100_000L, 1.0f, 3_000uL, false))
        } finally {
            uniffi.native_anime_core.playbackCoreCloseSession(sid)
        }
    }
}
