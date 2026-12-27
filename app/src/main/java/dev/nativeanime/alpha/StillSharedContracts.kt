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
    Amoled("amoled", "AMOLED Black"),
    Light("light", "Light"),
    System("system", "Follow System"),
}

internal enum class StillSurfaceSource(val key: String, val label: String) {
    StillOriginal("still_original", "STILL Original"),
    MaterialYou("material_you", "Material You"),
}

internal enum class StillAccentSource(val key: String, val label: String) {
    StillMint("mint", "Still Mint"),
    MaterialYou("material_you", "Material You"),
    Preset("preset", "Accent Preset"),
    Custom("custom", "Custom Color"),
}

internal enum class StillAccentPreset(
    val key: String,
    val label: String,
    val colorArgb: Long,
) {
    Mint("mint", "Mint", 0xFFC4E7DEL),
    Lavender("lavender", "Lavender", 0xFFD0BCFFL),
    OceanBlue("ocean_blue", "Ocean Blue", 0xFF9AC8F5L),
    Rose("rose", "Rose", 0xFFF4B8C8L),
    Amber("amber", "Amber", 0xFFF2CA85L),
    Neutral("neutral", "Neutral", 0xFFD4D8DAL),
}

@Immutable
internal data class StillThemeConfig(
    val mode: StillThemeMode = StillThemeMode.StillDark,
    val surfaceSource: StillSurfaceSource = StillSurfaceSource.StillOriginal,
    val accentSource: StillAccentSource = StillAccentSource.StillMint,
    val accentPreset: StillAccentPreset = StillAccentPreset.Mint,
    val customAccentArgb: Long = 0xFFC4E7DEL,
    val blurEnabled: Boolean = true,
    val blurIntensity: Float = 1.0f,
    val ambientGlow: Boolean = false,
    val expressiveMotion: Boolean = true,
    val hapticsEnabled: Boolean = true,
    val titleArtworkMode: TitleArtworkMode = TitleArtworkMode.WhereverAppropriate,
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
) {
    companion object {
        val DefaultDark = StillPalette(
            background = Color(0xFF12181B),
            surface = Color(0xFF1A2226),
            surfaceHigh = Color(0xFF20292D),
            surfaceHighest = Color(0xFF293539),
            border = Color(0x1FD5EFE9),
            borderStrong = Color(0x38D5EFE9),
            ink = Color(0xFFF2F4F1),
            muted = Color(0xFFA7B6B9),
            subtle = Color(0xFF7F9195),
            accent = Color(0xFFC4E7DE),
            accentDim = Color(0x33C4E7DE),
            onAccent = Color(0xFF133430),
            secondaryButton = Color(0xFF283438),
            error = Color(0xFFF2B8B5),
            errorContainer = Color(0xFF3E2627),
            scrim = Color(0x990B1012),
            navCapsuleBg = Color(0xB2121A1D),
            navCapsuleFallbackBg = Color(0xEC121A1D),
            navInactiveInk = Color(0xFFC8D5D8),
            sheetBg = Color(0xD61C2428),
            sheetFallbackBg = Color(0xFF1F272B),
            sheetHandle = Color(0xFF5A686D),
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
    LibMpv("libmpv", "Native libmpv"),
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

@Immutable
internal data class SubtitleStyleConfig(
    val size: SubtitleSizePreset = SubtitleSizePreset.Medium,
    val color: SubtitleColorPreset = SubtitleColorPreset.White,
    val edge: SubtitleEdgePreset = SubtitleEdgePreset.DropShadow,
    val fontScale: Float = size.mpvSubScale.toFloat(),
    val boxOpacity: Float = if (edge == SubtitleEdgePreset.BackgroundBox) 0.6f else 0f,
    val bottomMargin: Float = 0.06f,
    val autoPairForcedSigns: Boolean = false,
    val overrideAssStyles: Boolean = true,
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
    Fansub("Fansub", SubtitleStyleConfig(color = SubtitleColorPreset.Yellow, edge = SubtitleEdgePreset.Both, overrideAssStyles = false)),
    Cinema("Cinema", SubtitleStyleConfig(color = SubtitleColorPreset.Cream, bottomMargin = 0.1f)),
    HighContrast("High Contrast", SubtitleStyleConfig(edge = SubtitleEdgePreset.None, fontScale = 1.25f, boxOpacity = 0.85f)),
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
    val preferredAudio: String = "",
    val preferredSubtitle: String = "",
    val subtitleStyle: SubtitleStyleConfig = SubtitleStyleConfig(),
)

internal val LocalStillPlaybackPreferences = staticCompositionLocalOf { StillPlaybackPreferences() }

internal enum class PlaybackAvailabilityStatus {
    Loading,
    Available,
    EmbedOnlyBlocked,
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
    val providerSeriesId: Int? = null,
    val providerEpisodeId: Int? = null,
    val isPlayableNatively: Boolean = false,
    val extensionProviderId: String? = null,
    val extensionProviderName: String? = null,
    val extensionEpisodeId: String? = null,
)

@Immutable
internal data class ProviderAnimeAvailability(
    val status: PlaybackAvailabilityStatus,
    val statusMessage: String,
    val providerSeriesId: Int? = null,
    val episodes: List<ProviderEpisodeItem> = emptyList(),
    val isMovieOrSingle: Boolean = false,
    val anikotoMatched: Boolean = false,
    val activeProviderId: String? = null,
    val activeProviderName: String? = null,
    val hasEnabledExtensions: Boolean = false,
    val availableProviders: List<String> = emptyList(),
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

