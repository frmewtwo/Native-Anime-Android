package dev.nativeanime.alpha

import android.text.Html
import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Switch
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.SingletonImageLoader
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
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
import kotlinx.coroutines.flow.collectLatest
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
    val preferences = remember(context.applicationContext) {
        context.applicationContext.getSharedPreferences("appearance", Context.MODE_PRIVATE)
    }
    var blurPreference by remember { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(preferences) {
        val saved = withContext(Dispatchers.IO) { preferences.getBoolean("blur", true) }
        if (blurPreference == null) blurPreference = saved
    }
    val blur = blurPreference ?: true
    var token by remember { mutableStateOf("") }
    var catalogReady by remember { mutableStateOf(false) }
    var tabHistory by rememberSaveable { mutableStateOf(arrayListOf(CatalogTab.Home.name)) }
    val tab = CatalogTab.valueOf(tabHistory.last())
    var animeId by rememberSaveable { mutableStateOf<Long?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    val search = remember(query) { CatalogSearch(query) }
    val tabState = rememberSaveableStateHolder()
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
        if (animeId != null) {
            animeId = null
        } else if (tabHistory.size > 1) {
            tabHistory = ArrayList(tabHistory.dropLast(1))
        }
    }
    BackHandler(animeId != null || tabHistory.size > 1, onBack = back)
    val keyboardVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0

    CatalogFrameRate {
        CatalogBody(
            keyboardVisible = keyboardVisible,
            animeId = animeId,
            tab = tab,
            select = { selected ->
                if (selected != tab) {
                    tabHistory = ArrayList(tabHistory.filterNot { it == selected.name } + selected.name)
                }
            },
        ) {
            val detailsId = animeId
            if (detailsId != null) {
                if (catalogReady) DetailsScreen(
                    id = detailsId.toUInt(),
                    token = token,
                    back = back,
                    blur = blur,
                    open = { animeId = it.toLong() },
                    rememberPoster = { id, url -> posters.cache(id, url) },
                )
            } else tabState.SaveableStateProvider(tab.name) {
                when (tab) {
                    CatalogTab.Home -> HomeScreen(home, homeError, { homeRetry++ }, posters) { animeId = it.toLong() }
                    CatalogTab.Search -> if (catalogReady) {
                        SearchScreen(query, { query = it.take(160) }, search, posters) { animeId = it.toLong() }
                    }
                    CatalogTab.Settings -> ArtworkSettings(
                        configured = token.isNotEmpty(),
                        error = credentialError,
                        saving = savingCredential,
                        blur = blur,
                        onBlur = { enabled ->
                            blurPreference = enabled
                            preferences.edit().putBoolean("blur", enabled).apply()
                        },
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
                }
            }
        }
    }
}

@Composable
private fun CatalogBody(
    keyboardVisible: Boolean,
    animeId: Long?,
    tab: CatalogTab,
    select: (CatalogTab) -> Unit,
    content: @Composable () -> Unit,
) {
    Column(Modifier.fillMaxSize().background(background).safeDrawingPadding().imePadding()) {
        Box(Modifier.weight(1f).fillMaxWidth()) { content() }
        if (animeId == null && !keyboardVisible) {
            AlphaNavigation(
                selected = tab,
                select = select,
                modifier = Modifier.align(Alignment.CenterHorizontally).padding(horizontal = 16.dp, vertical = 8.dp),
            )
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
            load(anime)
        }
        return url
    }

    suspend fun prefetch(anime: AnimeSummary): String? {
        if (token.isBlank() || pending.isNotEmpty()) return null
        load(anime)
        return values[anime.id]?.url
    }

    private suspend fun load(anime: AnimeSummary) {
        val id = anime.id
        if (!canLoad(id)) return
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

}

@Composable
private fun HomeScreen(
    home: Discovery?,
    error: Boolean,
    retry: () -> Unit,
    posters: VisiblePosters,
    open: (UInt) -> Unit,
) {
    val state = rememberLazyListState()
    HintDuringScroll(state)
    LazyColumn(state = state, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item("hero", contentType = "hero") {
            val featured = home?.trending?.media?.firstOrNull() ?: home?.seasonal?.media?.firstOrNull()
            AlphaHero(
                title = featured?.title?.display(),
                metadata = featured?.let { titleMetadata(it.averageScore?.toInt(), it.seasonYear?.toInt(), it.episodes?.toInt()) }.orEmpty(),
                brand = true,
                onDetails = featured?.let { { open(it.id) } },
            )
        }
        if (home == null) {
            item("loading", contentType = "status") { Loading(error, retry) }
        } else {
            item("trending", contentType = "shelf") { Shelf("Trending", home.trending.media, posters, open) }
            item("seasonal", contentType = "shelf") { Shelf("This season", home.seasonal.media, posters, open) }
        }
    }
}

@Composable
private fun Shelf(
    name: String,
    entries: List<AnimeSummary>,
    posters: VisiblePosters,
    open: (UInt) -> Unit,
) {
    val unique = remember(entries) { entries.distinctBy { it.id } }
    val list = rememberLazyListState()
    HintDuringScroll(list)
    val context = LocalContext.current
    val density = LocalDensity.current
    val width = with(density) { 116.dp.roundToPx() }
    val height = with(density) { 164.dp.roundToPx() }
    LaunchedEffect(list, unique, posters, width, height) {
        snapshotFlow { list.layoutInfo.visibleItemsInfo.lastOrNull()?.index }
            .collectLatest { last ->
                val next = last?.let { unique.getOrNull(it + 1) } ?: return@collectLatest
                delay(300)
                val url = posters.prefetch(next) ?: return@collectLatest
                SingletonImageLoader.get(context).execute(
                    ImageRequest.Builder(context).data(url).size(width, height).build(),
                )
            }
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Label(name, Modifier.padding(horizontal = 20.dp), size = 20, weight = FontWeight.SemiBold)
        if (entries.isEmpty()) Label("No titles available", Modifier.padding(horizontal = 20.dp), muted = true)
        LazyRow(
            state = list,
            horizontalArrangement = Arrangement.spacedBy(11.dp),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 20.dp),
        ) {
            items(unique, key = { it.id.toLong() }, contentType = { "poster" }) { anime ->
                Column(
                    Modifier.width(116.dp).clickable(role = Role.Button) { open(anime.id) },
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Poster(posters.visible(anime), Modifier.fillMaxWidth().height(164.dp))
                    Label(anime.title.display(), maxLines = 2, weight = FontWeight.SemiBold)
                    anime.seasonYear?.let { Label(it.toString(), muted = true) }
                }
            }
        }
    }
}

private class CatalogSearch(val query: String) {
    var rows by mutableStateOf<List<AnimeSummary>>(emptyList())
    var page by mutableIntStateOf(1)
    var completed by mutableIntStateOf(0)
    var retry by mutableIntStateOf(0)
    var hasMore by mutableStateOf(false)
    var loading by mutableStateOf(query.isNotBlank())
    var failed by mutableStateOf(false)
}

@Composable
private fun SearchScreen(
    query: String,
    onQuery: (String) -> Unit,
    search: CatalogSearch,
    posters: VisiblePosters,
    open: (UInt) -> Unit,
) {
    val page = search.page
    LaunchedEffect(search, page, search.retry) {
        val term = search.query.trim()
        if (term.isEmpty() || search.completed == page) return@LaunchedEffect
        search.failed = false
        search.loading = true
        if (page == 1) delay(300)
        val result = catalogCall { searchAnime(term, page.toUInt()) }
        if (result == null) {
            search.failed = true
        } else {
            search.rows = (search.rows + result.media).distinctBy { it.id }
            search.hasMore = result.pageInfo.hasNextPage
            search.completed = page
        }
        search.loading = false
    }

    val list = rememberLazyListState()
    HintDuringScroll(list)
    Column {
        Label("Search", Modifier.padding(horizontal = 20.dp, vertical = 16.dp), size = 32, weight = FontWeight.SemiBold)
        SearchField(query, onQuery)
        LazyColumn(state = list) {
            items(search.rows, key = { it.id.toLong() }, contentType = { "result" }) { entry ->
                Row(
                    Modifier.fillMaxWidth().clickable(role = Role.Button) { open(entry.id) }
                        .padding(horizontal = 20.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Poster(posters.visible(entry), Modifier.size(44.dp, 62.dp))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Label(entry.title.display(), weight = FontWeight.SemiBold)
                        entry.seasonYear?.let { Label(it.toString(), muted = true) }
                    }
                    AlphaGlyph(AlphaIcon.Right, secondary, Modifier.size(18.dp))
                }
            }
            item("search-status", contentType = "status") {
                when {
                    search.loading -> Label("Searching…", Modifier.padding(20.dp), muted = true)
                    search.failed -> Action("Search failed. Retry") { search.retry++ }
                    search.hasMore -> Action("More results") { search.page++ }
                    query.isNotBlank() && search.rows.isEmpty() -> Label("No matches", Modifier.padding(20.dp), muted = true)
                }
            }
        }
    }
}

@Composable
private fun SearchField(value: String, change: (String) -> Unit) {
    val focus = remember { androidx.compose.ui.focus.FocusRequester() }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp)
            .heightIn(min = 54.dp).background(panel, RoundedCornerShape(27.dp)).padding(start = 17.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AlphaGlyph(AlphaIcon.Search, secondary, Modifier.size(20.dp))
        BasicTextField(
            value = value,
            onValueChange = change,
            modifier = Modifier.weight(1f).padding(horizontal = 12.dp, vertical = 10.dp).focusRequester(focus),
            singleLine = true,
            textStyle = TextStyle(color = foreground, fontSize = 16.sp),
            cursorBrush = SolidColor(alphaAccent),
            decorationBox = { field ->
                Box {
                    if (value.isEmpty()) Label("Search anime", muted = true)
                    field()
                }
            },
        )
        if (value.isNotEmpty()) AlphaAction(AlphaIcon.Close, "Clear search") {
            change("")
            focus.requestFocus()
        }
    }
}

@Composable
private fun DetailsScreen(
    id: UInt,
    token: String,
    back: () -> Unit,
    blur: Boolean,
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
        Column {
            AlphaAction(AlphaIcon.Back, "Back", back)
            Loading(error) { retry++ }
        }
        return
    }
    val episodeImages = remember(artwork) { artwork?.episodes.orEmpty().associate { it.number to it.url } }
    val synopsis = remember(anime.description) {
        anime.description?.let { Html.fromHtml(it, Html.FROM_HTML_MODE_LEGACY).toString().trim() }
    }
    val list = rememberLazyListState()
    HintDuringScroll(list)
    val scope = rememberCoroutineScope()
    val episodeCount = anime.episodes?.toInt()?.coerceAtLeast(0) ?: 0
    var descending by rememberSaveable(id.toLong()) { mutableStateOf(false) }
    var watchEpisode by rememberSaveable(id.toLong()) { mutableStateOf<Int?>(null) }
    val hasSynopsisSection = !synopsis.isNullOrBlank() || anime.genres.isNotEmpty()
    val episodeAnchor = 1 + (if (hasSynopsisSection) 1 else 0) +
        (if (anime.related.isNotEmpty()) 1 else 0) + (if (anime.nextAiringEpisode != null) 1 else 0)

    LazyColumn(state = list, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item("hero", contentType = "hero") {
            AlphaHero(
                title = anime.title.display(),
                metadata = titleMetadata(anime.averageScore?.toInt(), anime.startDate.year?.toInt(), anime.episodes?.toInt()),
                backdrop = artwork?.backdrop,
                logo = artwork?.logo?.takeUnless { logoFailed },
                onLogoError = { logoFailed = true },
                back = back,
                onWatch = if (episodeCount > 0) ({ watchEpisode = 1 }) else null,
                onEpisodes = if (episodeCount > 0) ({ scope.launch { list.animateScrollToItem(episodeAnchor) } }) else null,
            )
        }
        anime.nextAiringEpisode?.let { next ->
            item("airing", contentType = "metadata") {
                val date = Instant.ofEpochSecond(next.airingAt).atZone(ZoneId.systemDefault())
                    .format(DateTimeFormatter.ofPattern("MMM d, HH:mm"))
                Label("Episode ${next.episode} airs $date", Modifier.padding(horizontal = 20.dp), muted = true)
            }
        }
        if (hasSynopsisSection) {
            item("synopsis", contentType = "synopsis") {
                Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (anime.genres.isNotEmpty()) Label(anime.genres.joinToString(" · "), muted = true)
                    if (!synopsis.isNullOrBlank()) {
                        Label(synopsis, maxLines = if (expanded) Int.MAX_VALUE else 4)
                        if (synopsis.length > 180 || expanded) {
                            Action(if (expanded) "Show less" else "Read more") { expanded = !expanded }
                        }
                    }
                }
            }
        }
        if (anime.related.isNotEmpty()) {
            item("seasons", contentType = "seasons") {
                Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Label("Seasons and related titles", size = 20, weight = FontWeight.SemiBold)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(anime.related, key = { it.id.toLong() }, contentType = { "season" }) { related ->
                            Box(Modifier.background(panel, RoundedCornerShape(12.dp))) {
                                Action(related.title.display()) { open(related.id) }
                            }
                        }
                    }
                }
            }
        }
        if (episodeCount > 0) {
            item("episode-heading", contentType = "episode-heading") {
                Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                    Label("Episodes", Modifier.weight(1f), size = 20, weight = FontWeight.SemiBold)
                    Action(if (descending) "Newest first" else "Oldest first") { descending = !descending }
                }
            }
            items(episodeCount, key = { if (descending) episodeCount - it else it + 1 }, contentType = { "episode" }) { index ->
                val number = if (descending) episodeCount - index else index + 1
                Row(
                    Modifier.fillMaxWidth().clickable(role = Role.Button) { watchEpisode = number }
                        .heightIn(min = 70.dp).padding(horizontal = 20.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(13.dp),
                ) {
                    Label(number.toString().padStart(2, '0'), Modifier.width(32.dp), muted = true)
                    episodeImages[number.toUInt()]?.let { Poster(it, Modifier.size(96.dp, 54.dp)) }
                    Label("Episode $number", Modifier.weight(1f), weight = FontWeight.SemiBold)
                    AlphaGlyph(AlphaIcon.Play, alphaAccent, Modifier.size(23.dp))
                }
            }
        }
    }
    val selected = watchEpisode
    if (selected != null) {
        AlphaSheet(onDismiss = { watchEpisode = null }, blur = blur) {
            Label("Episode $selected", size = 24, weight = FontWeight.SemiBold)
            Label(anime.title.display(), muted = true)
            Label("AniKoto", weight = FontWeight.SemiBold)
            Label("Native playback is currently unavailable for this source.", muted = true)
        }
    }
}

private fun titleMetadata(score: Int?, year: Int?, episodeCount: Int?): String =
    listOfNotNull(score?.let { "$it%" }, year?.toString(), episodeCount?.let { "$it episodes" })
        .joinToString(" · ")

@Composable
private fun AlphaHero(
    title: String?,
    metadata: String,
    brand: Boolean = false,
    backdrop: String? = null,
    logo: String? = null,
    onLogoError: () -> Unit = {},
    back: (() -> Unit)? = null,
    onWatch: (() -> Unit)? = null,
    onEpisodes: (() -> Unit)? = null,
    onDetails: (() -> Unit)? = null,
) {
    val screen = LocalConfiguration.current
    val heroHeight = (screen.screenHeightDp * .60f).dp
    val artHeight = (heroHeight * .66f).coerceAtMost(340.dp)
    var backdropFailed by remember(backdrop) { mutableStateOf(false) }
    val showArt = backdrop != null && !backdropFailed
    Box(Modifier.fillMaxWidth().then(if (showArt) Modifier.height(heroHeight) else Modifier)) {
        if (showArt) {
            AsyncImage(
                model = backdrop,
                contentDescription = null,
                modifier = Modifier.fillMaxWidth().height(artHeight),
                contentScale = ContentScale.Crop,
                onError = { backdropFailed = true },
            )
            Box(Modifier.fillMaxWidth().height(artHeight).background(
                Brush.verticalGradient(0f to Color(0x9410181B), .3f to Color.Transparent, .62f to Color.Transparent, 1f to background),
            ))
        }
        Column(
            Modifier.fillMaxWidth().then(if (showArt) Modifier.height(heroHeight) else Modifier)
                .padding(start = 20.dp, end = 20.dp, top = 5.dp, bottom = 12.dp),
        ) {
            if (brand) {
                Row(
                    Modifier.heightIn(min = 56.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    AlphaGlyph(AlphaIcon.Brand, alphaAccent, Modifier.size(25.dp))
                    Label("still.", size = 25, weight = FontWeight.SemiBold)
                }
            } else if (back != null) {
                AlphaAction(AlphaIcon.Back, "Back", back)
            }
            if (showArt) {
                androidx.compose.foundation.layout.Spacer(Modifier.weight(1f))
            } else if (title != null) {
                androidx.compose.foundation.layout.Spacer(Modifier.height(20.dp))
            }
            if (title != null) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (logo == null) {
                        Label(title, size = 32, maxLines = 3, weight = FontWeight.SemiBold)
                    } else {
                        AsyncImage(
                            model = logo,
                            contentDescription = title,
                            modifier = Modifier.fillMaxWidth(.8f).height(85.dp),
                            contentScale = ContentScale.Fit,
                            alignment = Alignment.BottomStart,
                            onError = { onLogoError() },
                        )
                    }
                    if (metadata.isNotEmpty()) Label(metadata, muted = true)
                    Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                        if (onWatch != null) HeroButton("Watch", AlphaIcon.Play, true, onWatch)
                        if (onEpisodes != null) HeroButton("Episodes", AlphaIcon.List, false, onEpisodes)
                        if (onDetails != null) HeroButton("Details", AlphaIcon.Info, true, onDetails)
                    }
                }
            }
        }
    }
}

@Composable
private fun HeroButton(text: String, glyph: AlphaIcon, primary: Boolean, action: () -> Unit) {
    val tint = if (primary) alphaOnAccent else foreground
    val shape = if (primary) RoundedCornerShape(20.dp, 7.dp, 7.dp, 20.dp)
        else RoundedCornerShape(7.dp, 20.dp, 20.dp, 7.dp)
    Box(Modifier.heightIn(min = 48.dp).clickable(role = Role.Button, onClick = action), contentAlignment = Alignment.Center) {
        Row(
            Modifier.background(if (primary) alphaAccent else Color(0xFF29383A), shape)
                .heightIn(min = 40.dp).padding(horizontal = 13.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AlphaGlyph(glyph, tint, Modifier.size(17.dp))
            BasicText(text, style = TextStyle(color = tint, fontSize = 13.sp, fontWeight = FontWeight.SemiBold))
        }
    }
}

@Composable
private fun AlphaAction(glyph: AlphaIcon, description: String, onClick: () -> Unit) {
    Box(
        Modifier.size(48.dp).clip(RoundedCornerShape(20.dp)).background(Color(0xEB17272D))
            .clickable(role = Role.Button, onClick = onClick).semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        AlphaGlyph(glyph, foreground, Modifier.size(21.dp))
    }
}

@Composable
private fun ArtworkSettings(
    configured: Boolean,
    error: Boolean,
    saving: Boolean,
    blur: Boolean,
    onBlur: (Boolean) -> Unit,
    onPlaybackTest: (() -> Unit)?,
    save: (String) -> Unit,
) {
    var value by remember { mutableStateOf("") }
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Label("Settings", size = 32, weight = FontWeight.SemiBold)
        Label("Sources", size = 20, weight = FontWeight.SemiBold)
        Label("AniKoto · native playback unavailable", muted = true)
        Label("TMDB artwork", size = 20, weight = FontWeight.SemiBold)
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
    Box(modifier.clip(RoundedCornerShape(10.dp)).background(panel)) {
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
    weight: FontWeight = FontWeight.Normal,
) {
    BasicText(
        text,
        modifier,
        style = TextStyle(color = if (muted) secondary else foreground, fontSize = size.sp, fontWeight = weight),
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
