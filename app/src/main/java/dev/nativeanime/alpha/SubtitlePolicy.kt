package dev.nativeanime.alpha

import androidx.media3.common.MimeTypes
import java.util.Locale
import uniffi.native_anime_core.PlaybackSubtitleRole
import uniffi.native_anime_core.PlaybackSubtitleSelection
import uniffi.native_anime_core.PlaybackSubtitleTrack
import uniffi.native_anime_core.choosePlaybackSubtitle

internal enum class SubtitleTrackRole(val key: String, val badge: String) {
    Standard("standard", ""),
    Sdh("sdh", "CC"),
    Forced("forced", "Forced"),
    SignsAndSongs("signs", "Signs/Songs"),
}

internal data class ParsedSubtitlePreference(
    val language: String?,
    val role: SubtitleTrackRole?,
    val disabled: Boolean,
)

internal data class SubtitleResolution(
    val mimeType: String?,
    val source: String,
)

/**
 * Android subtitle format resolution and normalization shared by Media3 and libmpv.
 * Rust ranks the normalized tracks.
 */
internal object SubtitlePolicy {

    /**
     * Resolves a subtitle MIME type using the documented priority order:
     * 1. Valid declared format or MIME type
     * 2. Recognized URI path suffix
     * 3. Authorized response Content-Type header
     * 4. Bounded content inspection snippet
     */
    fun resolveMimeType(
        declaredFormat: String? = null,
        uriPath: String? = null,
        contentType: String? = null,
        contentPrefix: String? = null,
    ): SubtitleResolution {
        normalizeFormatOrMime(declaredFormat)?.let {
            return SubtitleResolution(it, "declared")
        }
        mimeFromUriPath(uriPath)?.let {
            return SubtitleResolution(it, "extension")
        }
        normalizeFormatOrMime(contentType?.substringBefore(';'))?.let {
            return SubtitleResolution(it, "content-type")
        }
        mimeFromContentPrefix(contentPrefix)?.let {
            return SubtitleResolution(it, "sniffed")
        }
        return SubtitleResolution(null, "unknown")
    }

    fun normalizeFormatOrMime(raw: String?): String? {
        val value = raw?.trim()?.lowercase(Locale.US)?.takeIf { it.isNotEmpty() } ?: return null
        return when (value) {
            "text/vtt", "vtt", "webvtt", "application/vtt" -> MimeTypes.TEXT_VTT
            "application/x-subrip", "text/srt", "application/srt", "srt", "subrip" -> MimeTypes.APPLICATION_SUBRIP
            "text/x-ssa", "text/x-ass", "text/ass", "text/ssa", "ass", "ssa", "application/x-ass", "application/x-ssa" -> MimeTypes.TEXT_SSA
            "application/ttml+xml", "text/ttml", "ttml", "dfxp", "application/xml+ttml" -> MimeTypes.APPLICATION_TTML
            else -> null
        }
    }

    fun mimeFromUriPath(rawPath: String?): String? {
        val clean = rawPath?.substringBefore('?')?.substringBefore('#')?.trim().orEmpty()
        if (clean.isEmpty()) return null
        val ext = clean.substringAfterLast('.', "").lowercase(Locale.US)
        if (ext.isEmpty() || ext.contains('/')) return null
        return normalizeFormatOrMime(ext)
    }

    fun mimeFromContentPrefix(prefix: String?): String? {
        val sample = prefix?.trimStart('\uFEFF', ' ', '\t', '\r', '\n')?.take(512).orEmpty()
        if (sample.isEmpty()) return null
        val lower = sample.lowercase(Locale.US)
        return when {
            lower.startsWith("webvtt") -> MimeTypes.TEXT_VTT
            lower.contains("[script info]") || lower.contains("[v4+ styles]") || lower.contains("[v4 styles]") ->
                MimeTypes.TEXT_SSA
            lower.startsWith("<tt") || lower.contains("<tt ") || lower.contains("http://www.w3.org/ns/ttml") ->
                MimeTypes.APPLICATION_TTML
            srtCueRegex.containsMatchIn(sample) -> MimeTypes.APPLICATION_SUBRIP
            else -> null
        }
    }

    private val srtCueRegex = Regex("""\d{2}:\d{2}:\d{2}[,]\d{3}\s*-->\s*\d{2}:\d{2}:\d{2}[,]\d{3}""")

    fun formatLabel(mimeType: String?): String = when (mimeType) {
        MimeTypes.TEXT_VTT -> "VTT"
        MimeTypes.APPLICATION_SUBRIP -> "SRT"
        MimeTypes.TEXT_SSA -> "ASS/SSA"
        MimeTypes.APPLICATION_TTML -> "TTML"
        null -> "Unknown"
        else -> mimeType.substringAfterLast('/').uppercase(Locale.US)
    }

    /**
     * Normalizes common ISO 639-1, ISO 639-2/T/B, BCP-47, and English display names
     * to a canonical lowercase 2-letter code where known.
     */
    fun normalizeLanguage(raw: String?): String? {
        val value = raw?.trim()?.lowercase(Locale.US)?.takeIf { it.isNotEmpty() } ?: return null
        val primary = value.substringBefore(':').substringBefore('-').substringBefore('_').trim()
        return when (primary) {
            "en", "eng", "english" -> "en"
            "ja", "jpn", "jp", "japanese" -> "ja"
            "es", "spa", "spanish" -> "es"
            "fr", "fra", "fre", "french" -> "fr"
            "de", "deu", "ger", "german" -> "de"
            "it", "ita", "italian" -> "it"
            "pt", "por", "portuguese" -> "pt"
            "ru", "rus", "russian" -> "ru"
            "ko", "kor", "korean" -> "ko"
            "zh", "zho", "chi", "chinese" -> "zh"
            "ar", "ara", "arabic" -> "ar"
            "hi", "hin", "hindi" -> "hi"
            "pl", "pol", "polish" -> "pl"
            "tr", "tur", "turkish" -> "tr"
            "vi", "vie", "vietnamese" -> "vi"
            "id", "ind", "indonesian" -> "id"
            "th", "tha", "thai" -> "th"
            else -> if (primary.length in 2..3 && primary.all(Char::isLetter)) primary else null
        }
    }

    fun classifyRole(label: String?, language: String? = null, forced: Boolean = false): SubtitleTrackRole {
        val combined = listOfNotNull(label, language).joinToString(" ").lowercase(Locale.US)
        return when {
            combined.contains("signs") ||
                combined.contains("songs") ||
                combined.contains("sign/song") ||
                combined.contains("signs & songs") -> SubtitleTrackRole.SignsAndSongs
            forced || combined.contains("forced") -> SubtitleTrackRole.Forced
            combined.contains("sdh") ||
                combined.contains("[cc]") ||
                Regex("""\bcc\b""").containsMatchIn(combined) ||
                combined.contains("closed caption") ||
                combined.contains("hearing impaired") -> SubtitleTrackRole.Sdh
            else -> SubtitleTrackRole.Standard
        }
    }

    fun encodePreference(
        language: String?,
        label: String? = null,
        disabled: Boolean = false,
        role: SubtitleTrackRole = classifyRole(label, language),
    ): String? {
        if (disabled) return "off"
        val normalized = normalizeLanguage(language) ?: normalizeLanguage(label) ?: return null
        return "$normalized:${role.key}"
    }

    fun decodePreference(raw: String?): ParsedSubtitlePreference {
        val trimmed = raw?.trim()?.lowercase(Locale.US).orEmpty()
        if (trimmed.isEmpty() || trimmed == "auto") {
            return ParsedSubtitlePreference(language = null, role = null, disabled = false)
        }
        if (trimmed == "off" || trimmed == "none") {
            return ParsedSubtitlePreference(language = null, role = null, disabled = true)
        }
        val langPart = trimmed.substringBefore(':')
        val rolePart = trimmed.substringAfter(':', "").takeIf { it.isNotEmpty() }
        val lang = normalizeLanguage(langPart)
        val role = rolePart?.let { key -> SubtitleTrackRole.entries.firstOrNull { it.key == key } }
        return ParsedSubtitlePreference(language = lang, role = role, disabled = false)
    }

    fun isAssOrSsaFormat(
        mimeType: String? = null,
        codecs: String? = null,
        declaredFormat: String? = null,
        uriPath: String? = null,
    ): Boolean {
        val candidates = listOfNotNull(mimeType, codecs, declaredFormat)
        for (raw in candidates) {
            val lower = raw.trim().lowercase(Locale.US)
            if (lower.isEmpty()) continue
            if (lower == MimeTypes.TEXT_SSA ||
                lower == "text/x-ass" ||
                lower == "text/ass" ||
                lower == "text/ssa" ||
                lower == "ass" ||
                lower == "ssa" ||
                lower == "application/x-ass" ||
                lower == "application/x-ssa" ||
                lower == "application/x-substation-alpha" ||
                lower == "substation" ||
                lower.contains("x-ssa") ||
                lower.contains("x-ass") ||
                lower.contains("substation")
            ) {
                return true
            }
        }
        return mimeFromUriPath(uriPath) == MimeTypes.TEXT_SSA
    }

    fun secondaryTrack(
        primary: PlayerTrackOption?,
        tracks: List<PlayerTrackOption>,
        autoSelectAss: Boolean = false,
    ): PlayerTrackOption? {
        if (primary?.subtitleRole !in listOf(SubtitleTrackRole.Standard, SubtitleTrackRole.Sdh)) return null
        val index = choosePlaybackSubtitle(
            tracks.map { track ->
                track.toNative(track.kind == PlayerTrackKind.Text && track.id != primary?.id &&
                    (autoSelectAss || !track.isAss))
            },
            normalizeLanguage(primary?.language),
            null,
            false,
            PlaybackSubtitleSelection.SECONDARY,
        )
        return index?.let { tracks[it.toInt()] }
    }

    fun explicitRoleTrack(
        tracks: List<PlayerTrackOption>,
        preference: String?,
        autoSelectAss: Boolean = false,
    ): PlayerTrackOption? {
        val pref = decodePreference(preference)
        if (pref.role == null || pref.language == null) return null
        val index = choosePlaybackSubtitle(
            tracks.map { it.toNative(it.kind == PlayerTrackKind.Text && (autoSelectAss || !it.isAss)) },
            pref.language,
            pref.role.toNative(),
            pref.disabled,
            PlaybackSubtitleSelection.EXACT_ROLE,
        )
        return index?.let { tracks[it.toInt()] }
    }

    fun languagesMatch(a: String?, b: String?): Boolean {
        val na = normalizeLanguage(a) ?: return false
        val nb = normalizeLanguage(b) ?: return false
        return na == nb
    }

    /**
     * Selects the best subtitle index for [tracks] according to preference:
     * - Returns null when [textDisabled] is true (or preference is `"off"`) or no suitable track exists.
     * - Excludes ASS/SSA tracks from automatic selection unless [autoSelectAss] is true.
     * - Matches normalized [preferredLanguage] and optional role (e.g. `"en:sdh"` vs `"en:standard"`).
     * - Legacy values like `"en"` still work, preferring Standard > SDH/CC > Forced > SignsAndSongs.
     * - When no preference is set, honors explicit `isDefault` first, otherwise falls
     *   back to English Standard/SDH if present. Never picks an arbitrary unrelated language.
     */
    fun selectPreferredIndex(
        tracks: List<ExternalPlaybackSubtitle>,
        preferredLanguage: String?,
        textDisabled: Boolean,
        autoSelectAss: Boolean = false,
    ): Int? {
        val allowedMask = tracks.map { track ->
            autoSelectAss || !isAssOrSsaFormat(
                mimeType = track.format,
                declaredFormat = track.format,
                uriPath = track.uri.lastPathSegment ?: track.uri.path,
            )
        }
        return selectPreferredTrackIndex(
            tracks = tracks.map { Triple(it.language, it.label, it.isDefault) },
            preferredLanguage = preferredLanguage,
            textDisabled = textDisabled,
            allowedMask = allowedMask,
        )
    }

    /**
     * Selects the best track option from an engine track list honoring [autoSelectAss].
     * Returns null if only ASS/SSA tracks exist and [autoSelectAss] is false.
     */
    fun selectPreferredTrackOption(
        tracks: List<PlayerTrackOption>,
        preferredLanguage: String?,
        textDisabled: Boolean,
        autoSelectAss: Boolean = false,
    ): PlayerTrackOption? {
        val parsed = decodePreference(preferredLanguage)
        val index = choosePlaybackSubtitle(
            tracks.map { it.toNative(it.kind == PlayerTrackKind.Text && (autoSelectAss || !it.isAss)) },
            parsed.language,
            parsed.role?.toNative(),
            textDisabled || parsed.disabled,
            PlaybackSubtitleSelection.PREFERRED,
        )
        return index?.let { tracks[it.toInt()] }
    }

    internal fun selectPreferredTrackIndex(
        tracks: List<Triple<String, String, Boolean>>,
        preferredLanguage: String?,
        textDisabled: Boolean,
        allowedMask: List<Boolean>? = null,
    ): Int? {
        val parsed = decodePreference(preferredLanguage)
        return choosePlaybackSubtitle(
            tracks.mapIndexed { index, (language, label, isDefault) ->
                PlaybackSubtitleTrack(
                    normalizeLanguage(language), normalizeLanguage(label), classifyRole(label, language).toNative(),
                    isDefault, allowedMask?.getOrElse(index) { true } ?: true,
                )
            },
            parsed.language,
            parsed.role?.toNative(),
            textDisabled || parsed.disabled,
            PlaybackSubtitleSelection.PREFERRED,
        )?.toInt()
    }

    private fun PlayerTrackOption.toNative(eligible: Boolean) = PlaybackSubtitleTrack(
        normalizeLanguage(language), normalizeLanguage(label), subtitleRole.toNative(), isDefault, eligible,
    )

    private fun SubtitleTrackRole.toNative() = when (this) {
        SubtitleTrackRole.Standard -> PlaybackSubtitleRole.DIALOGUE
        SubtitleTrackRole.Sdh -> PlaybackSubtitleRole.SDH
        SubtitleTrackRole.Forced -> PlaybackSubtitleRole.FORCED
        SubtitleTrackRole.SignsAndSongs -> PlaybackSubtitleRole.SIGNS
    }
}
