package dev.nativeanime.alpha

import androidx.activity.compose.BackHandler
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LoadingIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.onFocusEvent
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.SingletonImageLoader
import java.io.File
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uniffi.native_anime_core.CatalogException
import uniffi.native_anime_core.clearCatalogCache
import uniffi.native_anime_core.validateTmdbToken

internal enum class ArtworkConnection(val message: String) {
    Off("AniList artwork"),
    Checking("Checking TMDB connection…"),
    Connected("TMDB connected"),
    Rejected("TMDB rejected this token"),
    Limited("TMDB is rate limited"),
    Unavailable("TMDB is unavailable"),
}

internal suspend fun checkArtworkCredential(value: String): ArtworkConnection = try {
    withContext(Dispatchers.IO) { validateTmdbToken(value) }
    ArtworkConnection.Connected
} catch (error: CatalogException) {
    artworkFailure(error)
}

internal fun artworkFailure(error: CatalogException): ArtworkConnection = when (error) {
    is CatalogException.Unauthorized -> ArtworkConnection.Rejected
    is CatalogException.RateLimited -> ArtworkConnection.Limited
    else -> ArtworkConnection.Unavailable
}

internal enum class SettingsPage(
    val group: String,
    val title: String,
    val subtitle: String,
    val icon: AlphaIcon,
) {
    Watching("Watching", "Watching", "Engine, quality, auto-next, resume", AlphaIcon.Play),
    Controls("Watching", "Player Controls", "Seek interval, auto-hide, gestures, fit", AlphaIcon.Sliders),
    Tracks("Watching", "Audio & Subtitles", "Languages, subtitle size, color and edge", AlphaIcon.Captions),
    Appearance("Customization", "Appearance", "Theme mode, accent, blur, motion, haptics", AlphaIcon.Palette),
    Sources("Customization", "Sources & Artwork", "Metadata status, AniList and optional TMDB", AlphaIcon.Layers),
    Extensions("Customization", "Extensions", "Repositories, native JS providers and runtime", AlphaIcon.Tune),
    Discord("Customization", "Discord Rich Presence", "Show what you are watching on Discord", AlphaIcon.Info),
    Storage("Customization", "Storage", "Artwork cache, metadata cache and history", AlphaIcon.Storage),
    About("Customization", "About", "Version, credits and open source licenses", AlphaIcon.Info),
}

internal data class SettingsSearchEntry(
    val prefKey: String,
    val category: SettingsPage,
    val title: String,
    val subtitle: String,
    val keywords: String,
)

internal object StillSettingsIndex {
    val entries: List<SettingsSearchEntry> = listOf(
        // Watching
        SettingsSearchEntry(
            prefKey = "watching.engine",
            category = SettingsPage.Watching,
            title = "Playback engine",
            subtitle = "Auto, Media3 ExoPlayer, or native libmpv",
            keywords = "player engine media3 exoplayer libmpv mpv decoder",
        ),
        SettingsSearchEntry(
            prefKey = "watching.quality",
            category = SettingsPage.Watching,
            title = "Quality preference",
            subtitle = "Auto, 1080p, 720p, or 480p",
            keywords = "resolution video quality 1080p 720p 480p adaptive stream",
        ),
        SettingsSearchEntry(
            prefKey = "watching.auto_next",
            category = SettingsPage.Watching,
            title = "Auto-next episode",
            subtitle = "Automatically advance when an episode finishes",
            keywords = "autoplay next episode continuous watching",
        ),
        SettingsSearchEntry(
            prefKey = "watching.resume_mode",
            category = SettingsPage.Watching,
            title = "Resume behavior",
            subtitle = "Always resume, ask, or start over",
            keywords = "resume progress checkpoint position start over",
        ),
        // Player Controls
        SettingsSearchEntry(
            prefKey = "controls.seek_interval",
            category = SettingsPage.Controls,
            title = "Seek interval",
            subtitle = "Jump 5s, 10s, 15s, or 30s per tap",
            keywords = "skip forward rewind seek seconds duration",
        ),
        SettingsSearchEntry(
            prefKey = "controls.auto_hide",
            category = SettingsPage.Controls,
            title = "Controls auto-hide",
            subtitle = "Hide player overlay after 2s, 3s, 5s, or never",
            keywords = "overlay timeout hide controls timer never",
        ),
        SettingsSearchEntry(
            prefKey = "controls.double_tap",
            category = SettingsPage.Controls,
            title = "Double-tap seek",
            subtitle = "Double-tap left or right side to seek",
            keywords = "double tap gesture seek skip sides",
        ),
        SettingsSearchEntry(
            prefKey = "controls.brightness_gesture",
            category = SettingsPage.Controls,
            title = "Brightness gesture",
            subtitle = "Swipe vertically on left edge to adjust brightness",
            keywords = "screen brightness swipe gesture left side",
        ),
        SettingsSearchEntry(
            prefKey = "controls.volume_gesture",
            category = SettingsPage.Controls,
            title = "Volume gesture",
            subtitle = "Swipe vertically on right edge to adjust volume",
            keywords = "audio volume swipe gesture right side",
        ),
        SettingsSearchEntry(
            prefKey = "controls.default_orientation",
            category = SettingsPage.Controls,
            title = "Default player orientation",
            subtitle = "Choose portrait or landscape when opening playback",
            keywords = "orientation portrait landscape rotate fullscreen player",
        ),
        SettingsSearchEntry(
            prefKey = "controls.fit_mode",
            category = SettingsPage.Controls,
            title = "Default screen fit",
            subtitle = "Fit, Crop, or Stretch video framing",
            keywords = "aspect ratio fit crop stretch zoom video",
        ),
        // Audio & Subtitles
        SettingsSearchEntry(
            prefKey = "tracks.audio",
            category = SettingsPage.Tracks,
            title = "Preferred audio",
            subtitle = "Auto, Japanese, or English audio track",
            keywords = "audio language sub dub japanese english track",
        ),
        SettingsSearchEntry(
            prefKey = "tracks.subtitle",
            category = SettingsPage.Tracks,
            title = "Preferred subtitles",
            subtitle = "Auto, English, Japanese, or Off",
            keywords = "captions subtitle language english japanese off",
        ),
        SettingsSearchEntry(
            prefKey = "tracks.subtitle_size",
            category = SettingsPage.Tracks,
            title = "Subtitle Studio",
            subtitle = "Presets, size, margin, and timing",
            keywords = "caption font size scale delay timing pair forced signs ass margin opacity",
        ),
        SettingsSearchEntry(
            prefKey = "tracks.subtitle_color",
            category = SettingsPage.Tracks,
            title = "Subtitle color",
            subtitle = "White, Warm Cream, Yellow, or Mint",
            keywords = "caption color white cream yellow mint tint",
        ),
        SettingsSearchEntry(
            prefKey = "tracks.subtitle_edge",
            category = SettingsPage.Tracks,
            title = "Subtitle edge style",
            subtitle = "Outline, Shadow, Both, or None",
            keywords = "caption border outline shadow box background",
        ),
        // Appearance
        SettingsSearchEntry(
            prefKey = "appearance.theme_mode",
            category = SettingsPage.Appearance,
            title = "Theme mode",
            subtitle = "Still Dark, AMOLED Black, Light, or Follow System",
            keywords = "dark mode amoled light theme system appearance",
        ),
        SettingsSearchEntry(
            prefKey = "appearance.surface_source",
            category = SettingsPage.Appearance,
            title = "Surface color source",
            subtitle = "STILL Original or full Material You dynamic surfaces",
            keywords = "surface background dynamic color material you wallpaper",
        ),
        SettingsSearchEntry(
            prefKey = "appearance.color_source",
            category = SettingsPage.Appearance,
            title = "Accent color source",
            subtitle = "Still Mint, Material You, Presets, or Custom color",
            keywords = "dynamic color material you mint preset custom accent",
        ),
        SettingsSearchEntry(
            prefKey = "appearance.accent_preset",
            category = SettingsPage.Appearance,
            title = "Accent presets",
            subtitle = "Mint, Lavender, Ocean Blue, Rose, Amber, Neutral",
            keywords = "color swatch palette lavender ocean rose amber neutral",
        ),
        SettingsSearchEntry(
            prefKey = "appearance.custom_color",
            category = SettingsPage.Appearance,
            title = "Custom accent color",
            subtitle = "Pick a swatch or enter a hex color code",
            keywords = "hex color custom accent picker rgb",
        ),
        SettingsSearchEntry(
            prefKey = "appearance.blur",
            category = SettingsPage.Appearance,
            title = "Background blur",
            subtitle = "Frosted glass navigation bar and sheets",
            keywords = "haze glass blur transparency frosted",
        ),
        SettingsSearchEntry(
            prefKey = "appearance.blur_intensity",
            category = SettingsPage.Appearance,
            title = "Blur intensity",
            subtitle = "Adjust glass blur strength from 0.4× to 1.2×",
            keywords = "blur strength slider radius glass intensity",
        ),
        SettingsSearchEntry(
            prefKey = "appearance.ambient_glow",
            category = SettingsPage.Appearance,
            title = "Ambient artwork glow",
            subtitle = "Subtle atmospheric backdrop tint behind featured cards",
            keywords = "ambient glow backdrop tint lighting",
        ),
        SettingsSearchEntry(
            prefKey = "appearance.title_artwork",
            category = SettingsPage.Appearance,
            title = "Title logos",
            subtitle = "Display verified TMDB title logos when a credential is configured",
            keywords = "title logo artwork text tmdb featured hero details",
        ),
        SettingsSearchEntry(
            prefKey = "appearance.poster_layout",
            category = SettingsPage.Appearance,
            title = "Poster layout",
            subtitle = "Choose portrait covers or landscape banners on Home",
            keywords = "poster layout portrait landscape banner cover cards home",
        ),
        SettingsSearchEntry(
            prefKey = "appearance.motion",
            category = SettingsPage.Appearance,
            title = "Expressive motion",
            subtitle = "Spring physics and Material 3 expressive transitions",
            keywords = "animations reduced motion spring expressive",
        ),
        SettingsSearchEntry(
            prefKey = "appearance.haptics",
            category = SettingsPage.Appearance,
            title = "Haptic feedback",
            subtitle = "Subtle tactile confirmation on buttons and switches",
            keywords = "vibration touch haptics tactile feedback",
        ),
        SettingsSearchEntry(
            prefKey = "appearance.reset",
            category = SettingsPage.Appearance,
            title = "Reset appearance",
            subtitle = "Restore Still Dark, Still Mint, blur and motion defaults",
            keywords = "reset defaults restore theme appearance",
        ),
        // Sources & Artwork
        SettingsSearchEntry(
            prefKey = "sources.tmdb_enhancement",
            category = SettingsPage.Sources,
            title = "TMDB artwork enhancement",
            subtitle = "Optional backdrop and poster enhancement with verified matches",
            keywords = "tmdb anilist artwork token api key posters backdrops",
        ),
        SettingsSearchEntry(
            prefKey = "sources.tmdb_token",
            category = SettingsPage.Sources,
            title = "TMDB API read token",
            subtitle = "Add, replace, or remove your encrypted TMDB credential",
            keywords = "tmdb token key credential encrypted keystore",
        ),
        // Extensions
        SettingsSearchEntry(
            prefKey = "extensions.installed",
            category = SettingsPage.Extensions,
            title = "Installed extensions",
            subtitle = "Enable, prioritize, configure, roll back, or remove providers",
            keywords = "extension plugin provider source js quickjs enable disable priority rollback",
        ),
        SettingsSearchEntry(
            prefKey = "extensions.repositories",
            category = SettingsPage.Extensions,
            title = "Extension repositories",
            subtitle = "Add, trust, refresh, or remove extension repositories",
            keywords = "repository repo manifest url trust refresh update extension",
        ),
        SettingsSearchEntry(
            prefKey = "extensions.runtime",
            category = SettingsPage.Extensions,
            title = "Extension runtime",
            subtitle = "QuickJS-NG worker pool status and extension cache control",
            keywords = "quickjs worker pool runtime cache memory throttle",
        ),
        // Storage
        SettingsSearchEntry(
            prefKey = "storage.cache_sizes",
            category = SettingsPage.Storage,
            title = "Cache usage",
            subtitle = "Inspect Coil artwork disk cache and Rust metadata cache",
            keywords = "coil image disk cache rust metadata catalog size bytes",
        ),
        SettingsSearchEntry(
            prefKey = "storage.clear_cache",
            category = SettingsPage.Storage,
            title = "Clear cache",
            subtitle = "Clear cached images and metadata without losing progress",
            keywords = "delete free space clear artwork metadata cache",
        ),
        SettingsSearchEntry(
            prefKey = "storage.clear_history",
            category = SettingsPage.Storage,
            title = "Viewing history",
            subtitle = "Clear saved episode viewing history entries",
            keywords = "history watched episodes clear remove progress",
        ),
        // Discord Rich Presence
        SettingsSearchEntry(
            prefKey = "discord.enabled",
            category = SettingsPage.Discord,
            title = "Enable Discord Rich Presence",
            subtitle = "Share your currently playing anime via Discord on Android",
            keywords = "discord rich presence rpc watching activity status",
        ),
        SettingsSearchEntry(
            prefKey = "discord.artwork",
            category = SettingsPage.Discord,
            title = "Show anime artwork",
            subtitle = "Display anime cover art as the Discord activity image",
            keywords = "discord artwork cover image poster",
        ),
        SettingsSearchEntry(
            prefKey = "discord.episode",
            category = SettingsPage.Discord,
            title = "Show episode information",
            subtitle = "Display episode number and title in Discord",
            keywords = "discord episode number title details",
        ),
        SettingsSearchEntry(
            prefKey = "discord.progress",
            category = SettingsPage.Discord,
            title = "Show playback progress",
            subtitle = "Display playback timestamps on your Discord activity",
            keywords = "discord timestamps progress duration time",
        ),
        SettingsSearchEntry(
            prefKey = "discord.paused",
            category = SettingsPage.Discord,
            title = "Show presence while paused",
            subtitle = "Keep a paused card visible briefly when playback pauses",
            keywords = "discord paused status keep visible",
        ),
        SettingsSearchEntry(
            prefKey = "discord.status",
            category = SettingsPage.Discord,
            title = "Connection status",
            subtitle = "View Discord IPC status and reconnect if needed",
            keywords = "discord status reconnect connection ipc",
        ),
        // About
        SettingsSearchEntry(
            prefKey = "about.version",
            category = SettingsPage.About,
            title = "App version",
            subtitle = "Installed Still build version and code",
            keywords = "version build number still info",
        ),
        SettingsSearchEntry(
            prefKey = "about.credits",
            category = SettingsPage.About,
            title = "Credits & attributions",
            subtitle = "AniList, TMDB, Media3, libmpv/FFmpeg, Haze, Coil",
            keywords = "credits anilist tmdb media3 libmpv ffmpeg haze coil",
        ),
        SettingsSearchEntry(
            prefKey = "about.licenses",
            category = SettingsPage.About,
            title = "Open source licenses",
            subtitle = "Inspect GPL-3.0, Apache-2.0, MIT and LGPL-2.1+ notices",
            keywords = "open source licenses gpl gplv3 apache mit lgpl legal source code notices",
        ),
    )

    fun search(query: String): List<SettingsSearchEntry> {
        val needle = query.trim().lowercase(Locale.US)
        if (needle.isEmpty()) return emptyList()
        val tokens = needle.split(Regex("\\s+")).filter { it.isNotEmpty() }
        return entries
            .mapNotNull { entry ->
                val titleLower = entry.title.lowercase(Locale.US)
                val subtitleLower = entry.subtitle.lowercase(Locale.US)
                val categoryLower = entry.category.title.lowercase(Locale.US)
                val keywordsLower = entry.keywords.lowercase(Locale.US)
                val haystack = "$titleLower $subtitleLower $categoryLower $keywordsLower"
                if (!tokens.all { token -> haystack.contains(token) }) return@mapNotNull null

                val score = when {
                    titleLower.startsWith(needle) -> 400
                    titleLower.contains(needle) -> 300
                    subtitleLower.contains(needle) -> 200
                    categoryLower.contains(needle) -> 150
                    else -> 100
                }
                score to entry
            }
            .sortedWith(
                compareByDescending<Pair<Int, SettingsSearchEntry>> { it.first }
                    .thenBy { it.second.category.ordinal }
                    .thenBy { it.second.title },
            )
            .map { it.second }
    }
}

internal fun parseHexColorArgb(raw: String): Long? {
    val clean = raw.trim().removePrefix("#").uppercase(Locale.US)
    if (clean.length != 6 && clean.length != 8) return null
    val parsed = clean.toLongOrNull(16) ?: return null
    return if (clean.length == 6) parsed or 0xFF000000L else parsed or 0xFF000000L
}

internal fun formatHexColor(argb: Long): String {
    val rgb = argb and 0x00FFFFFFL
    return String.format(Locale.US, "#%06X", rgb)
}

internal fun formatCacheBytes(bytes: Long): String {
    val safe = bytes.coerceAtLeast(0L)
    return when {
        safe < 1024L -> "$safe B"
        safe < 1024L * 1024L -> String.format(Locale.US, "%.1f KB", safe / 1024.0)
        else -> String.format(Locale.US, "%.1f MB", safe / (1024.0 * 1024.0))
    }
}

internal fun calculateDirectoryBytes(directory: File): Long {
    if (!directory.exists()) return 0L
    if (directory.isFile) return directory.length()
    var total = 0L
    val stack = ArrayDeque<File>()
    stack.add(directory)
    while (stack.isNotEmpty()) {
        val current = stack.removeLast()
        val children = current.listFiles() ?: continue
        for (child in children) {
            if (child.isDirectory) {
                stack.addLast(child)
            } else if (child.isFile) {
                total += child.length()
            }
        }
    }
    return total
}

@Composable
internal fun AlphaSettings(
    configured: Boolean,
    connection: ArtworkConnection,
    saving: Boolean,
    enhancement: Boolean,
    onRetry: () -> Unit,
    setEnhancement: (Boolean) -> Unit,
    blur: Boolean,
    onBlur: (Boolean) -> Unit,
    motion: Boolean,
    onMotion: (Boolean) -> Unit,
    onToken: suspend (String) -> String?,
) {
    val palette = LocalStillPalette.current
    val context = LocalContext.current
    val store = remember(context.applicationContext) { StillPreferencesStore.get(context.applicationContext) }
    val database = remember(context.applicationContext) { StillDatabase.get(context.applicationContext) }
    val themeConfig by store.themeConfig.collectAsState()
    val playbackPrefs by store.playbackPreferences.collectAsState()
    val progressVersion by StillDatabase.progressVersion.collectAsState()

    val scope = rememberCoroutineScope()
    var query by rememberSaveable { mutableStateOf("") }
    var activePage by rememberSaveable { mutableStateOf<SettingsPage?>(null) }
    var highlightedPrefKey by rememberSaveable { mutableStateOf<String?>(null) }

    // Keep legacy callbacks from Catalog.kt synchronized if external state changes them.
    LaunchedEffect(blur) {
        if (themeConfig.blurEnabled != blur) store.setBlurEnabled(blur)
    }
    LaunchedEffect(motion) {
        if (themeConfig.expressiveMotion != motion) store.setExpressiveMotion(motion)
    }

    var tokenResult by remember { mutableStateOf<String?>(null) }
    var changingToken by remember { mutableStateOf(false) }
    var tokenInput by remember { mutableStateOf("") }


    var artworkCacheBytes by remember { mutableStateOf<Long?>(null) }
    var metadataCacheBytes by remember { mutableStateOf<Long?>(null) }
    var historyCount by remember { mutableIntStateOf(0) }
    var clearingCache by remember { mutableStateOf(false) }
    var confirmingHistoryClear by remember { mutableStateOf(false) }
    var confirmingResetAppearance by remember { mutableStateOf(false) }
    var storageMessage by remember { mutableStateOf<String?>(null) }
    var licensesDialogOpen by remember { mutableStateOf(false) }

    LaunchedEffect(activePage, progressVersion) {
        if (activePage == SettingsPage.Storage) {
            val loader = SingletonImageLoader.get(context)
            val (artBytes, metaBytes, histSize) = withContext(Dispatchers.IO) {
                val art = loader.diskCache?.size ?: 0L
                val meta = calculateDirectoryBytes(File(context.cacheDir, "catalog-v1"))
                val history = database.getViewingHistory(500).size
                Triple(art, meta, history)
            }
            artworkCacheBytes = artBytes
            metadataCacheBytes = metaBytes
            historyCount = histSize
        }
    }

    LaunchedEffect(highlightedPrefKey, activePage) {
        if (highlightedPrefKey != null && activePage != null) {
            delay(2200)
            highlightedPrefKey = null
        }
    }

    val focusManager = LocalFocusManager.current
    val searchMatches = remember(query) { StillSettingsIndex.search(query) }
    val folders = SettingsPage.entries

    fun openSettingsPage(page: SettingsPage, key: String? = null) {
        focusManager.clearFocus()
        tokenResult = null
        storageMessage = null
        confirmingHistoryClear = false
        changingToken = false
        tokenInput = ""
        highlightedPrefKey = key
        activePage = page
    }

    val rootScroll = rememberScrollState()
    val effectiveMotion = LocalStillMotionEnabled.current
    val density = LocalDensity.current
    val slidePx = remember(density) { with(density) { 12.dp.roundToPx() } }
    val screenWidthDp = LocalConfiguration.current.screenWidthDp
    val settingsTitleSize = (screenWidthDp * 0.10f).coerceIn(36f, 46f)
    val back: () -> Unit = {
        focusManager.clearFocus()
        activePage = null
        highlightedPrefKey = null
        tokenInput = ""
        confirmingHistoryClear = false
        confirmingResetAppearance = false
        licensesDialogOpen = false
    }
    BackHandler(enabled = activePage != null, onBack = back)

    Box(Modifier.fillMaxSize()) {
    AnimatedContent(
        targetState = activePage,
        transitionSpec = {
            if (!effectiveMotion) {
                EnterTransition.None togetherWith ExitTransition.None
            } else {
                val opening = targetState != null && initialState == null
                val dur = StillMotion.FolderEntranceMs
                if (opening) {
                    (fadeIn(tween(dur)) +
                        slideInHorizontally(tween(dur)) { slidePx } +
                        scaleIn(tween(dur), initialScale = 0.992f)) togetherWith
                        (fadeOut(tween(dur / 2)) +
                            slideOutHorizontally(tween(dur)) { -slidePx / 2 } +
                            scaleOut(tween(dur), targetScale = 0.992f))
                } else {
                    (fadeIn(tween(dur)) +
                        slideInHorizontally(tween(dur)) { -slidePx } +
                        scaleIn(tween(dur), initialScale = 0.992f)) togetherWith
                        (fadeOut(tween(dur / 2)) +
                            slideOutHorizontally(tween(dur)) { slidePx } +
                            scaleOut(tween(dur), targetScale = 0.992f))
                }
            }
        },
        label = "Settings folder transition",
    ) { selection ->
        if (selection == null) {
            Box(
                Modifier.fillMaxSize().statusBarsPadding().displayCutoutPadding(),
                contentAlignment = Alignment.TopCenter,
            ) {
                Column(
                    Modifier.widthIn(max = 760.dp).fillMaxWidth()
                        .verticalScroll(rootScroll)
                        .padding(start = 20.dp, end = 20.dp, top = 20.dp, bottom = LocalCatalogBottomPadding.current),
                    verticalArrangement = Arrangement.spacedBy(15.dp),
                ) {
                    StillBrandMark()
                    BasicText(
                        text = "Settings",
                        style = TextStyle(
                            color = palette.ink,
                            fontFamily = StillTitleFont,
                            fontSize = settingsTitleSize.sp,
                            fontWeight = FontWeight.ExtraBold,
                            letterSpacing = (-settingsTitleSize * 0.065f).sp,
                            lineHeight = (settingsTitleSize * 1.05f).sp,
                        ),
                    )
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 49.dp).clip(CircleShape)
                            .background(palette.surfaceHigh)
                            .padding(start = 16.dp, end = 13.dp, top = 5.dp, bottom = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        StillIcon(AlphaIcon.Search, palette.muted, Modifier.size(20.dp))
                        SettingsField(
                            value = query,
                            onChange = { query = it.take(100) },
                            hint = "Find a setting",
                            modifier = Modifier.weight(1f),
                            onImeAction = { focusManager.clearFocus() },
                        )
                        if (query.isNotEmpty()) {
                            StillIconButton(description = "Clear settings search", onClick = { query = "" },
                                size = 36.dp, border = false, containerColor = Color.Transparent) {
                                StillIcon(AlphaIcon.Close, palette.muted, Modifier.size(17.dp))
                            }
                        }
                    }

                    if (query.isBlank()) {
                        val groupedFolders = remember(folders) { folders.groupBy { it.group } }
                        Column(verticalArrangement = Arrangement.spacedBy(22.dp)) {
                            groupedFolders.forEach { (groupLabel, groupItems) ->
                                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    BasicText(
                                        text = groupLabel,
                                        modifier = Modifier.padding(start = 5.dp),
                                        style = TextStyle(
                                            color = palette.muted,
                                            fontFamily = StillTitleFont,
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            letterSpacing = 0.24.sp,
                                        ),
                                    )
                                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                        groupItems.forEachIndexed { index, folder ->
                                            SettingsFolderRow(
                                                title = folder.title,
                                                description = folder.subtitle,
                                                icon = folder.icon,
                                                index = index,
                                                count = groupItems.size,
                                                page = folder,
                                                onClick = { openSettingsPage(folder) },
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    } else if (searchMatches.isEmpty()) {
                        StillStatusCard("No matching settings", "Try a setting name or keyword.")
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            searchMatches.forEachIndexed { index, entry ->
                                SettingsFolderRow(
                                    title = entry.title,
                                    description = "${entry.category.title} · ${entry.subtitle}",
                                    icon = entry.category.icon,
                                    index = index,
                                    count = searchMatches.size,
                                    page = entry.category,
                                    onClick = { openSettingsPage(entry.category, entry.prefKey) },
                                )
                            }
                        }
                    }
                }
            }
        } else {
            Box(
                Modifier.fillMaxSize().statusBarsPadding().displayCutoutPadding(),
                contentAlignment = Alignment.TopCenter,
            ) {
                val pageScroll = key(selection) { rememberScrollState() }
                Column(
                    Modifier.widthIn(max = 760.dp).fillMaxWidth()
                        .verticalScroll(pageScroll)
                        .padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = LocalCatalogBottomPadding.current),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Row(
                        Modifier.fillMaxWidth().padding(bottom = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Box(
                            Modifier
                                .size(48.dp)
                                .clip(RoundedCornerShape(17.dp))
                                .background(palette.surfaceHigh)
                                .clickable(role = Role.Button, onClick = back)
                                .semantics { contentDescription = "Back to settings" },
                            contentAlignment = Alignment.Center,
                        ) {
                            StillIcon(AlphaIcon.Back, palette.ink, Modifier.size(20.dp))
                        }
                        Column(Modifier.weight(1f)) {
                            SettingsText("Settings", size = 12, weight = FontWeight.SemiBold, color = palette.muted)
                            BasicText(
                                selection.title,
                                style = TextStyle(
                                    color = palette.ink,
                                    fontFamily = StillTitleFont,
                                    fontSize = 32.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    letterSpacing = (-2.08).sp,
                                    lineHeight = 33.6.sp,
                                ),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    Box(Modifier.padding(bottom = 10.dp)) {
                        SettingsText(selection.subtitle, size = 13, color = palette.muted)
                    }

            when (selection) {
                SettingsPage.Watching -> WatchingSheetContent(
                    prefs = playbackPrefs,
                    store = store,
                    highlightedKey = highlightedPrefKey,
                )
                SettingsPage.Controls -> ControlsSheetContent(
                    prefs = playbackPrefs,
                    store = store,
                    highlightedKey = highlightedPrefKey,
                )
                SettingsPage.Tracks -> AudioSubtitlesSheetContent(
                    prefs = playbackPrefs,
                    store = store,
                    highlightedKey = highlightedPrefKey,
                )
                SettingsPage.Appearance -> AppearanceSheetContent(
                    config = themeConfig,
                    store = store,
                    highlightedKey = highlightedPrefKey,
                    onBlurSync = onBlur,
                    onMotionSync = onMotion,
                    onRequestResetAppearance = { confirmingResetAppearance = true },
                )
                SettingsPage.Sources -> SourcesSheetContent(
                    configured = configured,
                    connection = connection,
                    saving = saving,
                    enhancement = enhancement,
                    onRetry = onRetry,
                    setEnhancement = setEnhancement,
                    onStartChangeToken = {
                        changingToken = true
                        tokenResult = null
                    },
                    onRemoveToken = {
                        if (!saving) {
                            scope.launch {
                                tokenResult = onToken("")
                                changingToken = false
                                tokenInput = ""
                            }
                        }
                    },
                    tokenResult = tokenResult,
                    highlightedKey = highlightedPrefKey,
                )
                SettingsPage.Extensions -> ExtensionsSheetContent(
                    highlightedKey = highlightedPrefKey,
                )
                SettingsPage.Discord -> DiscordRichPresenceSheetContent(
                    store = store,
                    highlightedKey = highlightedPrefKey,
                )
                SettingsPage.Storage -> StorageSheetContent(
                    artworkCacheBytes = artworkCacheBytes,
                    metadataCacheBytes = metadataCacheBytes,
                    historyCount = historyCount,
                    clearingCache = clearingCache,
                    confirmingHistoryClear = confirmingHistoryClear,
                    storageMessage = storageMessage,
                    highlightedKey = highlightedPrefKey,
                    onClearCache = {
                        if (!clearingCache) {
                            clearingCache = true
                            storageMessage = null
                            scope.launch {
                                val loader = SingletonImageLoader.get(context)
                                val cleared = withContext(Dispatchers.IO) {
                                    loader.diskCache?.clear()
                                    val catalogCleared = clearCatalogCache()
                                    runCatching { StillDatabase.get(context).clearEpisodeCatalog() }
                                    catalogCleared
                                }
                                loader.memoryCache?.clear()
                                store.bumpCacheClearEpoch()
                                val (artBytes, metaBytes) = withContext(Dispatchers.IO) {
                                    (loader.diskCache?.size ?: 0L) to
                                        calculateDirectoryBytes(File(context.cacheDir, "catalog-v1"))
                                }
                                artworkCacheBytes = artBytes
                                metadataCacheBytes = metaBytes
                                storageMessage = if (cleared) "Image and metadata caches cleared" else "Could not clear all cached data"
                                clearingCache = false
                            }
                        }
                    },
                    onRequestClearHistory = { confirmingHistoryClear = true },
                    onCancelClearHistory = { confirmingHistoryClear = false },
                    onConfirmClearHistory = {
                        confirmingHistoryClear = false
                        scope.launch {
                            withContext(Dispatchers.IO) { database.clearHistory() }
                            historyCount = 0
                            storageMessage = "Viewing history cleared"
                        }
                    },
                )
                SettingsPage.About -> AboutSheetContent(
                    context = context,
                    licensesOpen = licensesDialogOpen,
                    onToggleLicenses = { licensesDialogOpen = !licensesDialogOpen },
                    highlightedKey = highlightedPrefKey,
                )
            }
            Spacer(Modifier.height(4.dp))
                }
            }
        }
    }

    if (confirmingResetAppearance) {
        StillConfirmDialog(
            title = "Reset appearance?",
            message = "Restore theme mode, accent colour, poster layout, blur, motion, and haptics back to STILL defaults.",
            confirmLabel = "Reset",
            destructive = false,
            icon = AlphaIcon.RestartAlt,
            onDismiss = { confirmingResetAppearance = false },
            onConfirm = {
                confirmingResetAppearance = false
                store.resetAppearanceToDefaults()
                onBlur(true)
                onMotion(true)
            },
        )
    }

    if (confirmingHistoryClear) {
        StillConfirmDialog(
            title = "Clear viewing history?",
            message = "Remove all $historyCount saved episode checkpoints from viewing history? Your watchlist and settings stay intact.",
            confirmLabel = "Clear history",
            destructive = true,
            icon = AlphaIcon.Delete,
            onDismiss = { confirmingHistoryClear = false },
            onConfirm = {
                confirmingHistoryClear = false
                scope.launch {
                    withContext(Dispatchers.IO) { database.clearHistory() }
                    historyCount = 0
                    storageMessage = "Viewing history cleared"
                }
            },
        )
    }

    if (changingToken) {
        val palette = LocalStillPalette.current
        StillSheet(
            onDismiss = {
                if (!saving) {
                    changingToken = false
                    tokenInput = ""
                }
            },
            eyebrow = "Sources & Artwork",
            title = if (configured) "Replace TMDB token" else "Add TMDB token",
            scrollableContent = true,
        ) {
            SettingsText(
                "Paste a TMDB v3 API key or v4 read token. Credentials are validated and stored encrypted on this device.",
                size = 13,
                color = palette.muted,
            )
            SettingsField(
                value = tokenInput,
                onChange = { tokenInput = it.take(4096) },
                hint = "TMDB API key or read token",
                secret = true,
                imeAction = ImeAction.Done,
                onImeAction = {
                    val value = tokenInput.trim()
                    if (value.isNotEmpty() && !saving) {
                        tokenInput = ""
                        scope.launch {
                            tokenResult = onToken(value)
                            changingToken = false
                        }
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(palette.surfaceHigh)
                    .border(1.dp, palette.borderStrong, RoundedCornerShape(16.dp))
                    .padding(14.dp),
            )
            SettingsActionButton(
                label = if (saving) "Validating…" else "Validate and save",
                accent = true,
                enabled = tokenInput.trim().isNotEmpty() && !saving,
                onClick = {
                    val value = tokenInput.trim()
                    if (value.isNotEmpty() && !saving) {
                        tokenInput = ""
                        scope.launch {
                            tokenResult = onToken(value)
                            changingToken = false
                        }
                    }
                },
            )
        }
    }
    }
}

@Composable
internal fun SettingRowBlock(
    prefKey: String,
    highlightedKey: String?,
    index: Int = 0,
    count: Int = 1,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val palette = LocalStillPalette.current
    val isHighlighted = prefKey == highlightedKey
    val bringIntoView = remember { BringIntoViewRequester() }
    LaunchedEffect(isHighlighted) {
        if (isHighlighted) {
            bringIntoView.bringIntoView()
        }
    }
    val bg by animateColorAsState(
        targetValue = if (isHighlighted) palette.accentDim else palette.surface,
        animationSpec = if (LocalStillMotionEnabled.current) StillMotion.colorEffect else tween(0),
        label = "Setting highlight bg",
    )
    Column(
        modifier = modifier
            .fillMaxWidth()
            .bringIntoViewRequester(bringIntoView)
            .clip(stillGroupedItemShape(index, count))
            .background(bg)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        content()
    }
}

@Composable
private fun WatchingSheetContent(
    prefs: StillPlaybackPreferences,
    store: StillPreferencesStore,
    highlightedKey: String?,
) {
    val palette = LocalStillPalette.current
    val mpvState by MpvEngineBridge.availabilityState.collectAsState()
    val mpvAvailable = mpvState == MpvAvailabilityState.Available
    val mpvSelectable = mpvAvailable || prefs.enginePreference == PlayerEnginePreference.LibMpv
    LaunchedEffect(Unit) {
        if (mpvState == MpvAvailabilityState.Unknown) {
            MpvEngineBridge.awaitAvailability()
        }
    }

    SettingRowBlock("watching.engine", highlightedKey, index = 0, count = 4) {
        SettingsText("Playback engine", size = 14, weight = FontWeight.SemiBold, color = palette.ink)
        StillSegmentedGroup(
            options = PlayerEnginePreference.entries,
            selected = prefs.enginePreference,
            labelOf = {
                when (it) {
                    PlayerEnginePreference.Auto -> "Auto"
                    PlayerEnginePreference.Media3 -> "Media3"
                    PlayerEnginePreference.LibMpv -> "Spyou-MPV"
                }
            },
            onSelect = { store.setEnginePreference(it) },
            isEnabled = { it != PlayerEnginePreference.LibMpv || mpvSelectable },
        )
        SettingsText(
            text = when (mpvState) {
                MpvAvailabilityState.Unknown, MpvAvailabilityState.Probing ->
                    "Checking Spyou-MPV availability…"
                MpvAvailabilityState.Available ->
                    "Auto uses Media3 ExoPlayer first and switches to Spyou-MPV on incompatible codecs."
                MpvAvailabilityState.Unavailable ->
                    "Media3 ExoPlayer is active. Spyou-MPV is not packaged for this device build."
            },
            size = 12,
            color = palette.muted,
        )
    }

    SettingRowBlock("watching.quality", highlightedKey, index = 1, count = 5) {
        SettingsText("Preferred quality", size = 14, weight = FontWeight.SemiBold, color = palette.ink)
        val qualities = listOf("auto" to "Auto", "1080p" to "1080p", "720p" to "720p", "480p" to "480p")
        StillSegmentedGroup(
            options = qualities.map { it.first },
            selected = prefs.qualityPreference,
            labelOf = { key -> qualities.firstOrNull { it.first == key }?.second ?: key },
            onSelect = { store.setQualityPreference(it) },
        )
    }

    SettingRowBlock("watching.auto_next", highlightedKey, index = 2, count = 5) {
        StillSwitchRow(
            label = "Auto-next episode",
            subtitle = "Automatically advance when an episode ends",
            checked = prefs.autoNext,
            grouped = true,
            onCheckedChange = { store.setAutoNext(it) },
        )
    }

    SettingRowBlock("watching.resume_mode", highlightedKey, index = 3, count = 5) {
        SettingsText("Resume behavior", size = 14, weight = FontWeight.SemiBold, color = palette.ink)
        val modes = listOf("always_resume" to "Always resume", "ask_or_resume" to "Ask", "start_over" to "Start over")
        StillSegmentedGroup(
            options = modes.map { it.first },
            selected = prefs.resumeMode,
            labelOf = { key -> modes.firstOrNull { it.first == key }?.second ?: "Ask" },
            onSelect = { store.setResumeMode(it) },
        )
    }

    SettingRowBlock("watching.player_badges", highlightedKey, index = 4, count = 5) {
        val badges = prefs.playerInfoBadges
        SettingsText("Player information badges", size = 14, weight = FontWeight.SemiBold, color = palette.ink)
        SettingsText("Show confirmed stream and engine badges unobtrusively in the player.", size = 12, color = palette.muted)
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            StillSwitchRow(
                label = "Show video quality",
                checked = badges.showQuality,
                grouped = true,
                onCheckedChange = { store.setPlayerInfoBadgePrefs(badges.copy(showQuality = it)) },
            )
            StillSwitchRow(
                label = "Show video codec",
                checked = badges.showCodec,
                grouped = true,
                onCheckedChange = { store.setPlayerInfoBadgePrefs(badges.copy(showCodec = it)) },
            )
            StillSwitchRow(
                label = "Show audio information",
                checked = badges.showAudio,
                grouped = true,
                onCheckedChange = { store.setPlayerInfoBadgePrefs(badges.copy(showAudio = it)) },
            )
            StillSwitchRow(
                label = "Show active playback engine",
                checked = badges.showEngine,
                grouped = true,
                onCheckedChange = { store.setPlayerInfoBadgePrefs(badges.copy(showEngine = it)) },
            )
            StillSwitchRow(
                label = "Show provider name",
                checked = badges.showProvider,
                grouped = true,
                onCheckedChange = { store.setPlayerInfoBadgePrefs(badges.copy(showProvider = it)) },
            )
        }
    }
}

@Composable
private fun ControlsSheetContent(
    prefs: StillPlaybackPreferences,
    store: StillPreferencesStore,
    highlightedKey: String?,
) {
    val palette = LocalStillPalette.current

    SettingRowBlock("controls.seek_interval", highlightedKey, index = 0, count = 6) {
        SettingsText("Seek interval", size = 14, weight = FontWeight.SemiBold, color = palette.ink)
        StillSegmentedGroup(
            options = listOf(5, 10, 15, 30),
            selected = prefs.seekIntervalSeconds,
            labelOf = { "${it}s" },
            onSelect = { store.setSeekIntervalSeconds(it) },
        )
    }

    SettingRowBlock("controls.auto_hide", highlightedKey, index = 1, count = 6) {
        SettingsText("Controls auto-hide", size = 14, weight = FontWeight.SemiBold, color = palette.ink)
        StillSegmentedGroup(
            options = listOf(2, 3, 5, 0),
            selected = prefs.autoHideSeconds,
            labelOf = { if (it <= 0) "Never" else "${it}s" },
            onSelect = { store.setAutoHideSeconds(it) },
        )
    }

    SettingRowBlock("controls.double_tap", highlightedKey, index = 2, count = 6) {
        StillSwitchRow(
            label = "Double-tap to seek",
            subtitle = "Tap left or right side of the player to jump ${prefs.seekIntervalSeconds}s",
            checked = prefs.doubleTapSeekEnabled,
            grouped = true,
            onCheckedChange = { store.setDoubleTapSeekEnabled(it) },
        )
    }

    SettingRowBlock("controls.brightness_gesture", highlightedKey, index = 3, count = 6) {
        StillSwitchRow(
            label = "Brightness gesture",
            subtitle = "Vertical swipe on left side adjusts screen brightness",
            checked = prefs.brightnessGestureEnabled,
            grouped = true,
            onCheckedChange = { store.setBrightnessGestureEnabled(it) },
        )
    }

    SettingRowBlock("controls.volume_gesture", highlightedKey, index = 4, count = 6) {
        StillSwitchRow(
            label = "Volume gesture",
            subtitle = "Vertical swipe on right side adjusts media volume",
            checked = prefs.volumeGestureEnabled,
            grouped = true,
            onCheckedChange = { store.setVolumeGestureEnabled(it) },
        )
    }

    SettingRowBlock("controls.default_orientation", highlightedKey, index = 5, count = 7) {
        SettingsText("Default player orientation", size = 14, weight = FontWeight.SemiBold, color = palette.ink)
        SettingsText(
            "Applies when opening a new session. Manual rotation still overrides per session.",
            size = 12,
            color = palette.muted,
        )
        StillSegmentedGroup(
            options = DefaultPlayerOrientation.entries,
            selected = prefs.defaultOrientation,
            labelOf = { it.label },
            onSelect = { store.setDefaultOrientation(it) },
        )
    }

    SettingRowBlock("controls.fit_mode", highlightedKey, index = 6, count = 7) {
        SettingsText("Default screen fit", size = 14, weight = FontWeight.SemiBold, color = palette.ink)
        StillSegmentedGroup(
            options = PlayerFitMode.entries,
            selected = prefs.defaultFitMode,
            labelOf = { it.label },
            onSelect = { store.setDefaultFitMode(it) },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AudioSubtitlesSheetContent(
    prefs: StillPlaybackPreferences,
    store: StillPreferencesStore,
    highlightedKey: String?,
) {
    val palette = LocalStillPalette.current

    SettingRowBlock("tracks.audio", highlightedKey, index = 0, count = 3) {
        SettingsText("Preferred audio", size = 14, weight = FontWeight.SemiBold, color = palette.ink)
        val audioOptions = listOf("" to "Auto", "ja" to "Japanese", "en" to "English")
        StillSegmentedGroup(
            options = audioOptions.map { it.first },
            selected = prefs.preferredAudio,
            labelOf = { code -> audioOptions.firstOrNull { it.first == code }?.second ?: "Auto" },
            onSelect = { store.setPreferredAudio(it) },
        )
    }

    SettingRowBlock("tracks.subtitle", highlightedKey, index = 1, count = 3) {
        SettingsText("Preferred subtitles", size = 14, weight = FontWeight.SemiBold, color = palette.ink)
        val subtitleOptions = listOf("" to "Auto", "en" to "English", "ja" to "Japanese", "off" to "Off")
        StillSegmentedGroup(
            options = subtitleOptions.map { it.first },
            selected = prefs.preferredSubtitle,
            labelOf = { code -> subtitleOptions.firstOrNull { it.first == code }?.second ?: "Auto" },
            onSelect = { store.setPreferredSubtitle(it) },
        )
    }

    SettingRowBlock(
        "tracks.subtitle_size",
        if (highlightedKey in listOf("tracks.subtitle_color", "tracks.subtitle_edge")) "tracks.subtitle_size" else highlightedKey,
        index = 2, count = 3,
    ) {
        SubtitleStudioControls(prefs.subtitleStyle, store::setSubtitleStyle)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AppearanceSheetContent(
    config: StillThemeConfig,
    store: StillPreferencesStore,
    highlightedKey: String?,
    onBlurSync: (Boolean) -> Unit,
    onMotionSync: (Boolean) -> Unit,
    onRequestResetAppearance: () -> Unit,
) {
    val palette = LocalStillPalette.current
    val focusManager = LocalFocusManager.current
    var hexInput by remember(config.customAccentArgb) { mutableStateOf(formatHexColor(config.customAccentArgb)) }
    var hexError by remember { mutableStateOf<String?>(null) }

    // Live theme & accent preview component
    Box(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(
                if (config.ambientGlow) {
                    Brush.radialGradient(
                        colors = listOf(palette.accent.copy(alpha = 0.22f), palette.background),
                    )
                } else {
                    SolidColor(palette.background)
                },
            )
            .border(1.dp, palette.borderStrong, RoundedCornerShape(18.dp))
            .padding(14.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    BasicText(
                        "Live Preview · ${config.mode.label}",
                        style = TextStyle(color = palette.ink, fontSize = 14.sp, fontWeight = FontWeight.SemiBold),
                    )
                    BasicText(
                        "Accent: ${config.accentSource.label}",
                        style = TextStyle(color = palette.muted, fontSize = 12.sp),
                    )
                }
                Box(
                    Modifier
                        .clip(RoundedCornerShape(percent = 50))
                        .background(palette.accent)
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    BasicText(
                        "Watch",
                        style = TextStyle(color = palette.onAccent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold),
                    )
                }
            }
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(palette.surfaceHigh)
                    .border(1.dp, palette.border, RoundedCornerShape(12.dp))
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BasicText(
                    "Surface card contrast",
                    style = TextStyle(color = palette.ink, fontSize = 12.5.sp, fontWeight = FontWeight.Medium),
                )
                BasicText(
                    if (config.blurEnabled) "Blur ${String.format(Locale.US, "%.1f×", config.blurIntensity)}" else "Solid",
                    style = TextStyle(color = palette.accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold),
                )
            }
        }
    }

    SettingRowBlock("appearance.theme_mode", highlightedKey, index = 0, count = 13) {
        SettingsText("Theme mode", size = 14, weight = FontWeight.SemiBold, color = palette.ink)
        StillSegmentedGroup(
            options = StillThemeMode.entries,
            selected = config.mode,
            labelOf = { it.label },
            onSelect = { store.setThemeMode(it) },
        )
    }

    SettingRowBlock("appearance.surface_source", highlightedKey, index = 1, count = 13) {
        SettingsText("Surface color source", size = 14, weight = FontWeight.SemiBold, color = palette.ink)
        val dynamicSupported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            StillSurfaceSource.entries.forEach { source ->
                val enabled = source != StillSurfaceSource.MaterialYou || dynamicSupported
                StillChip(
                    label = if (source == StillSurfaceSource.MaterialYou && !dynamicSupported) "Material You (12+)" else source.label,
                    selected = config.surfaceSource == source,
                    enabled = enabled,
                    onClick = { store.setSurfaceSource(source) },
                )
            }
        }
    }

    SettingRowBlock("appearance.color_source", highlightedKey, index = 2, count = 13) {
        SettingsText("Accent color source", size = 14, weight = FontWeight.SemiBold, color = palette.ink)
        val dynamicSupported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            StillAccentSource.entries.forEach { source ->
                val enabled = source != StillAccentSource.MaterialYou || dynamicSupported
                StillChip(
                    label = if (source == StillAccentSource.MaterialYou && !dynamicSupported) "Material You (12+)" else source.label,
                    selected = config.accentSource == source,
                    enabled = enabled,
                    onClick = { store.setAccentSource(source) },
                )
            }
        }
    }

    SettingRowBlock("appearance.accent_preset", highlightedKey, index = 3, count = 13) {
        SettingsText("Accent presets", size = 14, weight = FontWeight.SemiBold, color = palette.ink)
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            StillAccentPreset.entries.forEach { preset ->
                val selected = config.accentSource == StillAccentSource.Preset && config.accentPreset == preset
                val swatchColor = Color(preset.colorArgb)
                Row(
                    Modifier
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(if (selected) 20.dp else 14.dp))
                        .background(if (selected) palette.accentDim else palette.surfaceHigh)
                        .border(1.5.dp, if (selected) palette.accent else palette.border, RoundedCornerShape(if (selected) 20.dp else 14.dp))
                        .clickable(role = Role.RadioButton) { store.setAccentPreset(preset) }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        Modifier
                            .size(20.dp)
                            .clip(if (selected) RoundedCornerShape(7.dp) else CircleShape)
                            .background(swatchColor)
                            .border(1.dp, palette.borderStrong, if (selected) RoundedCornerShape(7.dp) else CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (selected) {
                            StillIcon(AlphaIcon.Check, resolveAccessibleOnAccent(swatchColor), Modifier.size(12.dp))
                        }
                    }
                    BasicText(
                        preset.label,
                        style = TextStyle(
                            fontFamily = StillTitleFont,
                            color = if (selected) palette.accent else palette.ink,
                            fontSize = 12.5.sp,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
                        ),
                    )
                }
            }
        }
    }

    SettingRowBlock("appearance.custom_color", highlightedKey, index = 4, count = 13) {
        SettingsText("Custom accent color", size = 14, weight = FontWeight.SemiBold, color = palette.ink)
        val customSwatches = listOf(0xFF4ECDC4L, 0xFF7B9EFFL, 0xFFFF8A80L, 0xFFFFD166L, 0xFFB39DDBL, 0xFF80CBC4L)
        Row(
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            customSwatches.forEach { argb ->
                val isSelected = config.accentSource == StillAccentSource.Custom &&
                    (config.customAccentArgb and 0x00FFFFFFL) == (argb and 0x00FFFFFFL)
                val swatchShape = if (isSelected) RoundedCornerShape(11.dp) else CircleShape
                Box(
                    Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .clickable(role = Role.RadioButton) {
                            hexError = null
                            hexInput = formatHexColor(argb)
                            store.setCustomAccentArgb(argb)
                        }
                        .semantics { contentDescription = "Custom swatch ${formatHexColor(argb)}" },
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        Modifier
                            .size(34.dp)
                            .clip(swatchShape)
                            .background(Color(argb))
                            .border(if (isSelected) 2.5.dp else 1.dp, if (isSelected) palette.ink else palette.borderStrong, swatchShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (isSelected) {
                            StillIcon(AlphaIcon.Check, resolveAccessibleOnAccent(Color(argb)), Modifier.size(16.dp))
                        }
                    }
                }
            }
        }
        val bringIntoView = remember { BringIntoViewRequester() }
        val coroutineScope = rememberCoroutineScope()
        Row(
            Modifier
                .fillMaxWidth()
                .bringIntoViewRequester(bringIntoView),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                Modifier
                    .size(26.dp)
                    .clip(CircleShape)
                    .background(Color((parseHexColorArgb(hexInput) ?: config.customAccentArgb).toInt()))
                    .border(1.dp, palette.borderStrong, CircleShape),
            )
            BasicTextField(
                value = hexInput,
                onValueChange = {
                    hexError = null
                    hexInput = it.take(9)
                },
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.Characters,
                    imeAction = ImeAction.Done,
                ),
                keyboardActions = KeyboardActions(
                    onDone = {
                        val parsed = parseHexColorArgb(hexInput)
                        if (parsed != null) {
                            store.setCustomAccentArgb(parsed)
                            hexError = null
                            focusManager.clearFocus()
                        } else {
                            hexError = "Enter a valid #RRGGBB hex color"
                        }
                    },
                ),
                textStyle = TextStyle(color = palette.ink, fontSize = 14.sp, fontWeight = FontWeight.Medium),
                cursorBrush = SolidColor(palette.accent),
                modifier = Modifier
                    .weight(1f)
                    .onFocusEvent { state ->
                        if (state.isFocused) coroutineScope.launch { bringIntoView.bringIntoView() }
                    }
                    .clip(RoundedCornerShape(12.dp))
                    .background(palette.surfaceHigh)
                    .border(1.dp, palette.border, RoundedCornerShape(12.dp))
                    .padding(horizontal = 12.dp, vertical = 10.dp),
            )
            StillChip(
                label = "Apply",
                selected = true,
                onClick = {
                    val parsed = parseHexColorArgb(hexInput)
                    if (parsed != null) {
                        store.setCustomAccentArgb(parsed)
                        hexError = null
                        focusManager.clearFocus()
                    } else {
                        hexError = "Enter a valid #RRGGBB hex color"
                    }
                },
            )
        }
        hexError?.let {
            SettingsText(it, size = 12, color = palette.error)
        }
    }

    SettingRowBlock("appearance.blur", highlightedKey, index = 5, count = 13) {
        StillSwitchRow(
            label = "Background blur",
            subtitle = "Frosted glass navigation capsule and modal sheets",
            checked = config.blurEnabled,
            grouped = true,
            onCheckedChange = {
                store.setBlurEnabled(it)
                onBlurSync(it)
            },
        )
    }

    SettingRowBlock("appearance.blur_intensity", highlightedKey, index = 6, count = 13) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SettingsText("Blur intensity", size = 14, weight = FontWeight.SemiBold, color = palette.ink)
            SettingsText(
                String.format(Locale.US, "%.2f×", config.blurIntensity),
                size = 12.5f.toInt(),
                weight = FontWeight.SemiBold,
                color = palette.accent,
            )
        }
        StillExpressiveSlider(
            value = config.blurIntensity,
            onValueChange = { store.setBlurIntensity(it) },
            enabled = config.blurEnabled,
            valueRange = StillPreferencesStore.MIN_BLUR_INTENSITY..StillPreferencesStore.MAX_BLUR_INTENSITY,
        )
    }

    SettingRowBlock("appearance.ambient_glow", highlightedKey, index = 7, count = 13) {
        StillSwitchRow(
            label = "Ambient artwork glow",
            subtitle = "Soft atmospheric highlight behind featured heroes",
            checked = config.ambientGlow,
            grouped = true,
            onCheckedChange = { store.setAmbientGlow(it) },
        )
    }

    SettingRowBlock("appearance.title_artwork", highlightedKey, index = 8, count = 13) {
        SettingsText("Title logos", size = 14, weight = FontWeight.SemiBold, color = palette.ink)
        StillSegmentedGroup(
            options = TitleArtworkMode.entries,
            selected = config.titleArtworkMode,
            labelOf = { it.label },
            onSelect = { store.setTitleArtworkMode(it) },
        )
        SettingsText(
            when (config.titleArtworkMode) {
                TitleArtworkMode.TextOnly -> "Always display the anime title as text."
                TitleArtworkMode.WhereverAppropriate -> "Display title logos in Home and Details heroes."
                TitleArtworkMode.HomeAndDetails -> "Display title logos only in Home and Details heroes."
            },
            size = 13,
            color = palette.muted,
        )
    }

    SettingRowBlock("appearance.poster_layout", highlightedKey, index = 9, count = 13) {
        SettingsText("Poster layout", size = 14, weight = FontWeight.SemiBold, color = palette.ink)
        SettingsText(
            "Choose portrait covers or landscape banners for Home shelves.",
            size = 12.5f.toInt(),
            color = palette.muted,
        )
        Row(
            Modifier.fillMaxWidth().padding(top = 2.dp).height(IntrinsicSize.Min).selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            PosterLayoutMode.entries.forEach { mode ->
                val selected = config.posterLayout == mode
                Column(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(if (selected) 20.dp else 14.dp))
                        .background(if (selected) palette.accentDim else palette.surfaceHigh)
                        .border(1.5.dp, if (selected) palette.accent else palette.border, RoundedCornerShape(if (selected) 20.dp else 14.dp))
                        .selectable(selected = selected, role = Role.RadioButton) { store.setPosterLayout(mode) }
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Row(
                        modifier = Modifier.height(36.dp),
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val cardBg = if (selected) palette.accent.copy(alpha = 0.35f) else palette.surfaceHighest
                        if (mode == PosterLayoutMode.Portrait) {
                            repeat(2) {
                                Box(Modifier.size(width = 20.dp, height = 28.dp).clip(RoundedCornerShape(5.dp)).background(cardBg))
                            }
                        } else {
                            Box(Modifier.size(width = 32.dp, height = 18.dp).clip(RoundedCornerShape(5.dp)).background(cardBg))
                            Box(Modifier.size(width = 32.dp, height = 18.dp).clip(RoundedCornerShape(5.dp)).background(cardBg))
                        }
                    }
                    BasicText(
                        mode.label,
                        style = TextStyle(
                            fontFamily = StillTitleFont,
                            color = if (selected) palette.accent else palette.ink,
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.SemiBold,
                        ),
                    )
                }
            }
        }
    }

    SettingRowBlock("appearance.metadata_badges", highlightedKey, index = 10, count = 14) {
        val badges = config.badgePrefs
        SettingsText("Metadata badges", size = 14, weight = FontWeight.SemiBold, color = palette.ink)
        SettingsText("Choose which expressive badges appear on posters, heroes, details, and search.", size = 12, color = palette.muted)
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            StillSwitchRow(
                label = "Show community ratings",
                checked = badges.showRatings,
                grouped = true,
                onCheckedChange = { store.setMetadataBadgePrefs(badges.copy(showRatings = it)) },
            )
            StillSwitchRow(
                label = "Show age certifications",
                subtitle = "Shown only when verified by an authorized source",
                checked = badges.showCertifications,
                grouped = true,
                onCheckedChange = { store.setMetadataBadgePrefs(badges.copy(showCertifications = it)) },
            )
            StillSwitchRow(
                label = "Show episode counts",
                checked = badges.showEpisodeCounts,
                grouped = true,
                onCheckedChange = { store.setMetadataBadgePrefs(badges.copy(showEpisodeCounts = it)) },
            )
            StillSwitchRow(
                label = "Show genres",
                checked = badges.showGenres,
                grouped = true,
                onCheckedChange = { store.setMetadataBadgePrefs(badges.copy(showGenres = it)) },
            )
            StillSwitchRow(
                label = "Show release status",
                checked = badges.showStatus,
                grouped = true,
                onCheckedChange = { store.setMetadataBadgePrefs(badges.copy(showStatus = it)) },
            )
            StillSwitchRow(
                label = "Show anime format",
                checked = badges.showFormat,
                grouped = true,
                onCheckedChange = { store.setMetadataBadgePrefs(badges.copy(showFormat = it)) },
            )
            StillSwitchRow(
                label = "Show release year",
                checked = badges.showYear,
                grouped = true,
                onCheckedChange = { store.setMetadataBadgePrefs(badges.copy(showYear = it)) },
            )
        }
    }

    SettingRowBlock("appearance.motion", highlightedKey, index = 11, count = 14) {
        StillSwitchRow(
            label = "Expressive motion",
            subtitle = "Spring physics and Material 3 expressive transitions",
            checked = config.expressiveMotion,
            grouped = true,
            onCheckedChange = {
                store.setExpressiveMotion(it)
                onMotionSync(it)
            },
        )
    }

    SettingRowBlock("appearance.haptics", highlightedKey, index = 11, count = 13) {
        StillSwitchRow(
            label = "Haptic feedback",
            subtitle = "Subtle tactile confirmation on switches and navigation",
            checked = config.hapticsEnabled,
            grouped = true,
            onCheckedChange = { store.setHapticsEnabled(it) },
        )
    }

    SettingRowBlock("appearance.reset", highlightedKey, index = 12, count = 13) {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(palette.secondaryButton)
                .border(1.dp, palette.border, RoundedCornerShape(14.dp))
                .clickable(role = Role.Button, onClick = onRequestResetAppearance)
                .padding(horizontal = 14.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SettingsText("Reset appearance to defaults", size = 14, weight = FontWeight.Bold, color = palette.ink)
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun SourcesSheetContent(
    configured: Boolean,
    connection: ArtworkConnection,
    saving: Boolean,
    enhancement: Boolean,
    onRetry: () -> Unit,
    setEnhancement: (Boolean) -> Unit,
    onStartChangeToken: () -> Unit,
    onRemoveToken: () -> Unit,
    tokenResult: String?,
    highlightedKey: String?,
) {
    val palette = LocalStillPalette.current
    val scope = rememberCoroutineScope()

    SettingRowBlock("sources.tmdb_enhancement", highlightedKey, index = 0, count = 2) {
        SettingsText("Artwork", size = 14, weight = FontWeight.SemiBold, color = palette.ink)
        SettingsText(
            "AniList artwork is included by default. Optionally add a TMDB read token for verified posters, backdrops, and title logos.",
            size = 12.5f.toInt(),
            color = palette.muted,
        )
        StillSwitchRow(
            label = "TMDB enhancement",
            subtitle = connection.message,
            checked = enhancement,
            enabled = configured && !saving,
            grouped = true,
            onCheckedChange = setEnhancement,
        )
        if (configured && enhancement && connection != ArtworkConnection.Checking && connection != ArtworkConnection.Connected) {
            SettingsActionButton("Retry TMDB connection", onClick = onRetry)
        }
    }

    SettingRowBlock("sources.tmdb_token", highlightedKey, index = 1, count = 2) {
        SettingsText("TMDB API read token", size = 14, weight = FontWeight.SemiBold, color = palette.ink)
        SettingsActionButton(
            label = if (configured) "Replace TMDB token" else "Add TMDB token",
            onClick = onStartChangeToken,
        )
        if (configured && !saving) {
            SettingsActionButton("Remove TMDB token", onClick = onRemoveToken)
        }
        if (saving) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                LoadingIndicator(Modifier.size(22.dp), color = palette.accent)
                SettingsText("Validating TMDB credential…", size = 13, color = palette.muted)
            }
        }
        tokenResult?.let { message ->
            SettingsText(
                message,
                size = 12.5f.toInt(),
                color = if (message.contains("rejected", ignoreCase = true) || message.contains("unavailable", ignoreCase = true) || message.contains("Could not", ignoreCase = true)) {
                    palette.error
                } else {
                    palette.accent
                },
            )
        }
    }
}

@Composable
private fun StorageSheetContent(
    artworkCacheBytes: Long?,
    metadataCacheBytes: Long?,
    historyCount: Int,
    clearingCache: Boolean,
    @Suppress("UNUSED_PARAMETER") confirmingHistoryClear: Boolean,
    storageMessage: String?,
    highlightedKey: String?,
    onClearCache: () -> Unit,
    onRequestClearHistory: () -> Unit,
    @Suppress("UNUSED_PARAMETER") onCancelClearHistory: () -> Unit,
    @Suppress("UNUSED_PARAMETER") onConfirmClearHistory: () -> Unit,
) {
    val palette = LocalStillPalette.current

    SettingRowBlock("storage.cache_sizes", highlightedKey, index = 0, count = 3) {
        SettingsText("Cache usage", size = 14, weight = FontWeight.SemiBold, color = palette.ink)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            SettingsText("Coil artwork disk cache", size = 13, color = palette.muted)
            SettingsText(artworkCacheBytes?.let(::formatCacheBytes) ?: "Measuring…", size = 13, weight = FontWeight.SemiBold, color = palette.ink)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            SettingsText("Rust metadata cache", size = 13, color = palette.muted)
            SettingsText(metadataCacheBytes?.let(::formatCacheBytes) ?: "Measuring…", size = 13, weight = FontWeight.SemiBold, color = palette.ink)
        }
    }

    SettingRowBlock("storage.clear_cache", highlightedKey, index = 1, count = 3) {
        SettingsText("Image & metadata cache", size = 14, weight = FontWeight.SemiBold, color = palette.ink)
        SettingsText(
            "Clears cached posters, backdrops, and metadata responses. Playback progress, watchlist, and history stay intact.",
            size = 12.5f.toInt(),
            color = palette.muted,
        )
        SettingsActionButton(
            label = if (clearingCache) "Clearing cache…" else "Clear cache",
            accent = true,
            enabled = !clearingCache,
            onClick = onClearCache,
        )
    }

    SettingRowBlock("storage.clear_history", highlightedKey, index = 2, count = 3) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            SettingsText("Viewing history", size = 14, weight = FontWeight.SemiBold, color = palette.ink)
            SettingsText("$historyCount ${if (historyCount == 1) "entry" else "entries"}", size = 12.5f.toInt(), color = palette.muted)
        }
        SettingsActionButton(
            label = "Clear viewing history",
            enabled = historyCount > 0,
            onClick = onRequestClearHistory,
        )
    }

    storageMessage?.let { msg ->
        SettingsText(msg, size = 13, color = palette.accent)
    }
}

@Composable
private fun AboutSheetContent(
    context: Context,
    licensesOpen: Boolean,
    onToggleLicenses: () -> Unit,
    highlightedKey: String?,
) {
    val palette = LocalStillPalette.current
    val versionSummary = remember(context) {
        runCatching {
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageInfo(
                    context.packageName,
                    PackageManager.PackageInfoFlags.of(0L),
                )
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(context.packageName, 0)
            }
            val name = info.versionName ?: "0.0.1"
            val code = info.longVersionCode
            "Version $name ($code)"
        }.getOrDefault("Version 0.0.1")
    }

    SettingRowBlock("about.version", highlightedKey, index = 0, count = 3) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            StillIcon(AlphaIcon.Brand, palette.accent, Modifier.size(24.dp))
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                SettingsText("still.", size = 17, weight = FontWeight.SemiBold, color = palette.ink)
                SettingsText(versionSummary, size = 12.5f.toInt(), color = palette.muted)
            }
        }
    }

    SettingRowBlock("about.credits", highlightedKey, index = 1, count = 3) {
        SettingsText("Credits & attributions", size = 14, weight = FontWeight.SemiBold, color = palette.ink)
        SettingsText("Anime catalog, airing schedule, and default artwork powered by AniList.", size = 12.5f.toInt(), color = palette.muted)
        SettingsText("This product uses the TMDB API but is not endorsed or certified by TMDB.", size = 12.5f.toInt(), color = palette.muted)
        SettingsText("Video playback powered by AndroidX Media3 and GPL-3.0 libmpv / FFmpeg (mpv-android-lib).", size = 12.5f.toInt(), color = palette.muted)
        SettingsText("Frosted glass effects by Haze · Image loading & caching by Coil 3.", size = 12.5f.toInt(), color = palette.muted)
        SettingsText("Source code: https://github.com/frmewtwo/Native-Anime-Android", size = 12f.toInt(), color = palette.muted)
    }

    SettingRowBlock("about.licenses", highlightedKey, index = 2, count = 3) {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clip(RoundedCornerShape(10.dp))
                .clickable(role = Role.Button, onClick = onToggleLicenses)
                .padding(vertical = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                SettingsText("Open source licenses", size = 14, weight = FontWeight.SemiBold, color = palette.ink)
                SettingsText(
                    if (licensesOpen) "Tap to collapse license summary" else "Tap to view component licenses",
                    size = 12,
                    color = palette.muted,
                )
            }
            StillIcon(AlphaIcon.Right, palette.muted, Modifier.size(16.dp))
        }
        AnimatedVisibility(visible = licensesOpen) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(palette.surfaceHigh)
                    .border(1.dp, palette.border, RoundedCornerShape(12.dp))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val notices = listOf(
                    "STILL (Native-Anime-Android)" to "GNU GPL v3.0",
                    "AndroidX & Jetpack Compose" to "Apache License 2.0",
                    "AndroidX Media3 ExoPlayer" to "Apache License 2.0",
                    "Coil 3 Image Loader & OkHttp" to "Apache License 2.0",
                    "Haze Blur" to "Apache License 2.0",
                    "Material Symbols Rounded" to "Apache License 2.0",
                    "Rust core & UniFFI bindings" to "MPL-2.0 / Apache-2.0 / MIT",
                    "QuickJS-NG & rquickjs runtime" to "MIT License",
                    "mpv-android-lib, mpv & FFmpeg" to "GPL-3.0 (enable-gpl, version3)",
                )
                notices.forEach { (lib, license) ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        SettingsText(lib, size = 12, weight = FontWeight.Medium, color = palette.ink)
                        Spacer(Modifier.width(8.dp))
                        SettingsText(license, size = 11.5f.toInt(), color = palette.muted)
                    }
                }
            }
        }
    }
}

@Composable
internal fun SettingsActionButton(
    label: String,
    accent: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val palette = LocalStillPalette.current
    val bg = when {
        !enabled -> palette.surfaceHigh
        accent -> palette.accent
        else -> palette.secondaryButton
    }
    val fg = when {
        !enabled -> palette.subtle
        accent -> palette.onAccent
        else -> palette.ink
    }
    Box(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(bg)
            .border(1.dp, if (accent && enabled) palette.accent else palette.border, RoundedCornerShape(14.dp))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        SettingsText(label, size = 14, weight = FontWeight.SemiBold, color = fg)
    }
}

@Composable
internal fun SettingsField(
    value: String,
    onChange: (String) -> Unit,
    hint: String,
    modifier: Modifier = Modifier,
    secret: Boolean = false,
    imeAction: ImeAction = ImeAction.Search,
    onImeAction: () -> Unit = {},
) {
    val palette = LocalStillPalette.current
    BasicTextField(
        value = value,
        onValueChange = onChange,
        modifier = modifier,
        singleLine = true,
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = if (secret) {
            KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = imeAction)
        } else {
            KeyboardOptions(imeAction = imeAction)
        },
        keyboardActions = KeyboardActions(
            onDone = { onImeAction() },
            onSearch = { onImeAction() },
        ),
        textStyle = TextStyle(color = palette.ink, fontSize = 14.sp),
        cursorBrush = SolidColor(palette.accent),
        decorationBox = { field ->
            Box(contentAlignment = Alignment.CenterStart) {
                if (value.isEmpty()) SettingsText(hint, size = 14, color = palette.muted)
                field()
            }
        },
    )
}

@Composable
internal fun SettingsText(
    text: String,
    size: Int = 15,
    weight: FontWeight = FontWeight.Normal,
    color: Color = LocalStillPalette.current.ink,
) {
    BasicText(text, style = TextStyle(color = color, fontSize = size.sp, fontFamily = StillTitleFont, fontWeight = weight))
}

@Composable
private fun settingsFolderAccent(page: SettingsPage): Color {
    val palette = LocalStillPalette.current
    return if (palette.isDark) {
        when (page) {
            SettingsPage.Watching -> palette.accent
            SettingsPage.Controls -> lerp(palette.accent, Color(0xFF9AD5C8), 0.35f)
            SettingsPage.Tracks -> StillForcedSubtitleAccent // amber
            SettingsPage.Appearance -> Color(0xFFD7C7F3) // lavender
            SettingsPage.Sources -> Color(0xFFB0D9EE) // ocean blue
            SettingsPage.Extensions -> Color(0xFFEFC0C9) // rose
            SettingsPage.Discord -> Color(0xFFC7C9FF) // soft indigo
            SettingsPage.Storage -> lerp(palette.muted, palette.accent, 0.45f)
            SettingsPage.About -> lerp(palette.ink, palette.accent, 0.35f)
        }
    } else {
        when (page) {
            SettingsPage.Watching -> palette.accent
            SettingsPage.Controls -> lerp(palette.accent, Color(0xFF1F6E61), 0.35f)
            SettingsPage.Tracks -> Color(0xFF9A6614)
            SettingsPage.Appearance -> Color(0xFF664CA4)
            SettingsPage.Sources -> Color(0xFF21668B)
            SettingsPage.Extensions -> Color(0xFF9E3B5C)
            SettingsPage.Discord -> Color(0xFF4752C4)
            SettingsPage.Storage -> lerp(palette.muted, palette.accent, 0.55f)
            SettingsPage.About -> lerp(palette.ink, palette.accent, 0.40f)
        }
    }
}

private fun settingsFolderIconShape(page: SettingsPage): Shape = when (page) {
    SettingsPage.Watching -> CircleShape
    SettingsPage.Controls -> RoundedCornerShape(14.dp)
    SettingsPage.Tracks -> RoundedCornerShape(16.dp)
    SettingsPage.Appearance -> RoundedCornerShape(topStart = 17.dp, topEnd = 17.dp, bottomEnd = 17.dp, bottomStart = 8.dp)
    SettingsPage.Sources -> RoundedCornerShape(topStart = 22.dp, topEnd = 9.dp, bottomEnd = 22.dp, bottomStart = 9.dp)
    SettingsPage.Extensions -> RoundedCornerShape(topStart = 12.dp, topEnd = 20.dp, bottomEnd = 12.dp, bottomStart = 20.dp)
    SettingsPage.Discord -> RoundedCornerShape(16.dp)
    SettingsPage.Storage -> RoundedCornerShape(16.dp)
    SettingsPage.About -> CircleShape
}

@Composable
private fun SettingsFolderRow(
    title: String,
    description: String?,
    icon: AlphaIcon,
    index: Int,
    count: Int,
    page: SettingsPage,
    onClick: () -> Unit,
) {
    val palette = LocalStillPalette.current
    val motion = LocalStillMotionEnabled.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val tint = settingsFolderAccent(page)
    val iconShape = settingsFolderIconShape(page)
    val iconContainerBg = lerp(palette.surfaceHigh, tint, 0.13f)
    val topCorner by animateDpAsState(
        targetValue = if (pressed || index == 0 || count == 1) 26.dp else 8.dp,
        animationSpec = if (motion) StillMotion.dpMorph else tween(0),
        label = "Folder row top corner",
    )
    val bottomCorner by animateDpAsState(
        targetValue = if (pressed || index == count - 1 || count == 1) 26.dp else 8.dp,
        animationSpec = if (motion) StillMotion.dpMorph else tween(0),
        label = "Folder row bottom corner",
    )
    val rowBg by animateColorAsState(
        targetValue = if (pressed) palette.surfaceHigh else palette.surface,
        animationSpec = if (motion) StillMotion.colorEffect else tween(0),
        label = "Folder row press bg",
    )
    val iconScale by animateFloatAsState(
        targetValue = if (pressed && motion) 1.07f else 1f,
        animationSpec = if (motion) StillMotion.spatialFast else tween(0),
        label = "Folder icon press scale",
    )
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 73.dp)
            .clip(RoundedCornerShape(topStart = topCorner, topEnd = topCorner, bottomStart = bottomCorner, bottomEnd = bottomCorner))
            .background(rowBg)
            .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick)
            .padding(horizontal = 15.dp, vertical = 13.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(43.dp)
                .graphicsLayer {
                    scaleX = iconScale
                    scaleY = iconScale
                }
                .background(iconContainerBg, iconShape),
            contentAlignment = Alignment.Center,
        ) {
            StillIcon(icon, tint, Modifier.size(21.dp))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            BasicText(
                text = title,
                style = TextStyle(
                    fontFamily = StillTitleFont,
                    color = palette.ink,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = (-0.4).sp,
                ),
            )
            if (!description.isNullOrBlank()) {
                BasicText(
                    text = description,
                    style = TextStyle(
                        fontFamily = StillTitleFont,
                        color = palette.muted,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Normal,
                        lineHeight = 16.8.sp,
                    ),
                )
            }
        }
        StillIcon(AlphaIcon.Right, palette.muted, Modifier.size(19.dp))
    }
}
