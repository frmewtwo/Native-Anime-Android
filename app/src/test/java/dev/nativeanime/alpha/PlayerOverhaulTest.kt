package dev.nativeanime.alpha

import androidx.compose.ui.unit.dp
import androidx.media3.common.MimeTypes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerOverhaulTest {

    @Test
    fun symmetricalLandscapeHudInsetsEliminateCutoutCenterDrift() {
        // Reproduces 1536x691 phone with asymmetric 68px (~26dp) left camera cutout and 0px right cutout.
        val insets = computeSymmetricalLandscapeHudInsets(
            leftInsetDp = 26.dp,
            rightInsetDp = 0.dp,
            topInsetDp = 0.dp,
            bottomInsetDp = 12.dp,
            baseEdgePaddingDp = 16.dp,
        )
        assertEquals(42.dp, insets.horizontalDp)
        assertEquals(0.dp, insets.topDp)
        assertEquals(12.dp, insets.bottomDp)

        val stageWidthDp = 580.dp
        val hudCenterDp = (insets.horizontalDp + (stageWidthDp - insets.horizontalDp)) / 2f
        val videoCenterDp = stageWidthDp / 2f
        assertEquals(videoCenterDp.value, hudCenterDp.value, 0.001f)
    }

    @Test
    fun symmetricalLandscapeHudInsetsHandleBothRotationsEqually() {
        val rot90 = computeSymmetricalLandscapeHudInsets(32.dp, 0.dp, 0.dp, 10.dp, 16.dp)
        val rot270 = computeSymmetricalLandscapeHudInsets(0.dp, 32.dp, 0.dp, 10.dp, 16.dp)
        assertEquals(rot90, rot270)
    }

    @Test
    fun engineLabelsUseSpyouMpv() {
        assertEquals("Spyou-MPV", PlayerEnginePreference.LibMpv.label)
        assertEquals("Spyou-MPV", PlayerEngineKind.LibMpv.label)
    }

    @Test
    fun subtitleDefaultsDisableAutoAssAndEnableAssStyleOverrides() {
        val defaults = SubtitleStyleConfig()
        assertFalse(defaults.autoSelectAssSubtitles)
        assertTrue(defaults.overrideAssStyles)
        assertFalse(defaults.autoPairForcedSigns)
        assertEquals(SubtitleFontPreset.Default, defaults.font)
    }

    @Test
    fun mpvSubtitleStylePolicyAppliesFullOverrideWhenEnabledAndRestoresAuthoredWhenDisabled() {
        val styled = SubtitleStyleConfig(
            font = SubtitleFontPreset.PlusJakarta,
            color = SubtitleColorPreset.Yellow,
            edge = SubtitleEdgePreset.Both,
            fontScale = 1.3f,
            boxOpacity = 0.5f,
            bottomMargin = 0.12f,
            overrideAssStyles = true,
            delayMs = 250,
        )
        val overridePlan = MpvSubtitleStylePolicy.buildProperties(styled, subPos = resolveMpvSubPos(styled.bottomMargin))
        val overrideStrings = overridePlan.stringProperties.toMap()
        val forcedDoubles = overridePlan.doubleProperties.toMap()

        assertEquals("strip", overridePlan.overrideMode)
        assertEquals("strip", overrideStrings["sub-ass-override"])
        assertEquals("strip", overrideStrings["secondary-sub-ass-override"])
        assertEquals("", overrideStrings["sub-ass-style-overrides"])
        assertEquals("Plus Jakarta Sans", overrideStrings["sub-font"])
        assertEquals(SubtitleColorPreset.Yellow.mpvColorHex, overrideStrings["sub-color"])
        assertEquals("#FF000000", overrideStrings["sub-outline-color"])
        assertNull(overrideStrings["sub-shadow-color"])
        assertEquals("background-box", overrideStrings["sub-border-style"])
        assertEquals("no", overrideStrings["blend-subtitles"])
        assertEquals("no", overrideStrings["sub-bold"])
        assertEquals("no", overrideStrings["sub-italic"])
        assertEquals("no", overrideStrings["sub-gray"])
        assertEquals("88", overrideStrings["sub-pos"])
        assertEquals("0", overrideStrings["sub-margin-y"])
        assertEquals("yes", overrideStrings["sub-scale-by-window"])
        assertEquals("yes", overrideStrings["sub-scale-with-window"])
        assertEquals("yes", overrideStrings["sub-ass-scale-with-window"])
        assertEquals("yes", overrideStrings["sub-use-margins"])
        assertEquals("no", overrideStrings["sub-ass-force-margins"])
        assertEquals(1.3, forcedDoubles["sub-scale"]!!, 0.001)
        assertEquals(0.0, forcedDoubles["sub-outline-size"]!!, 0.001)
        assertEquals(4.0, forcedDoubles["sub-shadow-offset"]!!, 0.001)
        assertEquals(0.0, forcedDoubles["sub-spacing"]!!, 0.001)
        assertEquals(0.25, forcedDoubles["sub-delay"]!!, 0.001)

        val authoredPlan = MpvSubtitleStylePolicy.buildProperties(styled.copy(overrideAssStyles = false), subPos = 94)
        val authoredStrings = authoredPlan.stringProperties.toMap()
        assertEquals("no", authoredPlan.overrideMode)
        assertEquals("no", authoredStrings["sub-ass-override"])
        assertEquals("no", authoredStrings["secondary-sub-ass-override"])
        assertEquals("", authoredStrings["sub-ass-style-overrides"])
    }

    @Test
    fun mpvEdgePresetsUseBalancedOutlineAndShadowWithoutAliasCollision() {
        val drop = MpvSubtitleStylePolicy.buildProperties(SubtitleStyleConfig(edge = SubtitleEdgePreset.DropShadow), 94)
        assertEquals(0.0, drop.outlineSize, 0.001)
        assertEquals(1.5, drop.shadowOffset, 0.001)
        assertEquals("#80000000", drop.backColorHex)

        val outline = MpvSubtitleStylePolicy.buildProperties(SubtitleStyleConfig(edge = SubtitleEdgePreset.Outline), 94)
        assertEquals(1.5, outline.outlineSize, 0.001)
        assertEquals(0.0, outline.shadowOffset, 0.001)
        assertEquals("#00000000", outline.backColorHex)

        val both = MpvSubtitleStylePolicy.buildProperties(SubtitleStyleConfig(edge = SubtitleEdgePreset.Both), 94)
        assertEquals(1.5, both.outlineSize, 0.001)
        assertEquals(1.2, both.shadowOffset, 0.001)
        assertEquals("#70000000", both.backColorHex)

        val none = MpvSubtitleStylePolicy.buildProperties(SubtitleStyleConfig(edge = SubtitleEdgePreset.None, boxOpacity = 0f), 94)
        assertEquals(0.0, none.outlineSize, 0.001)
        assertEquals(0.0, none.shadowOffset, 0.001)
        assertEquals("#00000000", none.backColorHex)
        assertFalse(none.stringProperties.any { it.first == "sub-shadow-color" })
    }

    @Test
    fun mpvColorEquivalenceAndFontsConfEscapePaths() {
        assertTrue(MpvSubtitleStylePolicy.colorsEquivalent("#FFFFFFFF", "#FFFFFF"))
        assertTrue(MpvSubtitleStylePolicy.colorsEquivalent("1.0/1.0/1.0/1.0", "#FFFFFFFF"))
        assertFalse(MpvSubtitleStylePolicy.colorsEquivalent("#80FFFFFF", "#FFFFFFFF"))

        val conf = MpvSubtitleFontExporter.buildFontsConf("/tmp/a&b<fonts>", "/tmp/fc-cache")
        assertTrue(conf.contains("<dir>/system/fonts/</dir>"))
        assertTrue(conf.contains("<dir>/tmp/a&amp;b&lt;fonts&gt;</dir>"))
        assertTrue(conf.contains("<family>Roboto</family>"))
        assertTrue(conf.contains("<cachedir>/tmp/fc-cache</cachedir>"))
    }

    @Test
    fun overrideAssAndAutoSelectAssRemainIndependent() {
        val assOnly = listOf(
            PlayerTrackOption(
                id = "Text:1",
                kind = PlayerTrackKind.Text,
                label = "English (ASS)",
                language = "en",
                selected = false,
                isDefault = true,
                mimeType = MimeTypes.TEXT_SSA,
                isAss = true,
            ),
        )
        val defaults = SubtitleStyleConfig()
        assertTrue(defaults.overrideAssStyles)
        assertFalse(defaults.autoSelectAssSubtitles)
        // ASS styling override stays independent of selection; ASS-only streams select ASS as fallback.
        assertEquals(
            "Text:1",
            SubtitlePolicy.selectPreferredTrackOption(
                tracks = assOnly,
                preferredLanguage = "en:standard",
                textDisabled = false,
                autoSelectAss = defaults.autoSelectAssSubtitles,
            )?.id,
        )
        assertNull(
            SubtitlePolicy.selectPreferredTrackOption(
                tracks = assOnly,
                preferredLanguage = "en:standard",
                textDisabled = true,
                autoSelectAss = defaults.autoSelectAssSubtitles,
            ),
        )
    }

    @Test
    fun detectsAssAndSsaFormatsIncludingWrappedMedia3Cues() {
        assertTrue(SubtitlePolicy.isAssOrSsaFormat(mimeType = MimeTypes.TEXT_SSA))
        assertTrue(SubtitlePolicy.isAssOrSsaFormat(mimeType = MimeTypes.APPLICATION_MEDIA3_CUES, codecs = MimeTypes.TEXT_SSA))
        assertTrue(SubtitlePolicy.isAssOrSsaFormat(codecs = "ass"))
        assertTrue(SubtitlePolicy.isAssOrSsaFormat(codecs = "ssa"))
        assertTrue(SubtitlePolicy.isAssOrSsaFormat(declaredFormat = "application/x-substation-alpha"))
        assertTrue(SubtitlePolicy.isAssOrSsaFormat(uriPath = "/subs/ep1.ass"))
        assertTrue(SubtitlePolicy.isAssOrSsaFormat(uriPath = "/subs/ep1.ssa?token=abc"))
        assertFalse(SubtitlePolicy.isAssOrSsaFormat(mimeType = MimeTypes.TEXT_VTT))
        assertFalse(SubtitlePolicy.isAssOrSsaFormat(mimeType = MimeTypes.APPLICATION_SUBRIP))
        assertFalse(SubtitlePolicy.isAssOrSsaFormat(uriPath = "/subs/ep1.vtt"))
    }

    @Test
    fun autoSelectAssFalseFallsBackToAssWhenOnlyTrack() {
        val assOnly = listOf(
            PlayerTrackOption(
                id = "Text:1",
                kind = PlayerTrackKind.Text,
                label = "English",
                language = "en",
                selected = false,
                isDefault = true,
                mimeType = MimeTypes.TEXT_SSA,
                isAss = true,
            ),
        )
        assertEquals(
            "Text:1",
            SubtitlePolicy.selectPreferredTrackOption(
                tracks = assOnly,
                preferredLanguage = "en:standard",
                textDisabled = false,
                autoSelectAss = false,
            )?.id,
        )
        assertEquals(
            "Text:1",
            SubtitlePolicy.selectPreferredTrackOption(
                tracks = assOnly,
                preferredLanguage = "en:standard",
                textDisabled = false,
                autoSelectAss = true,
            )?.id,
        )
        assertNull(
            SubtitlePolicy.selectPreferredTrackOption(
                tracks = assOnly,
                preferredLanguage = "en:standard",
                textDisabled = true,
                autoSelectAss = true,
            ),
        )
    }

    @Test
    fun mixedTracksPickSrtOrVttOverDefaultAssWhenAutoAssDisabled() {
        val mixed = listOf(
            PlayerTrackOption(
                id = "Text:1",
                kind = PlayerTrackKind.Text,
                label = "English (ASS)",
                language = "en",
                selected = false,
                isDefault = true,
                mimeType = MimeTypes.TEXT_SSA,
                isAss = true,
            ),
            PlayerTrackOption(
                id = "Text:2",
                kind = PlayerTrackKind.Text,
                label = "English (VTT)",
                language = "en",
                selected = false,
                isDefault = false,
                mimeType = MimeTypes.TEXT_VTT,
                isAss = false,
            ),
        )
        val chosen = SubtitlePolicy.selectPreferredTrackOption(
            tracks = mixed,
            preferredLanguage = null,
            textDisabled = false,
            autoSelectAss = false,
        )
        assertEquals("Text:2", chosen?.id)
    }

    @Test
    fun forcedSignsPairingFallsBackToAssSignsAndPrefersNonAss() {
        val primary = PlayerTrackOption(
            id = "Text:1",
            kind = PlayerTrackKind.Text,
            label = "English",
            language = "en",
            selected = true,
            subtitleRole = SubtitleTrackRole.Standard,
            isAss = false,
        )
        val assSigns = PlayerTrackOption(
            id = "Text:2",
            kind = PlayerTrackKind.Text,
            label = "English Signs & Songs",
            language = "en",
            selected = false,
            subtitleRole = SubtitleTrackRole.SignsAndSongs,
            isAss = true,
        )
        val vttSigns = PlayerTrackOption(
            id = "Text:3",
            kind = PlayerTrackKind.Text,
            label = "English Signs & Songs (VTT)",
            language = "en",
            selected = false,
            subtitleRole = SubtitleTrackRole.SignsAndSongs,
            isAss = false,
        )
        assertEquals("Text:2", SubtitlePolicy.secondaryTrack(primary, listOf(primary, assSigns), autoSelectAss = false)?.id)
        assertEquals("Text:3", SubtitlePolicy.secondaryTrack(primary, listOf(primary, assSigns, vttSigns), autoSelectAss = false)?.id)
        assertEquals("Text:2", SubtitlePolicy.secondaryTrack(primary, listOf(primary, assSigns), autoSelectAss = true)?.id)
    }

    @Test
    fun crossOriginAuthorizedSubtitleHeadersAllowContextAndBlockCredentialsOrCustom() {
        assertTrue(
            PlaybackHeaderPolicy.shouldAttachHeader(
                headerName = "Referer",
                headerValue = "https://megaplay.buzz/",
                requestScheme = "https",
                requestHost = "subs.cdn.example",
                requestPort = 443,
                mediaScheme = "https",
                mediaHost = "video.cdn.example",
                mediaPort = 443,
                isExternalSubtitle = true,
                isAuthorizedSubtitleHeader = true,
            ),
        )
        assertTrue(
            PlaybackHeaderPolicy.shouldAttachHeader(
                headerName = "User-Agent",
                headerValue = "Mozilla/5.0",
                requestScheme = "https",
                requestHost = "subs.cdn.example",
                requestPort = 443,
                mediaScheme = "https",
                mediaHost = "video.cdn.example",
                mediaPort = 443,
                isExternalSubtitle = true,
                isAuthorizedSubtitleHeader = true,
            ),
        )
        assertFalse(
            PlaybackHeaderPolicy.shouldAttachHeader(
                headerName = "X-Custom-Header",
                headerValue = "value",
                requestScheme = "https",
                requestHost = "subs.cdn.example",
                requestPort = 443,
                mediaScheme = "https",
                mediaHost = "video.cdn.example",
                mediaPort = 443,
                isExternalSubtitle = true,
                isAuthorizedSubtitleHeader = true,
            ),
        )
    }
}
