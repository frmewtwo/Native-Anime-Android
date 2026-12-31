package dev.nativeanime.alpha

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/**
 * Shared cross-module contracts owned by Supervisor (Hydrogen High).
 * Implementation agents read/consume these types without modifying this file.
 */

internal enum class StillThemeMode(val key: String, val label: String) {
    StillDark("still_dark", "Still Dark"),
    Amoled("amoled", "AMOLED"),
    Light("light", "Light"),
    System("system", "System"),
}

internal enum class StillSurfaceSource(val key: String, val label: String) {
    StillOriginal("still_original", "Curated"),
    MaterialYou("material_you", "Material You"),
}

internal enum class StillAccentSource(val key: String, val label: String) {
    StillMint("mint", "Mint"),
    MaterialYou("material_you", "Material You"),
    Preset("preset", "Palette"),
    Custom("custom", "Custom"),
}

internal enum class StillAccentPreset(
    val key: String,
    val label: String,
    val colorArgb: Long,
    val secondaryDarkArgb: Long = colorArgb,
    val tertiaryDarkArgb: Long = colorArgb,
) {
    Periwinkle("periwinkle", "Periwinkle", 0xFFC9BFFFL, 0xFFE9B8D6L, 0xFFB6C9F0L),
    Sakura("sakura", "Sakura", 0xFFFFB4CBL, 0xFFDDC1F0L, 0xFFFFD5B5L),
    Apricot("apricot", "Apricot", 0xFFFFB59CL, 0xFFF4D3A1L, 0xFFD8BFD8L),
    Ocean("ocean", "Ocean", 0xFFAACBFFL, 0xFFB5E2E5L, 0xFFD1BFFFL),
    Matcha("matcha", "Matcha", 0xFFC1DDA4L, 0xFFF1D0A2L, 0xFFB8D7D2L),
    Mint("mint", "Mint", 0xFFC4E7DEL, 0xFFB8D8D8L, 0xFFD4C4E7L),
    // Legacy aliases preserved for backwards compatibility with saved preferences
    Lavender("lavender", "Periwinkle", 0xFFC9BFFFL, 0xFFE9B8D6L, 0xFFB6C9F0L),
    OceanBlue("ocean_blue", "Ocean", 0xFFAACBFFL, 0xFFB5E2E5L, 0xFFD1BFFFL),
    Rose("rose", "Sakura", 0xFFFFB4CBL, 0xFFDDC1F0L, 0xFFFFD5B5L),
    Amber("amber", "Apricot", 0xFFFFB59CL, 0xFFF4D3A1L, 0xFFD8BFD8L),
    Neutral("neutral", "Neutral", 0xFFD6D3E0L, 0xFFCFC8D8L, 0xFFD8CFC8L),
}

internal enum class PosterLayoutMode(val key: String, val label: String) {
    Portrait("portrait", "Portrait"),
    Landscape("landscape", "Landscape"),
}

@Immutable
internal data class MetadataBadgePrefs(
    val showRatings: Boolean = true,
    val showCertifications: Boolean = true,
    val showEpisodeCounts: Boolean = true,
    val showGenres: Boolean = true,
    val showStatus: Boolean = true,
    val showFormat: Boolean = true,
    val showYear: Boolean = true,
)

@Immutable
internal data class PlayerInfoBadgePrefs(
    val showQuality: Boolean = true,
    val showCodec: Boolean = true,
    val showAudio: Boolean = true,
    val showEngine: Boolean = true,
    val showProvider: Boolean = true,
)

@Immutable
internal data class StillThemeConfig(
    val mode: StillThemeMode = StillThemeMode.System,
    val surfaceSource: StillSurfaceSource = StillSurfaceSource.MaterialYou,
    val accentSource: StillAccentSource = StillAccentSource.MaterialYou,
    val accentPreset: StillAccentPreset = StillAccentPreset.Periwinkle,
    val customAccentArgb: Long = 0xFFC9BFFFL,
    val blurEnabled: Boolean = false,
    val blurIntensity: Float = 0f,
    val ambientGlow: Boolean = false,
    val expressiveMotion: Boolean = true,
    val hapticsEnabled: Boolean = true,
    val fontPreset: dev.nativeanime.alpha.ui.theme.StillFontPreset = dev.nativeanime.alpha.ui.theme.StillFontPreset.Expressive,
    val motionPreference: dev.nativeanime.alpha.ui.motion.StillMotionPreference = dev.nativeanime.alpha.ui.motion.StillMotionPreference.Expressive,
    val titleArtworkMode: TitleArtworkMode = TitleArtworkMode.WhereverAppropriate,
    val posterLayout: PosterLayoutMode = PosterLayoutMode.Portrait,
    val badgePrefs: MetadataBadgePrefs = MetadataBadgePrefs(),
)

@Immutable
internal data class StillPalette(
    val background: Color,
    val surface: Color,
    val surfaceHigh: Color,
    val surfaceHighest: Color,
    val border: Color,
    val borderStrong: Color,
    val ink: Color,
    val muted: Color,
    val subtle: Color,
    val accent: Color,
    val accentDim: Color,
    val onAccent: Color,
    val secondaryButton: Color,
    val error: Color,
    val errorContainer: Color,
    val scrim: Color,
    val navCapsuleBg: Color,
    val navCapsuleFallbackBg: Color,
    val navInactiveInk: Color,
    val sheetBg: Color,
    val sheetFallbackBg: Color,
    val sheetHandle: Color,
    val isDark: Boolean,
    val secondary: Color = if (isDark) Color(0xFFE9B8D6) else Color(0xFF814C71),
    val onSecondary: Color = if (isDark) Color(0xFF47213B) else Color(0xFFFFFFFF),
    val onError: Color = if (isDark) Color(0xFF601410) else Color(0xFFFFFFFF),
    val onErrorContainer: Color = if (isDark) Color(0xFFF9DEDC) else Color(0xFF410E0B),
    val tertiary: Color = if (isDark) Color(0xFFB6C9F0) else Color(0xFF3E5A94),
    val onTertiary: Color = if (isDark) Color(0xFF1D3159) else Color(0xFFFFFFFF),
    val tertiaryContainer: Color = if (isDark) Color(0xFF2D3F68) else Color(0xFFDCE6FF),
    val onTertiaryContainer: Color = if (isDark) Color(0xFFDCE6FF) else Color(0xFF0A1D42),
    val positive: Color = if (isDark) Color(0xFF9EE0B5) else Color(0xFF1F6B3F),
    val positiveContainer: Color = if (isDark) Color(0xFF18442A) else Color(0xFFC9F2D7),
    val onPositiveContainer: Color = if (isDark) Color(0xFFC9F2D7) else Color(0xFF042110),
    val highlight: Color = if (isDark) Color(0xFFF5CF95) else Color(0xFF8F5F0E),
    val onHighlight: Color = if (isDark) Color(0xFF322000) else Color(0xFFFFFFFF),
    val inverseSurface: Color = if (isDark) Color(0xFFE6E1EE) else Color(0xFF2E2C36),
    val inverseOnSurface: Color = if (isDark) Color(0xFF1C1A24) else Color(0xFFF6F2FC),
    val inversePrimary: Color = if (isDark) Color(0xFF5D4EA3) else Color(0xFFC9BFFF),
) {
    companion object {
        val DefaultDark = StillPalette(
            background = Color(0xFF13121A),
            surface = Color(0xFF1A1924),
            surfaceHigh = Color(0xFF23212E),
            surfaceHighest = Color(0xFF2E2B3B),
            border = Color(0x00000000),
            borderStrong = Color(0x28C9BFFF),
            ink = Color(0xFFECE9F4),
            muted = Color(0xFFB5B0C4),
            subtle = Color(0xFF858096),
            accent = Color(0xFFC9BFFF),
            accentDim = Color(0x33C9BFFF),
            onAccent = Color(0xFF281F56),
            secondaryButton = Color(0xFF2A2639),
            error = Color(0xFFFFB4AB),
            errorContainer = Color(0xFF5C1E23),
            scrim = Color(0xA609080E),
            navCapsuleBg = Color(0xFF23212E),
            navCapsuleFallbackBg = Color(0xFF23212E),
            navInactiveInk = Color(0xFFBDB8CC),
            sheetBg = Color(0xFF1F1D2A),
            sheetFallbackBg = Color(0xFF1F1D2A),
            sheetHandle = Color(0xFF6B667C),
            isDark = true,
        )
    }
}

internal val LocalStillPalette = staticCompositionLocalOf { StillPalette.DefaultDark }
internal val LocalStillThemeConfig = staticCompositionLocalOf { StillThemeConfig() }
internal val LocalStillHapticsEnabled = staticCompositionLocalOf { true }

internal enum class PlayerEnginePreference(val key: String, val label: String) {
    Auto("auto", "Auto (Media3 first)"),
    Media3("media3", "Media3 ExoPlayer"),
    LibMpv("libmpv", "Spyou-MPV"),
}

internal enum class SubtitleSizePreset(
    val key: String,
    val label: String,
    val fractionalSize: Float,
    val mpvSubScale: Double,
) {
    Small("Small", "Small", 0.043f, 0.85),
    Medium("Medium", "Medium", 0.0533f, 1.0),
    Large("Large", "Large", 0.066f, 1.25),
}

internal enum class SubtitleColorPreset(
    val key: String,
    val label: String,
    val argb: Int,
    val mpvColorHex: String,
) {
    White("white", "White", 0xFFFFFFFF.toInt(), "#FFFFFFFF"),
    Cream("cream", "Warm Cream", 0xFFF5E8C7.toInt(), "#FFF5E8C7"),
    Yellow("yellow", "Yellow", 0xFFFFE066.toInt(), "#FFFFE066"),
    Mint("mint", "Mint", 0xFFC4E7DE.toInt(), "#FFC4E7DE"),
}

internal enum class SubtitleEdgePreset(
    val key: String,
    val label: String,
) {
    DropShadow("drop_shadow", "Shadow"),
    Outline("outline", "Outline"),
    Both("both", "Both"),
    BackgroundBox("background_box", "Background box"),
    None("none", "None"),
}

internal enum class SubtitleFontPreset(
    val key: String,
    val label: String,
    val mpvFontName: String,
) {
    Default("default", "Default", "sans-serif"),
    PlusJakarta("plus_jakarta", "Jakarta", "Plus Jakarta Sans"),
    SansSerif("sans", "Sans", "sans-serif"),
    Serif("serif", "Serif", "serif"),
    Monospace("mono", "Mono", "monospace"),
}

@Immutable
internal data class SubtitleStyleConfig(
    val font: SubtitleFontPreset = SubtitleFontPreset.Default,
    val size: SubtitleSizePreset = SubtitleSizePreset.Medium,
    val color: SubtitleColorPreset = SubtitleColorPreset.White,
    val edge: SubtitleEdgePreset = SubtitleEdgePreset.DropShadow,
    val fontScale: Float = size.mpvSubScale.toFloat(),
    val boxOpacity: Float = if (edge == SubtitleEdgePreset.BackgroundBox) 0.6f else 0f,
    val bottomMargin: Float = 0.06f,
    val autoPairForcedSigns: Boolean = false,
    val overrideAssStyles: Boolean = true,
    val autoSelectAssSubtitles: Boolean = false,
    val delayMs: Int = 0,
) {
    val backgroundArgb: Int get() = (boxOpacity * 255f).toInt().coerceIn(0, 255) shl 24

    fun sanitized() = copy(
        fontScale = fontScale.takeIf(Float::isFinite)?.coerceIn(0.7f, 1.6f) ?: 1f,
        boxOpacity = boxOpacity.takeIf(Float::isFinite)?.coerceIn(0f, 1f) ?: 0f,
        bottomMargin = bottomMargin.takeIf(Float::isFinite)?.coerceIn(0f, 0.25f) ?: 0.06f,
        delayMs = delayMs.coerceIn(-5_000, 5_000),
    )
}

internal enum class SubtitleStudioPreset(val label: String, val style: SubtitleStyleConfig) {
    Clean("STILL Clean", SubtitleStyleConfig(edge = SubtitleEdgePreset.Outline)),
    Fansub("Fansub", SubtitleStyleConfig(color = SubtitleColorPreset.Yellow, edge = SubtitleEdgePreset.Both)),
    Cinema("Cinema", SubtitleStyleConfig(color = SubtitleColorPreset.Cream, bottomMargin = 0.1f)),
    HighContrast("High Contrast", SubtitleStyleConfig(edge = SubtitleEdgePreset.None, fontScale = 1.25f, boxOpacity = 0.85f)),
}

/**
 * Single coherent bottom-margin policy shared by Media3 and Spyou-MPV.
 * Uses the greater of requested user margin and measured HUD clearance so
 * margins never double-add and always move monotonically when HUD is hidden.
 */
internal fun resolveEffectiveSubtitleBottomMargin(
    userBottomMargin: Float,
    hudClearanceFraction: Float,
): Float = maxOf(
    userBottomMargin.coerceIn(0f, 0.25f),
    hudClearanceFraction.coerceIn(0f, 0.55f),
).coerceAtMost(0.7f)

/**
 * Maps an effective bottom margin fraction (0f..0.7f) to MPV's `sub-pos` (30..100).
 * Used with `sub-margin-y=0` so `sub-pos` and `sub-margin-y` never double-displace.
 */
internal fun resolveMpvSubPos(effectiveBottomMargin: Float): Int =
    (100 - (effectiveBottomMargin.coerceIn(0f, 0.7f) * 100f).toInt()).coerceIn(30, 100)

internal enum class DefaultPlayerOrientation(val key: String, val label: String) {
    Portrait("portrait", "Portrait"),
    Landscape("landscape", "Landscape"),
}

@Immutable
internal data class StillPlaybackPreferences(
    val enginePreference: PlayerEnginePreference = PlayerEnginePreference.Auto,
    val qualityPreference: String = "auto",
    val autoNext: Boolean = true,
    val resumeMode: String = "ask_or_resume",
    val seekIntervalSeconds: Int = 10,
    val autoHideSeconds: Int = 3,
    val doubleTapSeekEnabled: Boolean = true,
    val brightnessGestureEnabled: Boolean = true,
    val volumeGestureEnabled: Boolean = true,
    val defaultFitMode: PlayerFitMode = PlayerFitMode.Fit,
    val defaultOrientation: DefaultPlayerOrientation = DefaultPlayerOrientation.Landscape,
    val preferredAudio: String = "",
    val preferredSubtitle: String = "",
    val subtitleStyle: SubtitleStyleConfig = SubtitleStyleConfig(),
    val playerInfoBadges: PlayerInfoBadgePrefs = PlayerInfoBadgePrefs(),
)

internal val LocalStillPlaybackPreferences = staticCompositionLocalOf { StillPlaybackPreferences() }

internal enum class PlaybackAvailabilityStatus {
    Loading,
    Available,
    RetryableError,
    NotYetAired,
    Unavailable,
}

@Immutable
internal data class ProviderEpisodeItem(
    val key: String,
    val number: Int,
    val title: String,
    val jpTitle: String? = null,
    val thumbnailUrl: String? = null,
    val durationMs: Long? = null,
    val releaseLabel: String? = null,
    val hasSub: Boolean = false,
    val hasDub: Boolean = false,
    val isPlayableNatively: Boolean = false,
    val extensionProviderId: String? = null,
    val extensionProviderName: String? = null,
    val extensionEpisodeId: String? = null,
    val extensionCatalogReference: ULong? = null,
)

@Immutable
internal data class ProviderAnimeAvailability(
    val status: PlaybackAvailabilityStatus,
    val statusMessage: String,
    val episodes: List<ProviderEpisodeItem> = emptyList(),
    val isMovieOrSingle: Boolean = false,
    val activeProviderId: String? = null,
    val activeProviderName: String? = null,
    val hasEnabledExtensions: Boolean = false,
    val availableProviders: List<String> = emptyList(),
    val errorTitle: String? = null,
    val errorKind: String? = null,
    val canRetry: Boolean = true,
    val openExtensionsSettings: Boolean = false,
    val isInitializing: Boolean = false,
)

@Immutable
internal data class PlaybackSessionRequest(
    val animeId: Long,
    val animeTitle: String,
    val episodes: List<PlayableEpisode>,
    val initialIndex: Int = 0,
    val enginePreference: PlayerEnginePreference = PlayerEnginePreference.Auto,
    val startAtBeginning: Boolean = false,
    val titleHints: List<String> = emptyList(),
    val format: String? = null,
    val releaseYear: UShort? = null,
    val season: UInt? = null,
)

@Immutable
internal data class PlayerQualityOption(
    val id: String,
    val label: String,
    val heightPx: Int = 0,
    val bitrateBps: Int = 0,
    val selected: Boolean = false,
)

internal enum class PlayerErrorKind {
    None,
    Network,
    Unauthorized,
    Expired,
    EmbedOnly,
    NoSource,
    ProviderUnavailable,
    ProtectedMedia,
    UnsupportedFormat,
    DecoderInit,
    Unknown,
}

@Immutable
internal data class WatchlistEntry(
    val animeId: Long,
    val title: String,
    val coverUrl: String?,
    val format: String?,
    val year: Int?,
    val addedAtMs: Long,
)

