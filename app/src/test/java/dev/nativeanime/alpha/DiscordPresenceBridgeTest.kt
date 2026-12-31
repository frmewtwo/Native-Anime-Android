package dev.nativeanime.alpha

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import uniffi.native_anime_core.DiscordConnectionState
import uniffi.native_anime_core.DiscordPlaybackInput
import uniffi.native_anime_core.DiscordPlaybackPhase
import uniffi.native_anime_core.DiscordPresenceAction
import uniffi.native_anime_core.DiscordPresenceEngine
import uniffi.native_anime_core.discordActivityType
import uniffi.native_anime_core.discordApplicationId
import uniffi.native_anime_core.discordDefaultConfig
import uniffi.native_anime_core.discordLogoAssetKey
import uniffi.native_anime_core.discordRpcVersion

class DiscordPresenceBridgeTest {

    @Test
    fun constantsMatchStillConfiguration() {
        assertEquals(1_079_729_036_860_850_196uL, discordApplicationId())
        assertEquals("1", discordRpcVersion())
        assertEquals("still_logo", discordLogoAssetKey())
        assertEquals(3u, discordActivityType())
        assertFalse(discordDefaultConfig().enabled)
        assertFalse(DiscordPresencePrefs().enabled)
    }

    @Test
    fun mapsBothPlaybackEnginesToUnifiedDiscordPhases() {
        assertEquals(
            DiscordPlaybackPhase.PLAYING,
            mapPlaybackPhaseForDiscord(
                PlayerPlaybackSnapshot(
                    state = PlayerPlaybackState.Ready,
                    isPlaying = true,
                    engine = PlayerEngineKind.Media3,
                ),
            ),
        )
        assertEquals(
            DiscordPlaybackPhase.BUFFERING,
            mapPlaybackPhaseForDiscord(
                PlayerPlaybackSnapshot(
                    state = PlayerPlaybackState.Buffering,
                    isPlaying = false,
                    engine = PlayerEngineKind.LibMpv,
                ),
            ),
        )
        assertEquals(
            DiscordPlaybackPhase.PAUSED,
            mapPlaybackPhaseForDiscord(
                PlayerPlaybackSnapshot(
                    state = PlayerPlaybackState.Ready,
                    isPlaying = false,
                    engine = PlayerEngineKind.LibMpv,
                ),
            ),
        )
        assertEquals(
            DiscordPlaybackPhase.ENDED,
            mapPlaybackPhaseForDiscord(
                PlayerPlaybackSnapshot(
                    state = PlayerPlaybackState.Ended,
                    isPlaying = false,
                    engine = PlayerEngineKind.Media3,
                ),
            ),
        )
        assertEquals(
            DiscordPlaybackPhase.ERROR,
            mapPlaybackPhaseForDiscord(
                PlayerPlaybackSnapshot(
                    state = PlayerPlaybackState.Idle,
                    errorMessage = "Network error",
                    engine = PlayerEngineKind.Media3,
                ),
            ),
        )
    }

    @Test
    fun engineLifecycleViaUniffiWorksEndToEnd() {
        val engine = DiscordPresenceEngine()
        assertEquals(DiscordConnectionState.DISABLED, engine.snapshot().connectionState)

        engine.configure(DiscordPresencePrefs(enabled = true).toNativeConfig())
        val input = DiscordPlaybackInput(
            animeTitle = "Blue Box Season 2",
            episodeNumber = 1u,
            episodeTitle = "Opening Match",
            artworkUrl = "https://s4.anilist.co/cover.jpg",
            phase = DiscordPlaybackPhase.PLAYING,
            playIntent = true,
            positionMs = 60_000L,
            durationMs = 1_440_000L,
            speed = 1.0f,
            pid = 1234u,
        )

        assertEquals(
            DiscordPresenceAction.Connect,
            engine.evaluate(input, 1_000uL, 1_700_000_000_000uL, "n1"),
        )
        engine.onConnected()
        val action = engine.evaluate(input, 1_500uL, 1_700_000_000_000uL, "n2")
        assertTrue(action is DiscordPresenceAction.SendFrame)
        val frame = (action as DiscordPresenceAction.SendFrame).frame
        assertTrue(frame.contains("\"type\":3"))
        assertTrue(frame.contains("\"name\":\"Blue Box Season 2\""))
        assertTrue(frame.contains("\"small_image\":\"still_logo\""))
        assertTrue(frame.contains("\"small_text\":\"still.\""))
        assertFalse(frame.contains("\"buttons\""))
        assertEquals(DiscordConnectionState.CONNECTED, engine.snapshot().connectionState)

        val clear = engine.clearAndDisconnect(1234u, "n3")
        assertTrue(clear is DiscordPresenceAction.ClearAndDisconnect)
    }
}
