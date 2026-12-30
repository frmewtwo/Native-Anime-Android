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
}
