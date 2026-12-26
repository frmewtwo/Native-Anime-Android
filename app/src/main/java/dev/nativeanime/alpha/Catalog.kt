package dev.nativeanime.alpha

import android.text.Html
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uniffi.native_anime_core.AnimeSummary
import uniffi.native_anime_core.Artwork
import uniffi.native_anime_core.Details
import uniffi.native_anime_core.Discovery
import uniffi.native_anime_core.Season
import uniffi.native_anime_core.Titles
import uniffi.native_anime_core.configureCatalogCache
import uniffi.native_anime_core.loadAnime
import uniffi.native_anime_core.loadArtwork
import uniffi.native_anime_core.loadDiscovery
import uniffi.native_anime_core.loadPoster
import uniffi.native_anime_core.searchAnime

private val background = Color(0xFF151719)
private val panel = Color(0xFF22272A)
private val foreground = Color(0xFFEDF1F1)
private val secondary = Color(0xFFAEB8BB)

@Composable
internal fun CatalogApp(onPlaybackTest: (() -> Unit)? = null) {
    val context = LocalContext.current
    val credential = remember(context.applicationContext) { ArtworkCredential(context.applicationContext) }
    val scope = rememberCoroutineScope()
    var token by remember { mutableStateOf("") }
    var catalogReady by remember { mutableStateOf(false) }
    var settings by rememberSaveable { mutableStateOf(false) }
    var searching by rememberSaveable { mutableStateOf(false) }
    var animeId by rememberSaveable { mutableStateOf<Long?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    var credentialError by remember { mutableStateOf(false) }
    var savingCredential by remember { mutableStateOf(false) }
    val posters = remember(token) { VisiblePosters(token, scope) }
    var home by remember { mutableStateOf<Discovery?>(null) }
    var homeError by remember { mutableStateOf(false) }
    var homeRetry by remember { mutableIntStateOf(0) }

    LaunchedEffect(credential) {
        withContext(Dispatchers.IO) { configureCatalogCache(context.cacheDir.absolutePath) }
        catalogReady = true
        token = withContext(Dispatchers.IO) { runCatching { credential.read() }.getOrDefault("") }
    }
    LaunchedEffect(catalogReady, homeRetry) {
        if (!catalogReady || home != null) return@LaunchedEffect
        homeError = false
        home = catalogCall {
            val today = LocalDate.now()
            val season = when (today.monthValue) {
                in 1..3 -> Season.WINTER
                in 4..6 -> Season.SPRING
                in 7..9 -> Season.SUMMER
                else -> Season.FALL
            }
            loadDiscovery(season, today.year.toUShort())
        }
        homeError = home == null
    }

    val back: () -> Unit = {
        when {
            settings -> settings = false
            animeId != null -> animeId = null
            searching -> searching = false
            else -> Unit
        }
    }
    BackHandler(settings || animeId != null || searching, onBack = back)

    Column(Modifier.fillMaxSize().background(background).safeDrawingPadding()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (settings || animeId != null || searching) {
                Action("Back", back)
            }
            Label(
                when {
                    settings -> "Settings"
                    animeId != null -> "Anime details"
                    searching -> "Search"
                    else -> "still."
                },
                Modifier.weight(1f).padding(horizontal = 6.dp),
                size = 22,
            )
            if (!settings && animeId == null && !searching) {
                Action("Search") { searching = true }
                Action("Settings") { settings = true }
            }
        }
        when {
            settings -> ArtworkSettings(
                configured = token.isNotEmpty(),
                error = credentialError,
                saving = savingCredential,
                onPlaybackTest = onPlaybackTest,
            ) { value ->
                if (!savingCredential) {
                    savingCredential = true
                    credentialError = false
                    scope.launch {
                        try {
                            withContext(Dispatchers.IO) { credential.save(value) }
                            token = value
                        } catch (error: CancellationException) {
                            throw error
                        } catch (_: Exception) {
                            credentialError = true
                        } finally {
                            savingCredential = false
                        }
                    }
                }
            }
            animeId != null && catalogReady -> DetailsScreen(
                id = requireNotNull(animeId).toUInt(),
                token = token,
                open = { animeId = it.toLong() },
                rememberPoster = { id, url ->
                    posters.cache(id, url)
                },
            )
            searching && catalogReady -> SearchScreen(query, { query = it }, posters) { animeId = it.toLong() }
            else -> HomeScreen(home, homeError, { homeRetry++ }, posters) { animeId = it.toLong() }
        }
    }
}

private class VisiblePosters(
    private val token: String,
    private val scope: CoroutineScope,
    private val elapsedMillis: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    private data class Entry(val url: String?, val retryAt: Long? = null)
    private class Pending(val request: Deferred<Unit>, var readers: Int = 0)

    private val values = mutableStateMapOf<UInt, Entry>()
    private val pending = mutableMapOf<UInt, Pending>()

    fun cache(id: UInt, url: String?) {
        val retryAt = if (url == null) elapsedMillis() + 24 * 60 * 60 * 1_000L else null
        store(id, Entry(url, retryAt))
    }

    private fun store(id: UInt, entry: Entry) {
        if (entry.url == null && values[id]?.url != null) return
        if (values.size >= 256 && id !in values) {
            values.keys.firstOrNull()?.let(values::remove)
        }
        values[id] = entry
    }

    private fun canLoad(id: UInt): Boolean {
        val entry = values[id] ?: return true
        val retryAt = entry.retryAt ?: return false
        return elapsedMillis() >= retryAt
    }

    @Composable
    fun visible(anime: AnimeSummary): String? {
        val id = anime.id
        val url = values[id]?.url
        LaunchedEffect(this, id) {
            if (token.isBlank() || !canLoad(id)) return@LaunchedEffect
            delay(120)
            if (!canLoad(id)) return@LaunchedEffect
            val job = pending.getOrPut(id) {
                Pending(scope.async {
                    val result = withContext(Dispatchers.IO) {
                        try {
                            Entry(loadPoster(anime, token))
                        } catch (error: CancellationException) {
                            throw error
                        } catch (_: Exception) {
                            Entry(null, elapsedMillis() + 30_000L)
                        }
                    }
                    ensureActive()
                    if (result.retryAt == null) {
                        cache(id, result.url)
                    } else if (canLoad(id)) {
                        store(id, result)
                    }
                })
            }
            job.readers++
            try {
                job.request.await()
            } finally {
                job.readers--
                if (job.readers == 0) {
                    pending.remove(id)
                    job.request.cancel()
                }
            }
        }
        return url
    }
}

@Composable
private fun HomeScreen(
    home: Discovery?,
    error: Boolean,
    retry: () -> Unit,
    posters: VisiblePosters,
    open: (UInt) -> Unit,
) {
    if (home == null) {
        Loading(error, retry)
        return
    }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item("trending") { Shelf("Trending", home.trending.media, posters, open) }
        item("seasonal") { Shelf("This season", home.seasonal.media, posters, open) }
    }
}

@Composable
private fun Shelf(
    name: String,
    entries: List<AnimeSummary>,
    posters: VisiblePosters,
    open: (UInt) -> Unit,
) {
    Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Label(name, size = 20)
        if (entries.isEmpty()) Label("No titles available", muted = true)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            items(entries.distinctBy { it.id }, key = { it.id.toLong() }) { anime ->
                Column(
                    Modifier.size(width = 132.dp, height = 220.dp)
                        .clickable(role = Role.Button) { open(anime.id) },
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Poster(posters.visible(anime), Modifier.fillMaxWidth().height(172.dp))
                    Label(anime.title.display(), maxLines = 2)
                }
            }
        }
    }
}

@Composable
private fun SearchScreen(
    query: String,
    onQuery: (String) -> Unit,
    posters: VisiblePosters,
    open: (UInt) -> Unit,
) {
    var rows by remember(query) { mutableStateOf<List<AnimeSummary>>(emptyList()) }
    var page by remember(query) { mutableIntStateOf(1) }
    var retry by remember(query) { mutableIntStateOf(0) }
    var hasMore by remember(query) { mutableStateOf(false) }
    var loading by remember(query) { mutableStateOf(query.isNotBlank()) }
    var failed by remember(query) { mutableStateOf(false) }

    LaunchedEffect(query, page, retry) {
        val term = query.trim()
        if (term.isEmpty()) return@LaunchedEffect
        failed = false
        loading = true
        if (page == 1) delay(300)
        val result = catalogCall { searchAnime(term, page.toUInt()) }
        if (result == null) {
            failed = true
        } else {
            rows = (rows + result.media).distinctBy { it.id }
            hasMore = result.pageInfo.hasNextPage
        }
        loading = false
    }

    Column {
        Input(query, { onQuery(it.take(160)) }, "Search anime")
        LazyColumn {
            items(rows, key = { it.id.toLong() }) { entry ->
                Row(
                    Modifier.fillMaxWidth().clickable(role = Role.Button) { open(entry.id) }
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Poster(posters.visible(entry), Modifier.size(44.dp, 62.dp))
                    Label(entry.title.display(), Modifier.padding(horizontal = 8.dp, vertical = 12.dp))
                }
            }
            item {
                when {
                    loading -> Label("Searching…", Modifier.padding(16.dp), muted = true)
                    failed -> Action("Search failed. Retry") { retry++ }
                    hasMore -> Action("More results") { page++ }
                    query.isNotBlank() && rows.isEmpty() -> Label("No matches", Modifier.padding(16.dp))
                }
            }
        }
    }
}

@Composable
private fun DetailsScreen(
    id: UInt,
    token: String,
    open: (UInt) -> Unit,
    rememberPoster: (UInt, String) -> Unit,
) {
    var details by remember(id) { mutableStateOf<Details?>(null) }
    var retry by remember(id) { mutableIntStateOf(0) }
    var error by remember(id) { mutableStateOf(false) }
    var artwork by remember(id, token) { mutableStateOf<Artwork?>(null) }
    var expanded by rememberSaveable(id.toLong()) { mutableStateOf(false) }
    LaunchedEffect(id, retry) {
        error = false
        details = catalogCall { loadAnime(id) }
        error = details == null
    }
    var logoFailed by remember(id, artwork?.logo) { mutableStateOf(false) }
    LaunchedEffect(details, token) {
        val anime = details ?: return@LaunchedEffect
        if (token.isBlank()) return@LaunchedEffect
        artwork = catalogCall { loadArtwork(anime, token) }
        artwork?.poster?.let { rememberPoster(id, it) }
    }

    val anime = details
    if (anime == null) {
        Loading(error) { retry++ }
        return
    }
    val episodeImages = remember(artwork) { artwork?.episodes.orEmpty().associate { it.number to it.url } }
    val synopsis = remember(anime.description) {
        anime.description?.let { Html.fromHtml(it, Html.FROM_HTML_MODE_LEGACY).toString().trim() }
    }
    val heroHeight = (LocalConfiguration.current.screenHeightDp * 0.6f).coerceAtMost(480f).dp
    LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item("hero") {
            Box(Modifier.fillMaxWidth().height(heroHeight).background(panel)) {
                artwork?.backdrop?.let { Poster(it, Modifier.fillMaxSize()) }
                Column(
                    Modifier.align(Alignment.BottomStart).fillMaxWidth()
                        .background(Color.Black.copy(alpha = 0.65f)).padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(verticalAlignment = Alignment.Bottom) {
                        artwork?.poster?.let { Poster(it, Modifier.size(94.dp, 132.dp)) }
                        val logo = artwork?.logo
                        if (logo == null || logoFailed) {
                            Label(anime.title.display(), Modifier.padding(start = 10.dp), size = 27)
                        } else {
                            AsyncImage(
                                model = logo,
                                contentDescription = anime.title.display(),
                                onError = { logoFailed = true },
                                modifier = Modifier.height(76.dp).weight(1f),
                                contentScale = ContentScale.Fit,
                            )
                        }
                    }
                    Label(
                        listOfNotNull(
                            anime.averageScore?.let { "$it%" },
                            anime.startDate.year?.toString(),
                            anime.episodes?.let { "$it episodes" },
                        ).joinToString(" · "),
                        muted = true,
                    )
                }
            }
        }
        if (anime.genres.isNotEmpty()) {
            item("genres") { Label(anime.genres.joinToString(" · "), Modifier.padding(horizontal = 16.dp), muted = true) }
        }
        anime.nextAiringEpisode?.let { next ->
            item("airing") {
                val date = Instant.ofEpochSecond(next.airingAt).atZone(ZoneId.systemDefault())
                    .format(DateTimeFormatter.ofPattern("MMM d, HH:mm"))
                Label("Episode ${next.episode} airs $date", Modifier.padding(horizontal = 16.dp))
            }
        }
        if (!synopsis.isNullOrBlank()) {
            item("synopsis") {
                Column(Modifier.padding(horizontal = 16.dp)) {
                    Label(synopsis, maxLines = if (expanded) Int.MAX_VALUE else 4)
                    if (synopsis.length > 180 || expanded) {
                        Action(if (expanded) "Show less" else "Read more") { expanded = !expanded }
                    }
                }
            }
        }
        if (anime.related.isNotEmpty()) {
            item("seasons") {
                Column(Modifier.padding(horizontal = 16.dp)) {
                    Label("Seasons and related titles", size = 18)
                    LazyRow {
                        items(anime.related, key = { it.id.toLong() }) { related ->
                            Action(related.title.display()) { open(related.id) }
                        }
                    }
                }
            }
        }
        anime.episodes?.takeIf { it > 0u }?.let { count ->
            item("episodes") { Label("Episodes", Modifier.padding(horizontal = 16.dp), size = 18) }
            items(count.toLong().coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), key = { "episode-$it" }) {
                val number = (it + 1).toUInt()
                Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    episodeImages[number]?.let { url -> Poster(url, Modifier.size(96.dp, 54.dp)) }
                    Label("Episode $number", Modifier.padding(horizontal = 10.dp, vertical = 10.dp))
                }
            }
        }
    }
}

@Composable
private fun ArtworkSettings(
    configured: Boolean,
    error: Boolean,
    saving: Boolean,
    onPlaybackTest: (() -> Unit)?,
    save: (String) -> Unit,
) {
    var value by remember { mutableStateOf("") }
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Label("TMDB artwork", size = 21)
        Label(
            if (configured) "Artwork token configured" else "Enter a TMDB API Read Access Token to show artwork.",
            muted = true,
        )
        Input(value, { value = it.take(4096) }, "TMDB read token", secret = true)
        Row {
            if (value.isNotBlank() && !saving) Action("Save token") {
                save(value.trim())
                value = ""
            }
            if (configured && !saving) Action("Remove token") { save("") }
        }
        if (error) Label("Could not save the artwork token")
        Label("This product uses the TMDB API but is not endorsed or certified by TMDB.", muted = true)
        Label("Anime metadata provided by AniList.", muted = true)
        onPlaybackTest?.let { Action("Play synthetic test episodes", it) }
    }
}

@Composable
private fun Input(value: String, change: (String) -> Unit, hint: String, secret: Boolean = false) {
    BasicTextField(
        value = value,
        onValueChange = change,
        modifier = Modifier.fillMaxWidth().padding(12.dp).background(panel).padding(12.dp),
        singleLine = true,
        textStyle = TextStyle(color = foreground, fontSize = 16.sp),
        cursorBrush = SolidColor(foreground),
        visualTransformation = if (secret) PasswordVisualTransformation()
            else androidx.compose.ui.text.input.VisualTransformation.None,
        decorationBox = { field ->
            Box {
                if (value.isEmpty()) Label(hint, muted = true)
                field()
            }
        },
    )
}

@Composable
private fun Poster(url: String?, modifier: Modifier) {
    Box(modifier.background(panel)) {
        if (url != null) {
            AsyncImage(url, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        }
    }
}

@Composable
private fun Action(text: String, action: () -> Unit) {
    Label(
        text,
        Modifier.clickable(role = Role.Button, onClick = action)
            .padding(horizontal = 12.dp, vertical = 14.dp),
        maxLines = 2,
    )
}

@Composable
private fun Loading(error: Boolean, retry: () -> Unit) {
    if (error) Action("Could not load AniList. Retry", retry)
    else Label("Loading…", Modifier.padding(16.dp), muted = true)
}

@Composable
private fun Label(
    text: String,
    modifier: Modifier = Modifier,
    size: Int = 15,
    muted: Boolean = false,
    maxLines: Int = Int.MAX_VALUE,
) {
    BasicText(
        text,
        modifier,
        style = TextStyle(color = if (muted) secondary else foreground, fontSize = size.sp),
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
    )
}

private fun Titles.display(): String = english ?: romaji ?: native.orEmpty()

private suspend fun <T> catalogCall(block: suspend () -> T): T? = try {
    withContext(Dispatchers.IO) { block() }
} catch (error: CancellationException) {
    throw error
} catch (_: Exception) {
    null
}
