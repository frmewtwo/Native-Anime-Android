package dev.nativeanime.alpha

import androidx.media3.common.MimeTypes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
}
