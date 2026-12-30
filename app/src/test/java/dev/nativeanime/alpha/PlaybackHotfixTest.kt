package dev.nativeanime.alpha

import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import uniffi.native_anime_core.AudioVariant
import uniffi.native_anime_core.ExtensionHeader
import uniffi.native_anime_core.PlaybackSource
import uniffi.native_anime_core.StreamTransport

class PlaybackHotfixTest {

    @Test
    fun mapsAuthorizedHlsAndMp4WithRefreshMetadata() {
        val hls = PlaybackSource(
            providerId = "provider.test",
            providerName = "Test Provider",
            url = "https://cdn.example/video/master.m3u8",
            transport = StreamTransport.HLS,
            audio = AudioVariant.SUB,
            serverId = "s1",
            serverName = "Main",
            quality = "1080p",
            headers = listOf(ExtensionHeader("Referer", "https://provider.example/")),
            subtitles = emptyList(),
            expiresAtMs = 9_999_999_999_999uL,
            refreshToken = "opaque-refresh-token-123",
            canRefresh = true,
        )
        val mappedHls = ExtensionSourcePolicy.mapPlaybackSource(hls)!!
        assertEquals(MimeTypes.APPLICATION_M3U8, mappedHls.mimeType)
        assertEquals("HLS", mappedHls.transportLabel)
        assertEquals(9_999_999_999_999uL, mappedHls.expiresAtMs)
        assertTrue(mappedHls.canRefresh)
        assertEquals("opaque-refresh-token-123", mappedHls.refreshToken)

        val mp4 = hls.copy(
            url = "https://cdn.example/video/episode.mp4",
            transport = StreamTransport.MP4,
            canRefresh = false,
            refreshToken = null,
        )
        val mappedMp4 = ExtensionSourcePolicy.mapPlaybackSource(mp4)!!
        assertEquals(MimeTypes.VIDEO_MP4, mappedMp4.mimeType)
        assertEquals("MP4", mappedMp4.transportLabel)
        assertFalse(mappedMp4.canRefresh)
        assertNull(mappedMp4.refreshToken)
    }

    @Test
    fun scopesSensitiveHeadersStrictlyToSameOrigin() {
        assertTrue(
            PlaybackHeaderPolicy.shouldAttachHeader(
                headerName = "Authorization",
                headerValue = "Bearer secret",
                requestScheme = "https",
                requestHost = "media.example",
                requestPort = 443,
                mediaScheme = "https",
                mediaHost = "media.example",
                mediaPort = 443,
            ),
        )
        assertFalse(
            PlaybackHeaderPolicy.shouldAttachHeader(
                headerName = "Authorization",
                headerValue = "Bearer secret",
                requestScheme = "https",
                requestHost = "cdn2.example",
                requestPort = 443,
                mediaScheme = "https",
                mediaHost = "media.example",
                mediaPort = 443,
            ),
        )
        assertFalse(
            PlaybackHeaderPolicy.shouldAttachHeader(
                headerName = "Cookie",
                headerValue = "sid=abc",
                requestScheme = "https",
                requestHost = "cdn2.example",
                requestPort = 443,
                mediaScheme = "https",
                mediaHost = "media.example",
                mediaPort = 443,
            ),
        )
        assertFalse(
            PlaybackHeaderPolicy.shouldAttachHeader(
                headerName = "X-Auth-Token",
                headerValue = "tok",
                requestScheme = "https",
                requestHost = "cdn2.example",
                requestPort = 443,
                mediaScheme = "https",
                mediaHost = "media.example",
                mediaPort = 443,
            ),
        )
    }

    @Test
    fun allowsPlaybackContextHeadersOnCrossOriginHttpsSegmentsButNotDowngradesOrSubtitles() {
        // Cross-origin HTTPS segment may receive Referer/Origin/User-Agent.
        assertTrue(
            PlaybackHeaderPolicy.shouldAttachHeader(
                headerName = "Referer",
                headerValue = "https://provider.example/",
                requestScheme = "https",
                requestHost = "cdn.other.example",
                requestPort = 443,
                mediaScheme = "https",
                mediaHost = "manifest.example",
                mediaPort = 443,
                isExternalSubtitle = false,
            ),
        )
        // Cross-origin HTTPS external subtitle must NOT receive media-context headers.
        assertFalse(
            PlaybackHeaderPolicy.shouldAttachHeader(
                headerName = "Referer",
                headerValue = "https://provider.example/",
                requestScheme = "https",
                requestHost = "subs.other.example",
                requestPort = 443,
                mediaScheme = "https",
                mediaHost = "manifest.example",
                mediaPort = 443,
                isExternalSubtitle = true,
            ),
        )
        assertFalse(
            PlaybackHeaderPolicy.shouldAttachHeader(
                headerName = "User-Agent",
                headerValue = "Still/1.0",
                requestScheme = "https",
                requestHost = "subs.other.example",
                requestPort = 443,
                mediaScheme = "https",
                mediaHost = "manifest.example",
                mediaPort = 443,
                isExternalSubtitle = true,
            ),
        )
        assertFalse(
            PlaybackHeaderPolicy.shouldAttachHeader(
                headerName = "Origin",
                headerValue = "https://provider.example",
                requestScheme = "https",
                requestHost = "subs.other.example",
                requestPort = 443,
                mediaScheme = "https",
                mediaHost = "manifest.example",
                mediaPort = 443,
                isExternalSubtitle = true,
            ),
        )
        // Explicitly authorized non-sensitive subtitle-specific header is permitted on HTTPS.
        assertTrue(
            PlaybackHeaderPolicy.shouldAttachHeader(
                headerName = "Accept-Language",
                headerValue = "en-US",
                requestScheme = "https",
                requestHost = "subs.other.example",
                requestPort = 443,
                mediaScheme = "https",
                mediaHost = "manifest.example",
                mediaPort = 443,
                isExternalSubtitle = true,
                isAuthorizedSubtitleHeader = true,
            ),
        )
        // Same-origin subtitle requests still receive valid media headers.
        assertTrue(
            PlaybackHeaderPolicy.shouldAttachHeader(
                headerName = "Referer",
                headerValue = "https://provider.example/",
                requestScheme = "https",
                requestHost = "manifest.example",
                requestPort = 443,
                mediaScheme = "https",
                mediaHost = "manifest.example",
                mediaPort = 443,
                isExternalSubtitle = true,
            ),
        )
        // Cross-origin external subtitle must NEVER receive Authorization or Cookie, even if marked authorized.
        assertFalse(
            PlaybackHeaderPolicy.shouldAttachHeader(
                headerName = "Authorization",
                headerValue = "Bearer secret",
                requestScheme = "https",
                requestHost = "subs.other.example",
                requestPort = 443,
                mediaScheme = "https",
                mediaHost = "manifest.example",
                mediaPort = 443,
                isExternalSubtitle = true,
                isAuthorizedSubtitleHeader = true,
            ),
        )
        assertFalse(
            PlaybackHeaderPolicy.shouldAttachHeader(
                headerName = "Cookie",
                headerValue = "sid=secret",
                requestScheme = "https",
                requestHost = "subs.other.example",
                requestPort = 443,
                mediaScheme = "https",
                mediaHost = "manifest.example",
                mediaPort = 443,
                isExternalSubtitle = true,
            ),
        )
        // HTTPS -> HTTP downgrade must never receive headers.
        assertFalse(
            PlaybackHeaderPolicy.shouldAttachHeader(
                headerName = "Referer",
                headerValue = "https://provider.example/",
                requestScheme = "http",
                requestHost = "manifest.example",
                requestPort = 80,
                mediaScheme = "https",
                mediaHost = "manifest.example",
                mediaPort = 443,
            ),
        )
        assertFalse(
            PlaybackHeaderPolicy.shouldAttachHeader(
                headerName = "Accept-Language",
                headerValue = "en-US",
                requestScheme = "http",
                requestHost = "subs.other.example",
                requestPort = 80,
                mediaScheme = "https",
                mediaHost = "manifest.example",
                mediaPort = 443,
                isExternalSubtitle = true,
                isAuthorizedSubtitleHeader = true,
            ),
        )
    }

    @Test
    fun selectsCompatibleEngineBasedOnHeaderSecurityContract() {
        val sensitive = mapOf("Authorization" to "Bearer secret", "Referer" to "https://provider.example/")
        val contextOnly = mapOf("Referer" to "https://provider.example/", "User-Agent" to "Still/1.0 (Android)")

        assertTrue(PlaybackHeaderPolicy.requiresOriginScopedClient(sensitive))
        assertFalse(PlaybackHeaderPolicy.requiresOriginScopedClient(contextOnly))

        assertEquals(
            PlayerEngineKind.Media3,
            PlaybackEngineSelector.resolveCompatibleEngine(PlayerEngineKind.LibMpv, true, sensitive),
        )
        assertEquals(
            PlayerEngineKind.LibMpv,
            PlaybackEngineSelector.resolveCompatibleEngine(PlayerEngineKind.LibMpv, true, contextOnly),
        )
        assertEquals(
            PlayerEngineKind.Media3,
            PlaybackEngineSelector.resolveCompatibleEngine(PlayerEngineKind.LibMpv, false, contextOnly),
        )
    }

    @Test
    fun extractsMpvSafeHeaderPropertiesWithoutSensitiveHeadersOrCommaBugs() {
        val props = PlaybackHeaderPolicy.mpvSafeHeaderProperties(
            mapOf(
                "User-Agent" to "Mozilla/5.0 (Linux; Android 14)",
                "Referer" to "https://provider.example/",
                "Origin" to "https://provider.example",
                "Accept" to "text/html,application/xhtml+xml",
                "Authorization" to "Bearer secret",
                "Cookie" to "session=xyz",
                "Host" to "evil.example",
            ),
        )
        assertEquals("Mozilla/5.0 (Linux; Android 14)", props.userAgent)
        assertEquals("https://provider.example/", props.referrer)
        assertEquals("Origin: https://provider.example", props.extraHeaderFields)
    }

    @Test
    fun detectsExpiredSourcesCorrectly() {
        assertFalse(PlaybackHeaderPolicy.isSourceExpired(null, nowMs = 1_000L))
        assertTrue(PlaybackHeaderPolicy.isSourceExpired(999uL, nowMs = 1_000L))
        assertTrue(PlaybackHeaderPolicy.isSourceExpired(1_000uL, nowMs = 1_000L))
        assertFalse(PlaybackHeaderPolicy.isSourceExpired(1_001uL, nowMs = 1_000L))
        assertTrue(PlaybackHeaderPolicy.isSourceExpired(1_050uL, nowMs = 1_000L, skewMs = 100L))
    }

    @Test
    fun classifiesHttpErrorsAccurately() {
        assertEquals(
            PlayerErrorKind.Unauthorized,
            PlaybackErrorPolicy.classifyErrorKind(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, 401),
        )
        assertEquals(
            PlayerErrorKind.Unauthorized,
            PlaybackErrorPolicy.classifyErrorKind(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, 403),
        )
        assertEquals(
            PlayerErrorKind.Expired,
            PlaybackErrorPolicy.classifyErrorKind(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, 404),
        )
        assertEquals(
            PlayerErrorKind.Expired,
            PlaybackErrorPolicy.classifyErrorKind(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, 410),
        )
        assertEquals(
            PlayerErrorKind.Network,
            PlaybackErrorPolicy.classifyErrorKind(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, 429),
        )
        assertTrue(PlaybackErrorPolicy.isPermanentHttpStatus(403))
        assertTrue(PlaybackErrorPolicy.isPermanentHttpStatus(410))
        assertFalse(PlaybackErrorPolicy.isPermanentHttpStatus(503))
    }

    @Test
    fun redactsUrlsTokensAndSensitiveHeadersInDiagnostics() {
        val redacted = PlaybackDiagnosticBuffer.redactUrl(
            "https://user:pass@cdn.example/a1b2c3d4e5f6a1b2c3d4e5f6a1b2/seg_001.ts?token=secret123&sig=abc#frag",
        )
        assertEquals("https://cdn.example/<redacted>/seg_001.ts?<redacted>", redacted)
        assertFalse(redacted.contains("secret123"))
        assertFalse(redacted.contains("user:pass"))

        assertEquals("subtitle", PlaybackDiagnosticBuffer.classifyResourceType(C.DATA_TYPE_MEDIA, C.TRACK_TYPE_TEXT))
        assertEquals("manifest", PlaybackDiagnosticBuffer.classifyResourceType(C.DATA_TYPE_MANIFEST, C.TRACK_TYPE_UNKNOWN))
        assertEquals("segment", PlaybackDiagnosticBuffer.classifyResourceType(C.DATA_TYPE_MEDIA, C.TRACK_TYPE_VIDEO))
        assertEquals("init-segment", PlaybackDiagnosticBuffer.classifyResourceType(C.DATA_TYPE_MEDIA_INITIALIZATION, C.TRACK_TYPE_VIDEO))

        val buffer = PlaybackDiagnosticBuffer()
        buffer.record(
            PlaybackDiagnosticEvent(
                timestampMs = 1L,
                stage = "load-error",
                resourceType = "segment",
                httpStatus = 403,
                redactedUrl = redacted,
                crossOrigin = true,
                detail = "Authorization: Bearer supersecret",
            ),
        )
        val report = buffer.formatReport(
            engine = PlayerEngineKind.Media3,
            errorKind = PlayerErrorKind.Unauthorized,
            errorCodeName = "ERROR_CODE_IO_BAD_HTTP_STATUS",
            httpStatus = 403,
            message = "Playback authorization failed.",
            providerId = "provider.test",
            canRefresh = false,
        )
        assertTrue(report.contains("status=403"))
        assertTrue(report.contains("type=segment"))
        assertTrue(report.contains("crossOrigin=true"))
        assertFalse(report.contains("supersecret"))
        assertFalse(report.contains("secret123"))
    }

    @Test
    fun mpvEventIdsMatchLibmpvClientHeader() {
        assertEquals(0, `is`.xyz.mpv.MPV.mpvEvent.MPV_EVENT_NONE)
        assertEquals(1, `is`.xyz.mpv.MPV.mpvEvent.MPV_EVENT_SHUTDOWN)
        assertEquals(2, `is`.xyz.mpv.MPV.mpvEvent.MPV_EVENT_LOG_MESSAGE)
        assertEquals(6, `is`.xyz.mpv.MPV.mpvEvent.MPV_EVENT_START_FILE)
        assertEquals(7, `is`.xyz.mpv.MPV.mpvEvent.MPV_EVENT_END_FILE)
        assertEquals(8, `is`.xyz.mpv.MPV.mpvEvent.MPV_EVENT_FILE_LOADED)
        assertEquals(17, `is`.xyz.mpv.MPV.mpvEvent.MPV_EVENT_VIDEO_RECONFIG)
        assertEquals(18, `is`.xyz.mpv.MPV.mpvEvent.MPV_EVENT_AUDIO_RECONFIG)
        assertEquals(20, `is`.xyz.mpv.MPV.mpvEvent.MPV_EVENT_SEEK)
        assertEquals(21, `is`.xyz.mpv.MPV.mpvEvent.MPV_EVENT_PLAYBACK_RESTART)
        assertEquals(22, `is`.xyz.mpv.MPV.mpvEvent.MPV_EVENT_PROPERTY_CHANGE)
    }

    @Test
    fun preservesSubtitleTrackFormatAndRolePolicy() {
        val sub = uniffi.native_anime_core.SubtitleTrack(
            url = "https://cdn.example/subs/en-cc",
            language = "en",
            label = "English [CC]",
            isDefault = false,
            format = "text/vtt",
        )
        assertEquals("text/vtt", sub.format)
        assertEquals("en", sub.language)
        assertEquals("English [CC]", sub.label)
        assertEquals(SubtitleTrackRole.Sdh, SubtitlePolicy.classifyRole(sub.label, sub.language))
        val resolved = SubtitlePolicy.resolveMimeType(declaredFormat = sub.format, uriPath = "/subs/en-cc")
        assertEquals(MimeTypes.TEXT_VTT, resolved.mimeType)
        assertEquals("declared", resolved.source)
    }

    @Test
    fun subtitleRolePreferenceRoundTripAndSelection() {
        assertEquals("en:standard", SubtitlePolicy.encodePreference("en", "English"))
        assertEquals("en:sdh", SubtitlePolicy.encodePreference("eng", "English [CC]"))
        assertEquals("en:signs", SubtitlePolicy.encodePreference("en", "English Signs & Songs"))
        assertEquals("en:forced", SubtitlePolicy.encodePreference("en", "English Forced"))
        assertEquals("off", SubtitlePolicy.encodePreference("en", "English", disabled = true))

        val tracks = listOf(
            Triple("en", "English", true),
            Triple("en", "English [CC]", false),
            Triple("en", "English Signs & Songs", false),
        )
        assertEquals(1, SubtitlePolicy.selectPreferredTrackIndex(tracks, "en:sdh", textDisabled = false))
        assertEquals(0, SubtitlePolicy.selectPreferredTrackIndex(tracks, "en:standard", textDisabled = false))
        assertEquals(2, SubtitlePolicy.selectPreferredTrackIndex(tracks, "en:signs", textDisabled = false))
        // Legacy code without role still works and prefers Standard.
        assertEquals(0, SubtitlePolicy.selectPreferredTrackIndex(tracks, "en", textDisabled = false))
        // Explicit "off" disables selection even if textDisabled flag is false.
        assertNull(SubtitlePolicy.selectPreferredTrackIndex(tracks, "off", textDisabled = false))
    }

    @Test
    fun mpvCaBundleExportProducesValidPem() {
        val tempDir = kotlin.io.path.createTempDirectory("mpv-ca-test").toFile()
        try {
            val pemFile = MpvCaBundleExporter.export(tempDir, fingerprint = "test-fp-1")
            org.junit.Assert.assertNotNull(pemFile)
            val content = pemFile!!.readText(Charsets.UTF_8)
            assertTrue(content.contains("-----BEGIN CERTIFICATE-----"))
            assertTrue(content.contains("-----END CERTIFICATE-----"))
            // Re-calling with same fingerprint reuses the existing file.
            val cached = MpvCaBundleExporter.export(tempDir, fingerprint = "test-fp-1")
            assertEquals(pemFile.absolutePath, cached?.absolutePath)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun decodePreferenceExtractsPlainLanguageAndOffState() {
        val sdh = SubtitlePolicy.decodePreference("en:sdh")
        assertEquals("en", sdh.language)
        assertFalse(sdh.disabled)

        val off = SubtitlePolicy.decodePreference("off")
        assertTrue(off.disabled)
        assertNull(off.language)
    }
}
