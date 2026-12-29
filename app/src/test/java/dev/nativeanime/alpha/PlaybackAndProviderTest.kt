package dev.nativeanime.alpha

import androidx.media3.common.PlaybackException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackAndProviderTest {

    @Test
    fun titleLogoModesKeepTheirKeysAndRespectSurfaces() {
        val modes = TitleArtworkMode.entries
        assertEquals(listOf("text", "wherever_appropriate", "home_details"), modes.map { it.key })
        assertEquals(listOf("Text only", "Automatic", "Heroes only"), modes.map { it.label })
        assertFalse(TitleArtworkMode.TextOnly.usesLogo(TitleArtworkSurface.Hero))
        assertTrue(TitleArtworkMode.WhereverAppropriate.usesLogo(TitleArtworkSurface.Featured))
        assertFalse(TitleArtworkMode.WhereverAppropriate.usesLogo(TitleArtworkSurface.Compact))
        assertTrue(TitleArtworkMode.HomeAndDetails.usesLogo(TitleArtworkSurface.Hero))
        assertFalse(TitleArtworkMode.HomeAndDetails.usesLogo(TitleArtworkSurface.Featured))
    }

    @Test
    fun speculativeStreamsRequireEnoughRemainingValidity() {
        assertTrue(isPrefetchedSourceFresh(null, 4_000, 2_000))
        assertFalse(isPrefetchedSourceFresh(null, 13_000, 2_000))
        assertFalse(isPrefetchedSourceFresh(5_000uL, 500, 1_000, wallNowMs = 4_000))
        assertTrue(isPrefetchedSourceFresh(5_001uL, 500, 1_000, wallNowMs = 4_000))
    }

    @Test
    fun mpvReportsHttpRejectionSeparatelyFromDecoding() {
        assertEquals(PlayerErrorKind.Unauthorized, MpvErrorPolicy.classify("ffmpeg: HTTP error 403 Forbidden"))
        assertEquals(PlayerErrorKind.Expired, MpvErrorPolicy.classify("ffmpeg: Server returned 410 Gone"))
        assertEquals(PlayerErrorKind.Network, MpvErrorPolicy.classify("ffmpeg: HTTP/1.1 503 Service Unavailable"))
        assertEquals(PlayerErrorKind.Unknown, MpvErrorPolicy.classify("loading failed"))
        assertEquals(PlayerErrorKind.DecoderInit, MpvErrorPolicy.classify("mediacodec: decoder initialization failed"))
    }

    @Test
    fun media3DistinguishesMalformedManifestAndDrm() {
        assertEquals(PlayerErrorKind.UnsupportedFormat, PlaybackErrorPolicy.classifyErrorKind(
            PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED,
        ))
        assertEquals(PlayerErrorKind.ProtectedMedia, PlaybackErrorPolicy.classifyErrorKind(
            PlaybackException.ERROR_CODE_DRM_LICENSE_ACQUISITION_FAILED,
        ))
    }


    @Test
    fun requestedEpisodeMustMatchUniqueKey() {
        val keys = listOf("al-5-ep-1", "al-5-ep-4-32", "al-5-ep-4-33")
        assertEquals(0, ProviderCatalog.episodeIndex(keys, null))
        assertEquals(2, ProviderCatalog.episodeIndex(keys, "al-5-ep-4-33"))
        assertEquals(null, ProviderCatalog.episodeIndex(keys, "al-5-ep-4"))
        assertEquals(null, ProviderCatalog.episodeIndex(keys + keys[0], keys[0]))
    }

    @Test
    fun legacyResumeUsesOnlyUnambiguousAniListEpisodeIdentity() {
        assertTrue(canResolveLegacyEpisode(5, 4, "al-5-ep-4"))
        assertFalse(canResolveLegacyEpisode(5, 4, "al-5-ep-4-32"))
        assertFalse(canResolveLegacyEpisode(5, 4, "al-9-ep-4"))
        assertFalse(canResolveLegacyEpisode(5, 0, "al-5-ep-0"))
    }

    @Test
    fun engineSelectorErrorClassificationAndSnapshotContractsWorkDeterministically() {
        assertEquals(
            PlayerEngineKind.Media3,
            PlaybackEngineSelector.resolveInitialEngine(PlayerEnginePreference.Auto, mpvAvailable = true),
        )
        assertEquals(
            PlayerEngineKind.LibMpv,
            PlaybackEngineSelector.resolveInitialEngine(PlayerEnginePreference.LibMpv, mpvAvailable = true),
        )
        assertEquals(
            PlayerEngineKind.Media3,
            PlaybackEngineSelector.resolveInitialEngine(PlayerEnginePreference.LibMpv, mpvAvailable = false),
        )

        assertEquals(
            PlayerErrorKind.Unauthorized,
            PlaybackErrorPolicy.classifyErrorKind(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, httpStatus = 403),
        )
        assertEquals(
            PlayerErrorKind.Expired,
            PlaybackErrorPolicy.classifyErrorKind(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, httpStatus = 410),
        )
        assertEquals(
            PlayerErrorKind.Network,
            PlaybackErrorPolicy.classifyErrorKind(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT),
        )
        assertEquals(
            PlayerErrorKind.DecoderInit,
            PlaybackErrorPolicy.classifyErrorKind(PlaybackException.ERROR_CODE_DECODER_INIT_FAILED),
        )
        assertEquals(
            PlayerErrorKind.UnsupportedFormat,
            PlaybackErrorPolicy.classifyErrorKind(PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED),
        )

        val snapshot = PlayerPlaybackSnapshot(
            qualityOptions = listOf(
                PlayerQualityOption("v1", "1080p", heightPx = 1080, bitrateBps = 4_000_000, selected = true),
                PlayerQualityOption("v2", "720p", heightPx = 720, bitrateBps = 2_000_000, selected = false),
            ),
            activeQualityLabel = "1080p",
            errorKind = PlayerErrorKind.None,
            loadingStage = "Buffering",
            isFallbackEligible = true,
        )
        assertEquals(2, snapshot.qualityOptions.size)
        assertEquals("1080p", snapshot.activeQualityLabel)
        assertEquals("Buffering", snapshot.loadingStage)
        assertTrue(snapshot.isFallbackEligible)
    }
}
