package dev.nativeanime.alpha

import android.net.Uri
import androidx.media3.common.MimeTypes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SubtitlePolicyTest {

    @Test
    fun explicitForcedRoleAndSecondarySignsUseTrackMetadata() {
        val dialogue = PlayerTrackOption("Text:1", PlayerTrackKind.Text, "Dialogue", "en", true)
        val forced = dialogue.copy(id = "Text:2", selected = false,
            subtitleRole = SubtitlePolicy.classifyRole("English", forced = true))
        val japanese = forced.copy(id = "Text:3", language = "ja")
        val signs = forced.copy(id = "Text:4", subtitleRole = SubtitleTrackRole.SignsAndSongs)
        val tracks = listOf(dialogue, japanese, forced, signs)
        assertEquals(forced, SubtitlePolicy.explicitRoleTrack(tracks, "en:forced"))
        assertEquals(signs, SubtitlePolicy.secondaryTrack(dialogue, tracks))
        assertNull(SubtitlePolicy.secondaryTrack(forced, tracks))
        assertNull(SubtitlePolicy.explicitRoleTrack(tracks, "off"))
    }


    @Test
    fun resolvesDeclaredFormatsAndOverridesMisleadingSuffix() {
        val vtt = SubtitlePolicy.resolveMimeType(declaredFormat = "text/vtt", uriPath = "/sub/track.txt")
        assertEquals(MimeTypes.TEXT_VTT, vtt.mimeType)
        assertEquals("declared", vtt.source)

        val srt = SubtitlePolicy.resolveMimeType(declaredFormat = "srt", uriPath = "/sub/extensionless")
        assertEquals(MimeTypes.APPLICATION_SUBRIP, srt.mimeType)
        assertEquals("declared", srt.source)

        val ass = SubtitlePolicy.resolveMimeType(declaredFormat = "ass", uriPath = "/sub/track.vtt")
        assertEquals(MimeTypes.TEXT_SSA, ass.mimeType)
        assertEquals("declared", ass.source)

        val ttml = SubtitlePolicy.resolveMimeType(declaredFormat = "application/ttml+xml", uriPath = "/sub/noext")
        assertEquals(MimeTypes.APPLICATION_TTML, ttml.mimeType)
        assertEquals("declared", ttml.source)
    }

    @Test
    fun fallsBackToUriSuffixContentTypeAndContentPrefix() {
        assertEquals(
            MimeTypes.TEXT_VTT,
            SubtitlePolicy.resolveMimeType(uriPath = "/subs/ep1.vtt?token=abc").mimeType,
        )
        assertEquals(
            MimeTypes.APPLICATION_SUBRIP,
            SubtitlePolicy.resolveMimeType(uriPath = "/subs/ep1.srt").mimeType,
        )
        assertEquals(
            MimeTypes.TEXT_SSA,
            SubtitlePolicy.resolveMimeType(uriPath = "/subs/ep1.ass").mimeType,
        )
        assertEquals(
            MimeTypes.APPLICATION_TTML,
            SubtitlePolicy.resolveMimeType(uriPath = "/subs/ep1.ttml").mimeType,
        )

        val byHeader = SubtitlePolicy.resolveMimeType(
            uriPath = "/subs/stream",
            contentType = "text/vtt; charset=utf-8",
        )
        assertEquals(MimeTypes.TEXT_VTT, byHeader.mimeType)
        assertEquals("content-type", byHeader.source)

        val sniffVtt = SubtitlePolicy.resolveMimeType(
            uriPath = "/subs/stream",
            contentPrefix = "\uFEFFWEBVTT\n\n00:00:01.000 --> 00:00:02.000\nHello",
        )
        assertEquals(MimeTypes.TEXT_VTT, sniffVtt.mimeType)
        assertEquals("sniffed", sniffVtt.source)

        val sniffAss = SubtitlePolicy.resolveMimeType(
            uriPath = "/subs/stream",
            contentPrefix = "[Script Info]\nTitle: Episode 1\n",
        )
        assertEquals(MimeTypes.TEXT_SSA, sniffAss.mimeType)

        val sniffSrt = SubtitlePolicy.resolveMimeType(
            uriPath = "/subs/stream",
            contentPrefix = "1\n00:00:01,000 --> 00:00:03,000\nHello world\n",
        )
        assertEquals(MimeTypes.APPLICATION_SUBRIP, sniffSrt.mimeType)

        val sniffTtml = SubtitlePolicy.resolveMimeType(
            uriPath = "/subs/stream",
            contentPrefix = "<tt xmlns=\"http://www.w3.org/ns/ttml\"><body></body></tt>",
        )
        assertEquals(MimeTypes.APPLICATION_TTML, sniffTtml.mimeType)

        val unknown = SubtitlePolicy.resolveMimeType(uriPath = "/subs/unknown-blob")
        assertNull(unknown.mimeType)
        assertEquals("unknown", unknown.source)
    }

    @Test
    fun normalizesLanguagesAndClassifiesTrackRoles() {
        assertEquals("en", SubtitlePolicy.normalizeLanguage("en"))
        assertEquals("en", SubtitlePolicy.normalizeLanguage("eng"))
        assertEquals("en", SubtitlePolicy.normalizeLanguage("en-US"))
        assertEquals("en", SubtitlePolicy.normalizeLanguage("English"))
        assertEquals("ja", SubtitlePolicy.normalizeLanguage("ja"))
        assertEquals("ja", SubtitlePolicy.normalizeLanguage("jpn"))
        assertEquals("ja", SubtitlePolicy.normalizeLanguage("ja-JP"))
        assertEquals("ja", SubtitlePolicy.normalizeLanguage("Japanese"))
        assertTrue(SubtitlePolicy.languagesMatch("en-US", "English"))
        assertTrue(SubtitlePolicy.languagesMatch("jpn", "ja-JP"))

        assertEquals(SubtitleTrackRole.Standard, SubtitlePolicy.classifyRole("English", "en"))
        assertEquals(SubtitleTrackRole.Sdh, SubtitlePolicy.classifyRole("English (CC)", "en"))
        assertEquals(SubtitleTrackRole.Sdh, SubtitlePolicy.classifyRole("English SDH", "en"))
        assertEquals(SubtitleTrackRole.SignsAndSongs, SubtitlePolicy.classifyRole("English - Signs & Songs", "en"))
        assertEquals(SubtitleTrackRole.Forced, SubtitlePolicy.classifyRole("English Forced", "en"))
    }

    @Test
    fun selectsPreferredTrackAndRespectsOffPreference() {
        val tracks = listOf(
            Triple("ja", "Japanese", false),
            Triple("en-US", "English - Signs & Songs", false),
            Triple("eng", "English (CC)", false),
            Triple("English", "English", false),
        )
        assertNull(SubtitlePolicy.selectPreferredTrackIndex(tracks, preferredLanguage = "en", textDisabled = true))
        assertEquals(3, SubtitlePolicy.selectPreferredTrackIndex(tracks, preferredLanguage = "en", textDisabled = false))
        assertEquals(0, SubtitlePolicy.selectPreferredTrackIndex(tracks, preferredLanguage = "jpn", textDisabled = false))

        // Should fall back to English Standard when no preference is set.
        assertEquals(3, SubtitlePolicy.selectPreferredTrackIndex(tracks, preferredLanguage = null, textDisabled = false))

        // When preferred language is explicitly requested and absent, return null.
        // When no preference is set, fall back to the only available track rather than leaving zero subtitles.
        val onlySpanish = listOf(Triple("es", "Spanish", false))
        assertNull(SubtitlePolicy.selectPreferredTrackIndex(onlySpanish, preferredLanguage = "en", textDisabled = false))
        assertEquals(0, SubtitlePolicy.selectPreferredTrackIndex(onlySpanish, preferredLanguage = null, textDisabled = false))
    }

    @Test
    fun delegatesRoleWordBoundaryAndFragmentAssDetectionToRust() {
        assertEquals(SubtitleTrackRole.Standard, SubtitlePolicy.classifyRole("English Accessible", "en"))
        assertEquals(SubtitleTrackRole.Standard, SubtitlePolicy.classifyRole("English Accent", "en"))
        assertEquals(SubtitleTrackRole.Sdh, SubtitlePolicy.classifyRole("English (CC)", "en"))
        assertTrue(SubtitlePolicy.isAssOrSsaFormat(uriPath = "/subs/ep1.ssa#main"))
        assertTrue(SubtitlePolicy.isAssOrSsaFormat(uriPath = "/subs/ep1.ass?sig=1#top"))
        assertEquals(false, SubtitlePolicy.isAssOrSsaFormat(mimeType = MimeTypes.TEXT_VTT))
    }

    @Test
    fun sniffsLargeCommentPreambleAndDecodesUtf16Boms() {
        val padding = "; " + "x".repeat(900) + "\n"
        val assContent = "$padding[Script Info]\nTitle: Long Preamble\n"
        assertEquals(
            MimeTypes.TEXT_SSA,
            SubtitlePolicy.resolveMimeType(contentPrefix = assContent).mimeType,
        )

        val utf16Le = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) +
            "[Script Info]\n".toByteArray(Charsets.UTF_16LE)
        val utf16Be = byteArrayOf(0xFE.toByte(), 0xFF.toByte()) +
            "WEBVTT\n".toByteArray(Charsets.UTF_16BE)
        val utf8 = "1\n00:00:01,000 --> 00:00:02,000\nHi\n".toByteArray(Charsets.UTF_8)

        assertEquals(MimeTypes.TEXT_SSA, SubtitlePolicy.mimeFromContentPrefix(SubtitleProbes.decodeSubtitlePrefix(utf16Le)))
        assertEquals(MimeTypes.TEXT_VTT, SubtitlePolicy.mimeFromContentPrefix(SubtitleProbes.decodeSubtitlePrefix(utf16Be)))
        assertEquals(MimeTypes.APPLICATION_SUBRIP, SubtitlePolicy.mimeFromContentPrefix(SubtitleProbes.decodeSubtitlePrefix(utf8)))
    }

    @Test
    fun manualAssSelectionDoesNotPersistWhenAutoSelectAssIsDisabled() {
        assertEquals(false, uniffi.native_anime_core.shouldPersistSubtitleSelection(true, false))
        assertTrue(uniffi.native_anime_core.shouldPersistSubtitleSelection(true, true))
        assertTrue(uniffi.native_anime_core.shouldPersistSubtitleSelection(false, false))
    }
}
