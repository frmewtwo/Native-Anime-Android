package dev.nativeanime.alpha

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Reactive, SharedPreferences-backed store for appearance, playback, and cache invalidation state.
 *
 * Reads and migrates legacy keys from `"appearance"` and `"playback_settings"` cleanly so
 * existing user preferences survive upgrades without resetting.
 */
internal class StillPreferencesStore internal constructor(
    private val appearancePrefs: SharedPreferences,
    private val playbackPrefs: SharedPreferences,
    private val legacyAppearancePrefs: SharedPreferences? = null,
    loadSynchronously: Boolean = true,
) {
    private val initLock = Any()
    @Volatile private var loaded = false
    @Volatile private var themeModifiedBeforeLoad = false
    @Volatile private var playbackModifiedBeforeLoad = false

    private val initializedFlow = MutableStateFlow(false)
    val initialized: StateFlow<Boolean> = initializedFlow.asStateFlow()

    private val themeConfigFlow = MutableStateFlow(StillThemeConfig())
    val themeConfig: StateFlow<StillThemeConfig> = themeConfigFlow.asStateFlow()

    private val playbackPreferencesFlow = MutableStateFlow(StillPlaybackPreferences())
    val playbackPreferences: StateFlow<StillPlaybackPreferences> = playbackPreferencesFlow.asStateFlow()

    private val discordPresenceFlow = MutableStateFlow(DiscordPresencePrefs())
    val discordPresence: StateFlow<DiscordPresencePrefs> = discordPresenceFlow.asStateFlow()

    private val cacheClearEpochFlow = MutableStateFlow(0L)
    val cacheClearEpoch: StateFlow<Long> = cacheClearEpochFlow.asStateFlow()

    // Strong reference required because SharedPreferences holds listeners in a WeakHashMap.
    private val prefChangeListener = SharedPreferences.OnSharedPreferenceChangeListener { prefs, key ->
        when (prefs) {
            appearancePrefs -> themeConfigFlow.value = readThemeConfig()
            playbackPrefs -> {
                playbackPreferencesFlow.value = readPlaybackPreferences()
                discordPresenceFlow.value = readDiscordPresencePrefs()
            }
            legacyAppearancePrefs -> {
                if (key == KEY_LEGACY_BLUR || key == KEY_LEGACY_MOTION) {
                    val synced = readThemeConfigFromLegacyOverlay()
                    if (synced != themeConfigFlow.value) {
                        saveThemeConfig(synced, syncLegacy = false)
                    }
                }
            }
        }
    }

    init {
        if (loadSynchronously) {
            initializeNow()
        } else {
            startAsyncInitialization()
        }
    }

    private fun startAsyncInitialization() {
        initExecutor.execute {
            initializeNow()
        }
    }

    private fun initializeNow() {
        synchronized(initLock) {
            if (loaded) return
            try {
                migrateLegacyAppearanceIfNeeded()
                migrateLegacyPlaybackIfNeeded()
                val readTheme = readThemeConfig()
                val readPlayback = readPlaybackPreferences()
                val readDiscord = readDiscordPresencePrefs()
                if (!themeModifiedBeforeLoad) {
                    themeConfigFlow.value = readTheme
                }
                if (!playbackModifiedBeforeLoad) {
                    playbackPreferencesFlow.value = readPlayback
                    discordPresenceFlow.value = readDiscord
                }
                appearancePrefs.registerOnSharedPreferenceChangeListener(prefChangeListener)
                playbackPrefs.registerOnSharedPreferenceChangeListener(prefChangeListener)
                legacyAppearancePrefs?.registerOnSharedPreferenceChangeListener(prefChangeListener)
            } finally {
                loaded = true
                initializedFlow.value = true
            }
        }
    }

    fun setThemeMode(mode: StillThemeMode) = updateThemeConfig { it.copy(mode = mode) }

    fun setSurfaceSource(source: StillSurfaceSource) = updateThemeConfig { it.copy(surfaceSource = source) }

    fun setAccentSource(source: StillAccentSource) = updateThemeConfig { it.copy(accentSource = source) }

    fun setAccentPreset(preset: StillAccentPreset) = updateThemeConfig {
        it.copy(accentSource = StillAccentSource.Preset, accentPreset = preset)
    }

    fun setCustomAccentArgb(argb: Long) {
        val opaqueArgb = argb or 0xFF000000L
        updateThemeConfig {
            it.copy(accentSource = StillAccentSource.Custom, customAccentArgb = opaqueArgb)
        }
    }

    fun setBlurEnabled(enabled: Boolean) = updateThemeConfig { it.copy(blurEnabled = enabled) }

    fun setBlurIntensity(intensity: Float) = updateThemeConfig {
        it.copy(blurIntensity = intensity.coerceIn(MIN_BLUR_INTENSITY, MAX_BLUR_INTENSITY))
    }

    fun setAmbientGlow(enabled: Boolean) = updateThemeConfig { it.copy(ambientGlow = enabled) }

    fun setTitleArtworkMode(mode: TitleArtworkMode) = updateThemeConfig { it.copy(titleArtworkMode = mode) }

    fun setPosterLayout(mode: PosterLayoutMode) = updateThemeConfig { it.copy(posterLayout = mode) }

    fun setExpressiveMotion(enabled: Boolean) = updateThemeConfig { it.copy(expressiveMotion = enabled) }

    fun setHapticsEnabled(enabled: Boolean) = updateThemeConfig { it.copy(hapticsEnabled = enabled) }

    fun setMetadataBadgePrefs(prefs: MetadataBadgePrefs) = updateThemeConfig { it.copy(badgePrefs = prefs) }

    fun setPlayerInfoBadgePrefs(prefs: PlayerInfoBadgePrefs) =
        updatePlaybackPreferences { it.copy(playerInfoBadges = prefs) }

    fun updateThemeConfig(transform: (StillThemeConfig) -> StillThemeConfig) {
        themeModifiedBeforeLoad = true
        val current = themeConfigFlow.value
        val next = normalizeThemeConfig(transform(current))
        saveThemeConfig(next, syncLegacy = true)
    }

    fun resetAppearanceToDefaults() {
        themeModifiedBeforeLoad = true
        val defaults = StillThemeConfig()
        saveThemeConfig(defaults, syncLegacy = true)
    }

    fun setEnginePreference(engine: PlayerEnginePreference) =
        updatePlaybackPreferences { it.copy(enginePreference = engine) }

    fun setQualityPreference(quality: String) {
        val normalized = normalizeQuality(quality)
        updatePlaybackPreferences { it.copy(qualityPreference = normalized) }
    }

    fun setAutoNext(enabled: Boolean) =
        updatePlaybackPreferences { it.copy(autoNext = enabled) }

    fun setResumeMode(mode: String) {
        val normalized = normalizeResumeMode(mode)
        updatePlaybackPreferences { it.copy(resumeMode = normalized) }
    }

    fun setSeekIntervalSeconds(seconds: Int) {
        val normalized = normalizeSeekInterval(seconds)
        updatePlaybackPreferences { it.copy(seekIntervalSeconds = normalized) }
    }

    fun setAutoHideSeconds(seconds: Int) {
        val normalized = normalizeAutoHide(seconds)
        updatePlaybackPreferences { it.copy(autoHideSeconds = normalized) }
    }

    fun setDoubleTapSeekEnabled(enabled: Boolean) =
        updatePlaybackPreferences { it.copy(doubleTapSeekEnabled = enabled) }

    fun setBrightnessGestureEnabled(enabled: Boolean) =
        updatePlaybackPreferences { it.copy(brightnessGestureEnabled = enabled) }

    fun setVolumeGestureEnabled(enabled: Boolean) =
        updatePlaybackPreferences { it.copy(volumeGestureEnabled = enabled) }

    fun setDefaultFitMode(fitMode: PlayerFitMode) =
        updatePlaybackPreferences { it.copy(defaultFitMode = fitMode) }

    fun setDefaultOrientation(orientation: DefaultPlayerOrientation) =
        updatePlaybackPreferences { it.copy(defaultOrientation = orientation) }

    fun setPreferredAudio(languageCode: String) =
        updatePlaybackPreferences { it.copy(preferredAudio = languageCode.trim()) }

    fun setPreferredSubtitle(languageCode: String) =
        updatePlaybackPreferences { it.copy(preferredSubtitle = languageCode.trim()) }

    fun setSubtitleSize(size: SubtitleSizePreset) =
        updatePlaybackPreferences { it.copy(subtitleStyle = it.subtitleStyle.copy(size = size, fontScale = size.mpvSubScale.toFloat())) }

    fun setSubtitleColor(color: SubtitleColorPreset) =
        updatePlaybackPreferences { it.copy(subtitleStyle = it.subtitleStyle.copy(color = color)) }

    fun setSubtitleEdge(edge: SubtitleEdgePreset) =
        updatePlaybackPreferences { it.copy(subtitleStyle = it.subtitleStyle.copy(edge = edge)) }

    fun setSubtitleStyle(style: SubtitleStyleConfig) =
        updatePlaybackPreferences { it.copy(subtitleStyle = style.sanitized()) }

    fun updatePlaybackPreferences(transform: (StillPlaybackPreferences) -> StillPlaybackPreferences) {
        playbackModifiedBeforeLoad = true
        val next = normalizePlaybackPreferences(transform(playbackPreferencesFlow.value))
        savePlaybackPreferences(next)
    }

    fun resetPlaybackToDefaults() {
        playbackModifiedBeforeLoad = true
        savePlaybackPreferences(StillPlaybackPreferences())
    }

    fun updateDiscordPresence(transform: (DiscordPresencePrefs) -> DiscordPresencePrefs) {
        val next = transform(discordPresenceFlow.value)
        saveDiscordPresencePrefs(next)
    }

    fun resetDiscordPresenceToDefaults() {
        saveDiscordPresencePrefs(DiscordPresencePrefs())
    }

    fun resetAllToDefaults() {
        resetAppearanceToDefaults()
        resetPlaybackToDefaults()
        resetDiscordPresenceToDefaults()
    }

    fun bumpCacheClearEpoch(): Long {
        var updated = 0L
        cacheClearEpochFlow.update { current ->
            updated = current + 1L
            updated
        }
        return updated
    }

    private fun migrateLegacyAppearanceIfNeeded() {
        if (appearancePrefs.getBoolean(KEY_LEGACY_APPEARANCE_MIGRATED, false)) return
        val legacy = legacyAppearancePrefs
        val editor = appearancePrefs.edit().putBoolean(KEY_LEGACY_APPEARANCE_MIGRATED, true)
        if (legacy != null) {
            if (!appearancePrefs.contains(KEY_BLUR_ENABLED) && legacy.contains(KEY_LEGACY_BLUR)) {
                editor.putBoolean(KEY_BLUR_ENABLED, legacy.getBoolean(KEY_LEGACY_BLUR, true))
            }
            if (!appearancePrefs.contains(KEY_EXPRESSIVE_MOTION) && legacy.contains(KEY_LEGACY_MOTION)) {
                editor.putBoolean(KEY_EXPRESSIVE_MOTION, legacy.getBoolean(KEY_LEGACY_MOTION, true))
            }
        }
        editor.apply()
    }

    private fun migrateLegacyPlaybackIfNeeded() {
        val editor = playbackPrefs.edit()
        var dirty = false
        if (!playbackPrefs.contains(KEY_BRIGHTNESS_GESTURE) &&
            !playbackPrefs.contains(KEY_VOLUME_GESTURE) &&
            playbackPrefs.contains(KEY_LEGACY_SIDE_GESTURES)
        ) {
            val enabled = playbackPrefs.getBoolean(KEY_LEGACY_SIDE_GESTURES, true)
            editor.putBoolean(KEY_BRIGHTNESS_GESTURE, enabled)
            editor.putBoolean(KEY_VOLUME_GESTURE, enabled)
            dirty = true
        }
        if (dirty) editor.apply()
    }

    private fun readThemeConfig(): StillThemeConfig {
        val defaults = StillThemeConfig()
        val modeKey = appearancePrefs.getString(KEY_THEME_MODE, defaults.mode.key)
        val surfaceSourceKey = appearancePrefs.getString(KEY_SURFACE_SOURCE, defaults.surfaceSource.key)
        val sourceKey = appearancePrefs.getString(KEY_ACCENT_SOURCE, defaults.accentSource.key)
        val presetKey = appearancePrefs.getString(KEY_ACCENT_PRESET, defaults.accentPreset.key)
        val customArgb = appearancePrefs.getLong(KEY_CUSTOM_ACCENT_ARGB, defaults.customAccentArgb)
        val blur = appearancePrefs.getBoolean(KEY_BLUR_ENABLED, defaults.blurEnabled)
        val intensity = appearancePrefs.getFloat(KEY_BLUR_INTENSITY, defaults.blurIntensity)
        val glow = appearancePrefs.getBoolean(KEY_AMBIENT_GLOW, defaults.ambientGlow)
        val motion = appearancePrefs.getBoolean(KEY_EXPRESSIVE_MOTION, defaults.expressiveMotion)
        val haptics = appearancePrefs.getBoolean(KEY_HAPTICS_ENABLED, defaults.hapticsEnabled)
        val titleArtworkKey = appearancePrefs.getString(KEY_TITLE_ARTWORK_MODE, null)
        val titleArtwork = TitleArtworkMode.entries.firstOrNull { it.key == titleArtworkKey }
            ?: if (appearancePrefs.getBoolean(KEY_LEGACY_TITLE_ARTWORK, true)) {
                defaults.titleArtworkMode
            } else {
                TitleArtworkMode.TextOnly
            }
        return normalizeThemeConfig(
            StillThemeConfig(
                mode = StillThemeMode.entries.firstOrNull { it.key == modeKey } ?: defaults.mode,
                surfaceSource = StillSurfaceSource.entries.firstOrNull { it.key == surfaceSourceKey } ?: defaults.surfaceSource,
                accentSource = StillAccentSource.entries.firstOrNull { it.key == sourceKey } ?: defaults.accentSource,
                accentPreset = StillAccentPreset.entries.firstOrNull { it.key == presetKey } ?: defaults.accentPreset,
                customAccentArgb = customArgb,
                blurEnabled = blur,
                blurIntensity = intensity,
                ambientGlow = glow,
                expressiveMotion = motion,
                hapticsEnabled = haptics,
                titleArtworkMode = titleArtwork,
                badgePrefs = MetadataBadgePrefs(
                    showRatings = appearancePrefs.getBoolean(KEY_BADGE_RATINGS, true),
                    showCertifications = appearancePrefs.getBoolean(KEY_BADGE_CERTS, true),
                    showEpisodeCounts = appearancePrefs.getBoolean(KEY_BADGE_EPISODES, true),
                    showGenres = appearancePrefs.getBoolean(KEY_BADGE_GENRES, true),
                    showStatus = appearancePrefs.getBoolean(KEY_BADGE_STATUS, true),
                    showFormat = appearancePrefs.getBoolean(KEY_BADGE_FORMAT, true),
                    showYear = appearancePrefs.getBoolean(KEY_BADGE_YEAR, true),
                ),
            ),
        )
    }

    private fun readThemeConfigFromLegacyOverlay(): StillThemeConfig {
        val base = readThemeConfig()
        val legacy = legacyAppearancePrefs ?: return base
        val blur = if (legacy.contains(KEY_LEGACY_BLUR)) legacy.getBoolean(KEY_LEGACY_BLUR, base.blurEnabled) else base.blurEnabled
        val motion = if (legacy.contains(KEY_LEGACY_MOTION)) legacy.getBoolean(KEY_LEGACY_MOTION, base.expressiveMotion) else base.expressiveMotion
        return base.copy(blurEnabled = blur, expressiveMotion = motion)
    }

    private fun saveThemeConfig(config: StillThemeConfig, syncLegacy: Boolean) {
        appearancePrefs.edit()
            .putBoolean(KEY_LEGACY_APPEARANCE_MIGRATED, true)
            .putString(KEY_THEME_MODE, config.mode.key)
            .putString(KEY_SURFACE_SOURCE, config.surfaceSource.key)
            .putString(KEY_ACCENT_SOURCE, config.accentSource.key)
            .putString(KEY_ACCENT_PRESET, config.accentPreset.key)
            .putLong(KEY_CUSTOM_ACCENT_ARGB, config.customAccentArgb)
            .putBoolean(KEY_BLUR_ENABLED, config.blurEnabled)
            .putFloat(KEY_BLUR_INTENSITY, config.blurIntensity)
            .putBoolean(KEY_AMBIENT_GLOW, config.ambientGlow)
            .putString(KEY_TITLE_ARTWORK_MODE, config.titleArtworkMode.key)
            .putString(KEY_POSTER_LAYOUT, config.posterLayout.key)
            .remove(KEY_LEGACY_TITLE_ARTWORK)
            .putBoolean(KEY_EXPRESSIVE_MOTION, config.expressiveMotion)
            .putBoolean(KEY_HAPTICS_ENABLED, config.hapticsEnabled)
            .putBoolean(KEY_BADGE_RATINGS, config.badgePrefs.showRatings)
            .putBoolean(KEY_BADGE_CERTS, config.badgePrefs.showCertifications)
            .putBoolean(KEY_BADGE_EPISODES, config.badgePrefs.showEpisodeCounts)
            .putBoolean(KEY_BADGE_GENRES, config.badgePrefs.showGenres)
            .putBoolean(KEY_BADGE_STATUS, config.badgePrefs.showStatus)
            .putBoolean(KEY_BADGE_FORMAT, config.badgePrefs.showFormat)
            .putBoolean(KEY_BADGE_YEAR, config.badgePrefs.showYear)
            .apply()
        if (syncLegacy && legacyAppearancePrefs != null) {
            legacyAppearancePrefs.edit()
                .putBoolean(KEY_LEGACY_BLUR, config.blurEnabled)
                .putBoolean(KEY_LEGACY_MOTION, config.expressiveMotion)
                .apply()
        }
        themeConfigFlow.value = config
    }

    private fun readPlaybackPreferences(): StillPlaybackPreferences {
        val defaults = StillPlaybackPreferences()
        val engineKey = playbackPrefs.getString(KEY_ENGINE_PREF, defaults.enginePreference.key)
        val quality = playbackPrefs.getString(KEY_QUALITY_PREF, defaults.qualityPreference) ?: defaults.qualityPreference
        val autoNext = playbackPrefs.getBoolean(KEY_AUTO_NEXT, defaults.autoNext)
        val resumeMode = playbackPrefs.getString(KEY_RESUME_MODE, defaults.resumeMode) ?: defaults.resumeMode
        val seekInterval = playbackPrefs.getInt(KEY_SEEK_INTERVAL, defaults.seekIntervalSeconds)
        val autoHide = playbackPrefs.getInt(KEY_AUTO_HIDE, defaults.autoHideSeconds)
        val doubleTap = playbackPrefs.getBoolean(KEY_DOUBLE_TAP_SEEK, defaults.doubleTapSeekEnabled)
        val legacySide = playbackPrefs.getBoolean(KEY_LEGACY_SIDE_GESTURES, true)
        val brightness = playbackPrefs.getBoolean(KEY_BRIGHTNESS_GESTURE, legacySide)
        val volume = playbackPrefs.getBoolean(KEY_VOLUME_GESTURE, legacySide)
        val fitKey = playbackPrefs.getString(KEY_FIT_MODE, defaults.defaultFitMode.name)
        val orientationKey = playbackPrefs.getString(KEY_DEFAULT_ORIENTATION, defaults.defaultOrientation.key)
        val audio = playbackPrefs.getString(KEY_PREFERRED_AUDIO, defaults.preferredAudio) ?: defaults.preferredAudio
        val subtitle = playbackPrefs.getString(KEY_PREFERRED_SUBTITLE, defaults.preferredSubtitle) ?: defaults.preferredSubtitle
        val subFontKey = playbackPrefs.getString(KEY_SUBTITLE_FONT, defaults.subtitleStyle.font.key)
        val subSizeKey = playbackPrefs.getString(KEY_SUBTITLE_SIZE, defaults.subtitleStyle.size.key)
        val subColorKey = playbackPrefs.getString(KEY_SUBTITLE_COLOR, defaults.subtitleStyle.color.key)
        val subEdgeKey = playbackPrefs.getString(KEY_SUBTITLE_EDGE, defaults.subtitleStyle.edge.key)
        val subFont = SubtitleFontPreset.entries.firstOrNull { it.key == subFontKey }
            ?: defaults.subtitleStyle.font
        val subSize = SubtitleSizePreset.entries.firstOrNull { it.key.equals(subSizeKey, true) }
            ?: defaults.subtitleStyle.size
        val subEdge = SubtitleEdgePreset.entries.firstOrNull { it.key == subEdgeKey }
            ?: defaults.subtitleStyle.edge

        return normalizePlaybackPreferences(
            StillPlaybackPreferences(
                enginePreference = PlayerEnginePreference.entries.firstOrNull { it.key == engineKey }
                    ?: defaults.enginePreference,
                qualityPreference = quality,
                autoNext = autoNext,
                resumeMode = resumeMode,
                seekIntervalSeconds = seekInterval,
                autoHideSeconds = autoHide,
                doubleTapSeekEnabled = doubleTap,
                brightnessGestureEnabled = brightness,
                volumeGestureEnabled = volume,
                defaultFitMode = PlayerFitMode.entries.firstOrNull {
                    it.name.equals(fitKey, ignoreCase = true) || it.label.equals(fitKey, ignoreCase = true)
                } ?: defaults.defaultFitMode,
                defaultOrientation = DefaultPlayerOrientation.entries.firstOrNull {
                    it.key.equals(orientationKey, ignoreCase = true) || it.name.equals(orientationKey, ignoreCase = true)
                } ?: defaults.defaultOrientation,
                preferredAudio = audio,
                preferredSubtitle = subtitle,
                subtitleStyle = SubtitleStyleConfig(
                    font = subFont,
                    size = subSize,
                    color = SubtitleColorPreset.entries.firstOrNull { it.key == subColorKey }
                        ?: defaults.subtitleStyle.color,
                    edge = if (subEdge == SubtitleEdgePreset.BackgroundBox) SubtitleEdgePreset.None else subEdge,
                    fontScale = playbackPrefs.getFloat(KEY_SUBTITLE_SCALE, subSize.mpvSubScale.toFloat()),
                    boxOpacity = playbackPrefs.getFloat(KEY_SUBTITLE_BOX, if (subEdge == SubtitleEdgePreset.BackgroundBox) 0.6f else 0f),
                    bottomMargin = playbackPrefs.getFloat(KEY_SUBTITLE_MARGIN, defaults.subtitleStyle.bottomMargin),
                    autoPairForcedSigns = playbackPrefs.getBoolean(KEY_SUBTITLE_PAIR, defaults.subtitleStyle.autoPairForcedSigns),
                    overrideAssStyles = playbackPrefs.getBoolean(KEY_SUBTITLE_ASS, defaults.subtitleStyle.overrideAssStyles),
                    autoSelectAssSubtitles = playbackPrefs.getBoolean(KEY_SUBTITLE_AUTO_SELECT_ASS, defaults.subtitleStyle.autoSelectAssSubtitles),
                    delayMs = playbackPrefs.getInt(KEY_SUBTITLE_DELAY, defaults.subtitleStyle.delayMs),
                ).sanitized(),
                playerInfoBadges = PlayerInfoBadgePrefs(
                    showQuality = playbackPrefs.getBoolean(KEY_PLAYER_BADGE_QUALITY, true),
                    showCodec = playbackPrefs.getBoolean(KEY_PLAYER_BADGE_CODEC, true),
                    showAudio = playbackPrefs.getBoolean(KEY_PLAYER_BADGE_AUDIO, true),
                    showEngine = playbackPrefs.getBoolean(KEY_PLAYER_BADGE_ENGINE, true),
                    showProvider = playbackPrefs.getBoolean(KEY_PLAYER_BADGE_PROVIDER, true),
                ),
            ),
        )
    }

    private fun savePlaybackPreferences(prefs: StillPlaybackPreferences) {
        playbackPrefs.edit()
            .putString(KEY_ENGINE_PREF, prefs.enginePreference.key)
            .putString(KEY_QUALITY_PREF, prefs.qualityPreference)
            .putBoolean(KEY_AUTO_NEXT, prefs.autoNext)
            .putString(KEY_RESUME_MODE, prefs.resumeMode)
            .putInt(KEY_SEEK_INTERVAL, prefs.seekIntervalSeconds)
            .putInt(KEY_AUTO_HIDE, prefs.autoHideSeconds)
            .putBoolean(KEY_DOUBLE_TAP_SEEK, prefs.doubleTapSeekEnabled)
            .putBoolean(KEY_BRIGHTNESS_GESTURE, prefs.brightnessGestureEnabled)
            .putBoolean(KEY_VOLUME_GESTURE, prefs.volumeGestureEnabled)
            .putBoolean(KEY_LEGACY_SIDE_GESTURES, prefs.brightnessGestureEnabled || prefs.volumeGestureEnabled)
            .putString(KEY_FIT_MODE, prefs.defaultFitMode.name)
            .putString(KEY_DEFAULT_ORIENTATION, prefs.defaultOrientation.key)
            .putString(KEY_PREFERRED_AUDIO, prefs.preferredAudio)
            .putString(KEY_PREFERRED_SUBTITLE, prefs.preferredSubtitle)
            .putString(KEY_SUBTITLE_FONT, prefs.subtitleStyle.font.key)
            .putString(KEY_SUBTITLE_SIZE, prefs.subtitleStyle.size.key)
            .putString(KEY_SUBTITLE_COLOR, prefs.subtitleStyle.color.key)
            .putString(KEY_SUBTITLE_EDGE, prefs.subtitleStyle.edge.key)
            .putFloat(KEY_SUBTITLE_SCALE, prefs.subtitleStyle.fontScale)
            .putFloat(KEY_SUBTITLE_BOX, prefs.subtitleStyle.boxOpacity)
            .putFloat(KEY_SUBTITLE_MARGIN, prefs.subtitleStyle.bottomMargin)
            .putBoolean(KEY_SUBTITLE_PAIR, prefs.subtitleStyle.autoPairForcedSigns)
            .putBoolean(KEY_SUBTITLE_ASS, prefs.subtitleStyle.overrideAssStyles)
            .putBoolean(KEY_SUBTITLE_AUTO_SELECT_ASS, prefs.subtitleStyle.autoSelectAssSubtitles)
            .putInt(KEY_SUBTITLE_DELAY, prefs.subtitleStyle.delayMs)
            .putBoolean(KEY_PLAYER_BADGE_QUALITY, prefs.playerInfoBadges.showQuality)
            .putBoolean(KEY_PLAYER_BADGE_CODEC, prefs.playerInfoBadges.showCodec)
            .putBoolean(KEY_PLAYER_BADGE_AUDIO, prefs.playerInfoBadges.showAudio)
            .putBoolean(KEY_PLAYER_BADGE_ENGINE, prefs.playerInfoBadges.showEngine)
            .putBoolean(KEY_PLAYER_BADGE_PROVIDER, prefs.playerInfoBadges.showProvider)
            .apply()
        playbackPreferencesFlow.value = prefs
    }

    private fun readDiscordPresencePrefs(): DiscordPresencePrefs {
        val defaults = DiscordPresencePrefs()
        return DiscordPresencePrefs(
            enabled = playbackPrefs.getBoolean(KEY_DISCORD_ENABLED, defaults.enabled),
            showAnimeArtwork = playbackPrefs.getBoolean(KEY_DISCORD_ARTWORK, defaults.showAnimeArtwork),
            showEpisodeInfo = playbackPrefs.getBoolean(KEY_DISCORD_EPISODE, defaults.showEpisodeInfo),
            showPlaybackProgress = playbackPrefs.getBoolean(KEY_DISCORD_PROGRESS, defaults.showPlaybackProgress),
            showWhilePaused = playbackPrefs.getBoolean(KEY_DISCORD_PAUSED, defaults.showWhilePaused),
        )
    }

    private fun saveDiscordPresencePrefs(prefs: DiscordPresencePrefs) {
        playbackPrefs.edit()
            .putBoolean(KEY_DISCORD_ENABLED, prefs.enabled)
            .putBoolean(KEY_DISCORD_ARTWORK, prefs.showAnimeArtwork)
            .putBoolean(KEY_DISCORD_EPISODE, prefs.showEpisodeInfo)
            .putBoolean(KEY_DISCORD_PROGRESS, prefs.showPlaybackProgress)
            .putBoolean(KEY_DISCORD_PAUSED, prefs.showWhilePaused)
            .apply()
        discordPresenceFlow.value = prefs
    }

    internal companion object {
        const val APPEARANCE_PREFS = "still_appearance"
        const val PLAYBACK_PREFS = "playback_settings"
        const val LEGACY_APPEARANCE_PREFS = "appearance"

        const val MIN_BLUR_INTENSITY = 0.4f
        const val MAX_BLUR_INTENSITY = 1.2f

        private const val KEY_LEGACY_APPEARANCE_MIGRATED = "__migrated_legacy_appearance_v1"
        private const val KEY_LEGACY_BLUR = "blur"
        private const val KEY_LEGACY_MOTION = "motion"

        private const val KEY_THEME_MODE = "theme_mode"
        private const val KEY_SURFACE_SOURCE = "surface_source"
        private const val KEY_ACCENT_SOURCE = "accent_source"
        private const val KEY_ACCENT_PRESET = "accent_preset"
        private const val KEY_CUSTOM_ACCENT_ARGB = "custom_accent_argb"
        private const val KEY_BLUR_ENABLED = "blur_enabled"
        private const val KEY_BLUR_INTENSITY = "blur_intensity"
        private const val KEY_AMBIENT_GLOW = "ambient_glow"
        private const val KEY_LEGACY_TITLE_ARTWORK = "title_artwork"
        private const val KEY_TITLE_ARTWORK_MODE = "title_artwork_mode"
        private const val KEY_POSTER_LAYOUT = "poster_layout"
        private const val KEY_EXPRESSIVE_MOTION = "expressive_motion"
        private const val KEY_HAPTICS_ENABLED = "haptics_enabled"
        private const val KEY_BADGE_RATINGS = "badge_show_ratings"
        private const val KEY_BADGE_CERTS = "badge_show_certifications"
        private const val KEY_BADGE_EPISODES = "badge_show_episodes"
        private const val KEY_BADGE_GENRES = "badge_show_genres"
        private const val KEY_BADGE_STATUS = "badge_show_status"
        private const val KEY_BADGE_FORMAT = "badge_show_format"
        private const val KEY_BADGE_YEAR = "badge_show_year"

        private const val KEY_ENGINE_PREF = "engine_preference"
        private const val KEY_QUALITY_PREF = "quality_preference"
        private const val KEY_AUTO_NEXT = "auto_next"
        private const val KEY_RESUME_MODE = "resume_mode"
        private const val KEY_SEEK_INTERVAL = "seek_interval_seconds"
        private const val KEY_AUTO_HIDE = "auto_hide_seconds"
        private const val KEY_DOUBLE_TAP_SEEK = "double_tap_seek_enabled"
        private const val KEY_BRIGHTNESS_GESTURE = "brightness_gesture_enabled"
        private const val KEY_VOLUME_GESTURE = "volume_gesture_enabled"
        private const val KEY_LEGACY_SIDE_GESTURES = "side_gestures"
        private const val KEY_FIT_MODE = "fit"
        private const val KEY_DEFAULT_ORIENTATION = "default_player_orientation"
        private const val KEY_PREFERRED_AUDIO = "audio"
        private const val KEY_PREFERRED_SUBTITLE = "subtitles"
        private const val KEY_SUBTITLE_FONT = "subtitle_font"
        private const val KEY_SUBTITLE_SIZE = "subtitle_size"
        private const val KEY_SUBTITLE_COLOR = "subtitle_color"
        private const val KEY_SUBTITLE_EDGE = "subtitle_edge"
        private const val KEY_SUBTITLE_SCALE = "subtitle_scale"
        private const val KEY_SUBTITLE_BOX = "subtitle_box_opacity"
        private const val KEY_SUBTITLE_MARGIN = "subtitle_bottom_margin"
        private const val KEY_SUBTITLE_PAIR = "subtitle_auto_pair"
        private const val KEY_SUBTITLE_ASS = "subtitle_override_ass"
        private const val KEY_SUBTITLE_AUTO_SELECT_ASS = "subtitle_auto_select_ass"
        private const val KEY_SUBTITLE_DELAY = "subtitle_delay_ms"
        private const val KEY_PLAYER_BADGE_QUALITY = "player_badge_show_quality"
        private const val KEY_PLAYER_BADGE_CODEC = "player_badge_show_codec"
        private const val KEY_PLAYER_BADGE_AUDIO = "player_badge_show_audio"
        private const val KEY_PLAYER_BADGE_ENGINE = "player_badge_show_engine"
        private const val KEY_PLAYER_BADGE_PROVIDER = "player_badge_show_provider"
        private const val KEY_DISCORD_ENABLED = "discord_rpc_enabled"
        private const val KEY_DISCORD_ARTWORK = "discord_rpc_show_artwork"
        private const val KEY_DISCORD_EPISODE = "discord_rpc_show_episode"
        private const val KEY_DISCORD_PROGRESS = "discord_rpc_show_progress"
        private const val KEY_DISCORD_PAUSED = "discord_rpc_show_paused"

        private val VALID_QUALITIES = setOf("auto", "1080p", "720p", "480p")
        private val VALID_SEEK_INTERVALS = setOf(5, 10, 15, 30)
        private val VALID_AUTO_HIDE = setOf(2, 3, 5, 0)

        private val initExecutor = java.util.concurrent.Executors.newSingleThreadExecutor { task ->
            Thread(task, "still-prefs-init").apply { isDaemon = true }
        }

        @Volatile
        private var instance: StillPreferencesStore? = null

        val isReady: Boolean
            get() = instance?.initialized?.value == true

        fun warmAsync(context: Context) {
            get(context)
        }

        fun get(context: Context): StillPreferencesStore =
            instance ?: synchronized(this) {
                instance ?: run {
                    val app = context.applicationContext
                    StillPreferencesStore(
                        appearancePrefs = app.getSharedPreferences(APPEARANCE_PREFS, Context.MODE_PRIVATE),
                        playbackPrefs = app.getSharedPreferences(PLAYBACK_PREFS, Context.MODE_PRIVATE),
                        legacyAppearancePrefs = app.getSharedPreferences(LEGACY_APPEARANCE_PREFS, Context.MODE_PRIVATE),
                        loadSynchronously = false,
                    ).also { instance = it }
                }
            }

        fun createForTesting(
            appearancePrefs: SharedPreferences,
            playbackPrefs: SharedPreferences,
            legacyAppearancePrefs: SharedPreferences? = null,
            loadSynchronously: Boolean = true,
        ): StillPreferencesStore = StillPreferencesStore(
            appearancePrefs = appearancePrefs,
            playbackPrefs = playbackPrefs,
            legacyAppearancePrefs = legacyAppearancePrefs,
            loadSynchronously = loadSynchronously,
        )

        fun normalizeThemeConfig(config: StillThemeConfig): StillThemeConfig = config.copy(
            customAccentArgb = config.customAccentArgb or 0xFF000000L,
            blurIntensity = if (config.blurIntensity.isFinite()) {
                config.blurIntensity.coerceIn(MIN_BLUR_INTENSITY, MAX_BLUR_INTENSITY)
            } else {
                1.0f
            },
        )

        fun normalizeQuality(quality: String): String {
            val lower = quality.trim().lowercase()
            return if (lower in VALID_QUALITIES) lower else "auto"
        }

        fun normalizeResumeMode(mode: String): String = when (mode.trim().lowercase()) {
            "always_resume" -> "always_resume"
            "start_over" -> "start_over"
            "ask", "ask_or_resume" -> "ask_or_resume"
            else -> "ask_or_resume"
        }

        fun normalizeSeekInterval(seconds: Int): Int =
            if (seconds in VALID_SEEK_INTERVALS) seconds else 10

        fun normalizeAutoHide(seconds: Int): Int =
            if (seconds in VALID_AUTO_HIDE) seconds else 3

        fun normalizePlaybackPreferences(prefs: StillPlaybackPreferences): StillPlaybackPreferences =
            prefs.copy(
                qualityPreference = normalizeQuality(prefs.qualityPreference),
                resumeMode = normalizeResumeMode(prefs.resumeMode),
                seekIntervalSeconds = normalizeSeekInterval(prefs.seekIntervalSeconds),
                autoHideSeconds = normalizeAutoHide(prefs.autoHideSeconds),
                preferredAudio = prefs.preferredAudio.trim(),
                preferredSubtitle = prefs.preferredSubtitle.trim(),
            )
    }
}

@androidx.compose.runtime.Immutable
internal data class DiscordPresencePrefs(
    val enabled: Boolean = false,
    val showAnimeArtwork: Boolean = true,
    val showEpisodeInfo: Boolean = true,
    val showPlaybackProgress: Boolean = true,
    val showWhilePaused: Boolean = true,
) {
    fun toNativeConfig() = uniffi.native_anime_core.DiscordPresenceConfig(
        enabled = enabled,
        showAnimeArtwork = showAnimeArtwork,
        showEpisodeInfo = showEpisodeInfo,
        showPlaybackProgress = showPlaybackProgress,
        showWhilePaused = showWhilePaused,
    )
}

