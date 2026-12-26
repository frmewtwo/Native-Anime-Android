package dev.nativeanime.alpha

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusEvent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.SingletonImageLoader
import kotlinx.coroutines.Dispatchers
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

private enum class SettingsPage(
    val title: String,
    val subtitle: String,
    val icon: AlphaIcon,
    val tile: Color,
    val keywords: String,
) {
    Playback("Playback", "Quality, engine, autoplay", AlphaIcon.Play, Color(0xFF2D4349), "engine media3 exoplayer auto next autoplay episode"),
    Controls("Player controls", "Gestures, seek and screen fit", AlphaIcon.Sliders, Color(0xFF473A30), "fit crop stretch side gestures double tap brightness volume"),
    Tracks("Audio & subtitles", "Preferred languages and subtitle size", AlphaIcon.Captions, Color(0xFF3E384B), "audio language japanese english subtitles captions size small medium large"),
    Sources("Sources", "AniList artwork and playback status", AlphaIcon.Layers, Color(0xFF2E433B), "anikoto anilist tmdb token api key artwork enhancement"),
    Appearance("Appearance", "Motion and blur", AlphaIcon.Palette, Color(0xFF3E384B), "expressive motion reduced animations background blur glass"),
    Storage("Storage", "Image and metadata cache", AlphaIcon.Storage, Color(0xFF2D4349), "clear cache disk image metadata memory storage"),
    About("About", "Version, credits and licenses", AlphaIcon.Info, Color(0xFF2D4349), "still version credits licenses anilist tmdb media3"),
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
    onPlaybackTest: (() -> Unit)?,
    onToken: suspend (String) -> String?,
) {
    var query by rememberSaveable { mutableStateOf("") }
    var page by rememberSaveable { mutableStateOf<SettingsPage?>(null) }
    val context = LocalContext.current
    val preferences = remember(context) { context.getSharedPreferences("playback_settings", Context.MODE_PRIVATE) }
    val scope = rememberCoroutineScope()
    var result by remember { mutableStateOf<String?>(null) }
    var changingToken by remember { mutableStateOf(false) }
    var tokenInput by remember { mutableStateOf("") }
    var clearing by remember { mutableStateOf(false) }
    var autoNext by remember { mutableStateOf(preferences.getBoolean("auto_next", false)) }
    var audio by remember { mutableStateOf(preferences.getString("audio", null).orEmpty()) }
    var subtitles by remember { mutableStateOf(preferences.getString("subtitles", null).orEmpty()) }
    var subtitleSize by remember { mutableStateOf(preferences.getString("subtitle_size", "Medium") ?: "Medium") }
    var fit by remember { mutableStateOf(preferences.getString("fit", "Fit") ?: "Fit") }
    var sideGestures by remember { mutableStateOf(preferences.getBoolean("side_gestures", true)) }
    var diskCacheBytes by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(page) {
        if (page == SettingsPage.Storage) {
            val loader = SingletonImageLoader.get(context)
            diskCacheBytes = withContext(Dispatchers.IO) { loader.diskCache?.size ?: 0L }
        }
    }
    val groups = listOf("Watching" to SettingsPage.entries.take(4), "App" to SettingsPage.entries.drop(4))

    Box(
        Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .statusBarsPadding()
            .displayCutoutPadding(),
        contentAlignment = Alignment.TopCenter,
    ) {
    Column(
        Modifier.widthIn(max = 680.dp).fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 14.dp, bottom = 16.dp + LocalCatalogBottomPadding.current),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        SettingsText("Settings", size = 34, weight = FontWeight.SemiBold)
        Row(
            Modifier.fillMaxWidth().heightIn(min = 54.dp).background(alphaPanel, RoundedCornerShape(27.dp))
                .padding(horizontal = 17.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            AlphaGlyph(AlphaIcon.Search, alphaMuted, Modifier.size(20.dp))
            SettingsField(
                value = query, onChange = { query = it.take(100) }, hint = "Find a setting",
                modifier = Modifier.weight(1f),
            )
        }
        for ((heading, entries) in groups) {
            val filtered = entries.filter {
                val needle = query.trim()
                needle.isEmpty() || "${it.title} ${it.subtitle} ${it.keywords}".contains(needle, ignoreCase = true)
            }
            if (filtered.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SettingsText(heading, size = 13, weight = FontWeight.SemiBold, color = alphaAccent)
                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        filtered.forEachIndexed { index, item ->
                            val top = if (index == 0) 21.dp else 6.dp
                            val bottom = if (index == filtered.lastIndex) 21.dp else 6.dp
                            Row(
                                Modifier.fillMaxWidth().heightIn(min = 68.dp)
                                    .clip(RoundedCornerShape(top, top, bottom, bottom)).background(alphaPanel)
                                    .clickable(role = Role.Button) {
                                        result = null
                                        changingToken = false
                                        tokenInput = ""
                                        page = item
                                    }.padding(horizontal = 13.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(13.dp),
                            ) {
                                Box(
                                    Modifier.size(42.dp).background(item.tile, RoundedCornerShape(15.dp)),
                                    contentAlignment = Alignment.Center,
                                ) { AlphaGlyph(item.icon, alphaAccent, Modifier.size(22.dp)) }
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    SettingsText(item.title, weight = FontWeight.SemiBold)
                                    SettingsText(item.subtitle, size = 12, color = alphaMuted)
                                }
                                AlphaGlyph(AlphaIcon.Right, alphaMuted, Modifier.size(17.dp))
                            }
                        }
                    }
                }
            }
        }
        if (onPlaybackTest != null && query.isBlank()) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SettingsText("QA & diagnostics", size = 13, weight = FontWeight.SemiBold, color = alphaAccent)
                SettingsButton("Play synthetic test episodes", onPlaybackTest)
            }
        }
    }
    }

    val selection = page ?: return
    AlphaSheet(onDismiss = {
        page = null
        tokenInput = ""
    }, blur = blur) {
        Column(
            Modifier.verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SettingsText(selection.title, size = 24, weight = FontWeight.SemiBold)
            when (selection) {
                SettingsPage.Playback -> {
                    StillStatusCard(
                        title = "Media3 ExoPlayer",
                        subtitle = "Automatic adaptive quality.",
                    )
                    SettingsSwitch("Autoplay next episode", autoNext) {
                        autoNext = it
                        preferences.edit().putBoolean("auto_next", it).apply()
                    }
                }
                SettingsPage.Controls -> {
                    SettingsText("Screen fit", weight = FontWeight.SemiBold)
                    Choices(listOf("Fit", "Crop", "Stretch"), fit) {
                        fit = it
                        preferences.edit().putString("fit", it).apply()
                    }
                    SettingsSwitch("Side gestures", sideGestures) {
                        sideGestures = it
                        preferences.edit().putBoolean("side_gestures", it).apply()
                    }
                    SettingsText("Double-tap sides to seek 10s. Drag left/right sides for brightness and volume.", color = alphaMuted)
                }
                SettingsPage.Tracks -> {
                    SettingsText("Preferred audio", weight = FontWeight.SemiBold)
                    Choices(listOf("Auto", "Japanese", "English"), languageLabel(audio)) {
                        audio = languageCode(it)
                        preferences.edit().putString("audio", audio).apply()
                    }
                    SettingsText("Preferred subtitles", weight = FontWeight.SemiBold)
                    Choices(listOf("Auto", "English", "Japanese", "Off"), languageLabel(subtitles)) {
                        subtitles = languageCode(it)
                        preferences.edit().putString("subtitles", subtitles).apply()
                    }
                    SettingsText("Subtitle size", weight = FontWeight.SemiBold)
                    Choices(listOf("Small", "Medium", "Large"), subtitleSize) {
                        subtitleSize = it
                        preferences.edit().putString("subtitle_size", it).apply()
                    }
                }
                SettingsPage.Sources -> {
                    StillStatusCard(
                        title = "Streaming unavailable",
                        subtitle = "Playback is currently unavailable. Please try again later.",
                    )
                    SettingsText("Artwork", weight = FontWeight.SemiBold)
                    SettingsText("AniList artwork is included by default. TMDB can enhance verified matches when configured.", color = alphaMuted)
                    SettingsSwitch("TMDB enhancement", enhancement, enabled = configured && !saving, change = setEnhancement)
                    SettingsText(connection.message, color = alphaMuted)
                    if (configured && enhancement && connection != ArtworkConnection.Checking && connection != ArtworkConnection.Connected) {
                        SettingsButton("Retry connection", onRetry)
                    }
                    if (!changingToken) {
                        SettingsButton(if (configured) "Replace TMDB token" else "Add TMDB token") {
                            changingToken = true
                            result = null
                        }
                    }
                    if (changingToken) {
                        val bringIntoView = remember { BringIntoViewRequester() }
                        Column(
                            Modifier.fillMaxWidth().bringIntoViewRequester(bringIntoView),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            SettingsField(
                                value = tokenInput,
                                onChange = { tokenInput = it.take(4096) },
                                hint = "TMDB API read token",
                                secret = true,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .onFocusEvent { focusState ->
                                        if (focusState.isFocused) {
                                            scope.launch { bringIntoView.bringIntoView() }
                                        }
                                    }
                                    .background(alphaPanel, RoundedCornerShape(12.dp))
                                    .padding(14.dp),
                            )
                            if (tokenInput.isNotBlank() && !saving) SettingsButton("Validate and save") {
                                val value = tokenInput.trim()
                                tokenInput = ""
                                scope.launch {
                                    result = onToken(value)
                                    changingToken = false
                                }
                            }
                        }
                    }
                    if (configured && !saving) SettingsButton("Remove TMDB token") {
                        scope.launch {
                            result = onToken("")
                            changingToken = false
                            tokenInput = ""
                        }
                    }
                    if (saving) SettingsText("Checking artwork settings…", color = alphaMuted)
                    result?.let { SettingsText(it, color = alphaMuted) }
                }
                SettingsPage.Appearance -> {
                    SettingsSwitch("Expressive motion", motion, change = onMotion)
                    SettingsSwitch("Background blur", blur, change = onBlur)
                }
                SettingsPage.Storage -> {
                    SettingsText("Image and metadata cache", weight = FontWeight.SemiBold)
                    diskCacheBytes?.let { bytes ->
                        SettingsText("Artwork cache · ${formatCacheBytes(bytes)}", color = alphaMuted)
                    }
                    SettingsText("Clearing cached data keeps playback progress and preferences.", color = alphaMuted)
                    SettingsButton(if (clearing) "Clearing cache…" else "Clear cache") {
                        if (!clearing) {
                            clearing = true
                            scope.launch {
                                val loader = SingletonImageLoader.get(context)
                                val cleared = withContext(Dispatchers.IO) {
                                    loader.diskCache?.clear()
                                    clearCatalogCache()
                                }
                                loader.memoryCache?.clear()
                                diskCacheBytes = withContext(Dispatchers.IO) { loader.diskCache?.size ?: 0L }
                                result = if (cleared) "Cache cleared" else "Could not clear all cached data"
                                clearing = false
                            }
                        }
                    }
                    result?.let { SettingsText(it, color = alphaMuted) }
                }
                SettingsPage.About -> {
                    SettingsText("still.", weight = FontWeight.SemiBold)
                    SettingsText("Anime metadata and default artwork provided by AniList.", color = alphaMuted)
                    SettingsText("This product uses the TMDB API but is not endorsed or certified by TMDB.", color = alphaMuted)
                    SettingsText("Playback powered by AndroidX Media3.", color = alphaMuted)
                }
            }
        }
    }
}

private fun formatCacheBytes(bytes: Long): String = when {
    bytes < 1024L -> "$bytes B"
    bytes < 1024L * 1024L -> String.format(java.util.Locale.US, "%.1f KB", bytes / 1024.0)
    else -> String.format(java.util.Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
}

private fun languageCode(label: String): String = when (label) {
    "Japanese" -> "ja"
    "English" -> "en"
    "Off" -> "off"
    else -> ""
}

private fun languageLabel(code: String): String = when (code) {
    "ja" -> "Japanese"
    "en" -> "English"
    "off" -> "Off"
    else -> "Auto"
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Choices(entries: List<String>, selected: String, onSelect: (String) -> Unit) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        entries.forEach { entry ->
            StillChip(label = entry, selected = entry == selected, onClick = { onSelect(entry) })
        }
    }
}

@Composable
private fun SettingsSwitch(label: String, checked: Boolean, enabled: Boolean = true, change: (Boolean) -> Unit) {
    StillSwitchRow(label = label, checked = checked, enabled = enabled, onCheckedChange = change)
}

@Composable
private fun SettingsButton(label: String, action: () -> Unit) {
    Box(Modifier.clip(RoundedCornerShape(16.dp)).background(alphaPanel)
        .clickable(role = Role.Button, onClick = action).padding(horizontal = 14.dp, vertical = 12.dp)) {
        SettingsText(label, weight = FontWeight.SemiBold)
    }
}

@Composable
private fun SettingsField(
    value: String,
    onChange: (String) -> Unit,
    hint: String,
    modifier: Modifier = Modifier,
    secret: Boolean = false,
) {
    BasicTextField(
        value = value, onValueChange = onChange, modifier = modifier, singleLine = true,
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = if (secret) {
            KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done)
        } else {
            KeyboardOptions(imeAction = ImeAction.Search)
        },
        textStyle = TextStyle(color = alphaInk, fontSize = 14.sp), cursorBrush = SolidColor(alphaAccent),
        decorationBox = { field ->
            Box {
                if (value.isEmpty()) SettingsText(hint, color = alphaMuted)
                field()
            }
        },
    )
}

@Composable
private fun SettingsText(text: String, size: Int = 15, weight: FontWeight = FontWeight.Normal, color: Color = alphaInk) {
    BasicText(text, style = TextStyle(color = color, fontSize = size.sp, fontWeight = weight))
}
