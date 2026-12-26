package dev.nativeanime.alpha

import android.text.Html
import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Switch
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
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
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.SingletonImageLoader
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.abs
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
import uniffi.native_anime_core.CatalogException
import uniffi.native_anime_core.CoverImage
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
import uniffi.native_anime_core.setTmdbArtworkScope
import uniffi.native_anime_core.validateTmdbToken

private val background = alphaBackground
private val panel = alphaPanel
private val foreground = alphaInk
private val secondary = alphaMuted
internal val LocalCatalogBottomPadding = staticCompositionLocalOf { 0.dp }

@Composable
internal fun CatalogApp() {
    val context = LocalContext.current
    val credential = remember(context.applicationContext) { ArtworkCredential(context.applicationContext) }
    val scope = rememberCoroutineScope()
    val preferences = remember(context.applicationContext) {
        context.applicationContext.getSharedPreferences("appearance", Context.MODE_PRIVATE)
    }
    var blurPreference by remember { mutableStateOf<Boolean?>(null) }
    var motion by remember { mutableStateOf(true) }
    LaunchedEffect(preferences) {
        val saved = withContext(Dispatchers.IO) { preferences.getBoolean("blur", true) }
        if (blurPreference == null) blurPreference = saved
        motion = withContext(Dispatchers.IO) { preferences.getBoolean("motion", true) }
    }
    val blur = blurPreference ?: true
    var token by remember { mutableStateOf("") }
    var catalogReady by remember { mutableStateOf(false) }
    var tabHistory by rememberSaveable { mutableStateOf(arrayListOf(CatalogTab.Home.name)) }
    val tab = CatalogTab.valueOf(tabHistory.last())
    var animeId by rememberSaveable { mutableStateOf<Long?>(null) }
    var watchFromHome by rememberSaveable { mutableStateOf(false) }
    var watchEpisodeFromHome by rememberSaveable { mutableStateOf<Int?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    val search = remember(query) { CatalogSearch(query) }
    val homeListState = rememberLazyListState()
    val searchListState = rememberLazyListState()
    val tabState = rememberSaveableStateHolder()
    var connection by remember { mutableStateOf(ArtworkConnection.Off) }
    var enhancement by remember { mutableStateOf(false) }
    var validated by remember { mutableStateOf(false) }
    var savingCredential by remember { mutableStateOf(false) }
    var artworkRetry by remember { mutableIntStateOf(0) }
    val artworkToken = token.takeIf { enhancement && validated }.orEmpty()
    val reportArtworkError: (CatalogException) -> Unit = { error ->
        if (artworkToken.isNotEmpty() && token == artworkToken && enhancement) {
            connection = artworkFailure(error)
            if (connection == ArtworkConnection.Rejected) validated = false
        }
    }
    val posters = remember(artworkToken) {
        VisiblePosters(artworkToken, scope, onError = reportArtworkError)
    }
    var home by remember { mutableStateOf<Discovery?>(null) }
    var homeError by remember { mutableStateOf(false) }
    var homeRetry by remember { mutableIntStateOf(0) }

    LaunchedEffect(credential) {
        withContext(Dispatchers.IO) { configureCatalogCache(context.cacheDir.absolutePath) }
        catalogReady = true
        val stored = withContext(Dispatchers.IO) {
            setTmdbArtworkScope(credential.scope())
            val value = runCatching { credential.read() }.getOrDefault("")
            value to preferences.getBoolean("tmdb_enhanced", value.isNotEmpty())
        }
        token = stored.first
        enhancement = stored.second
    }
    LaunchedEffect(token, enhancement, artworkRetry) {
        if (token.isBlank() || !enhancement) {
            connection = ArtworkConnection.Off
            return@LaunchedEffect
        }
        if (connection == ArtworkConnection.Connected && validated) return@LaunchedEffect
        connection = ArtworkConnection.Checking
        val result = checkArtworkCredential(token)
        connection = result
        if (result == ArtworkConnection.Connected) validated = true
        if (result == ArtworkConnection.Rejected) validated = false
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
            watchFromHome = false
            watchEpisodeFromHome = null
        } else if (tabHistory.size > 1) {
            tabHistory = ArrayList(tabHistory.dropLast(1))
        }
    }
    BackHandler(animeId != null || tabHistory.size > 1, onBack = back)
    val keyboardVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    val effectiveMotion = motion && LocalStillMotionEnabled.current

    CatalogFrameRate {
        CatalogBody(
            keyboardVisible = keyboardVisible,
            motion = motion,
            blur = blur,
            animeId = animeId,
            tab = tab,
            select = { selected ->
                if (selected != tab) {
                    tabHistory = ArrayList(tabHistory.filterNot { it == selected.name } + selected.name)
                }
            },
        ) {
            val detailsId = animeId
            AnimatedContent(
                targetState = detailsId to tab,
                transitionSpec = {
                    val detailsTransition = (initialState.first == null) != (targetState.first == null)
                    when {
                        !effectiveMotion -> EnterTransition.None togetherWith ExitTransition.None
                        detailsTransition -> (
                            fadeIn(tween(220)) + scaleIn(
                                initialScale = 0.96f,
                                animationSpec = tween(220),
                            )
                            ) togetherWith fadeOut(tween(180))
                        else -> fadeIn(tween(180)) togetherWith fadeOut(tween(150))
                    }
                },
                label = "Catalog destination transition",
            ) { (activeDetailsId, activeTab) ->
                if (activeDetailsId != null) {
                    if (catalogReady) DetailsScreen(
                        id = activeDetailsId.toUInt(),
                        token = artworkToken,
                        onArtworkError = reportArtworkError,
                        startWatching = watchFromHome,
                        initialEpisode = watchEpisodeFromHome,
                        back = back,
                        blur = blur,
                        open = {
                            watchFromHome = false
                            watchEpisodeFromHome = null
                            animeId = it.toLong()
                        },
                        rememberPoster = { id, url -> posters.cache(id, url) },
                    )
                } else tabState.SaveableStateProvider(activeTab.name) {
                    when (activeTab) {
                    CatalogTab.Home -> HomeScreen(
                        home = home,
                        error = homeError,
                        retry = { homeRetry++ },
                        token = artworkToken,
                        posters = posters,
                        state = homeListState,
                        watch = { id, episodeNumber ->
                            watchFromHome = true
                            watchEpisodeFromHome = episodeNumber
                            animeId = id.toLong()
                        },
                        open = { id ->
                            watchFromHome = false
                            watchEpisodeFromHome = null
                            animeId = id.toLong()
                        },
                    )
                    CatalogTab.Search -> if (catalogReady) {
                        SearchScreen(
                            query = query,
                            onQuery = { query = it.take(160) },
                            search = search,
                            exploration = home?.trending?.media.orEmpty(),
                            posters = posters,
                            list = searchListState,
                        ) {
                            watchFromHome = false
                            watchEpisodeFromHome = null
                            animeId = it.toLong()
                        }
                    }
                    CatalogTab.Settings -> AlphaSettings(
                        configured = token.isNotEmpty(),
                        connection = connection,
                        saving = savingCredential,
                        enhancement = enhancement,
                        onRetry = { artworkRetry++ },
                        setEnhancement = { enabled ->
                            enhancement = enabled
                            if (!enabled) {
                                connection = ArtworkConnection.Off
                                validated = false
                            }
                            preferences.edit().putBoolean("tmdb_enhanced", enabled).apply()
                        },
                        blur = blur,
                        onBlur = { enabled ->
                            blurPreference = enabled
                            preferences.edit().putBoolean("blur", enabled).apply()
                        },
                        motion = motion,
                        onMotion = { enabled ->
                            motion = enabled
                            preferences.edit().putBoolean("motion", enabled).apply()
                        },
                        onToken = onToken@{ value ->
                            if (savingCredential) return@onToken null
                            savingCredential = true
                            run {
                                val previous = connection
                                try {
                                    val status = if (value.isEmpty()) ArtworkConnection.Off else checkArtworkCredential(value)
                                    if (value.isEmpty() || status == ArtworkConnection.Connected) {
                                        withContext(Dispatchers.IO) {
                                            credential.save(value)
                                            setTmdbArtworkScope(credential.scope())
                                        }
                                        token = value
                                        enhancement = value.isNotEmpty()
                                        validated = value.isNotEmpty()
                                        preferences.edit().putBoolean("tmdb_enhanced", enhancement).apply()
                                        connection = status
                                    } else {
                                        connection = previous
                                    }
                                    status.message
                                } catch (error: CancellationException) {
                                    throw error
                                } catch (_: Exception) {
                                    connection = previous
                                    "Could not save the artwork credential"
                                } finally {
                                    savingCredential = false
                                }
                            }
                        },
                    )
                }
            }
        }
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun CatalogBody(
    keyboardVisible: Boolean,
    motion: Boolean,
    blur: Boolean,
    animeId: Long?,
    tab: CatalogTab,
    select: (CatalogTab) -> Unit,
    content: @Composable () -> Unit,
) {
    val navigationVisible = animeId == null && !keyboardVisible
    val hazeState = rememberHazeState()
    val density = LocalDensity.current
    var navHeightPx by remember { mutableIntStateOf(with(density) { 56.dp.roundToPx() }) }
    val navInsetBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val navBottomClearanceDp = if (navigationVisible) {
        with(density) { navHeightPx.toDp() } + 12.dp + navInsetBottom
    } else {
        navInsetBottom
    }
    val bottomPadding = navBottomClearanceDp + 16.dp
    Box(
        Modifier
            .fillMaxSize()
            .background(background)
            .imePadding()
            .semantics { testTagsAsResourceId = true },
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .hazeSource(state = hazeState),
        ) {
            CompositionLocalProvider(
                LocalCatalogBottomPadding provides bottomPadding,
                content = content,
            )
        }
        if (navigationVisible) {
            AlphaNavigation(
                selected = tab,
                select = select,
                motion = motion,
                hazeState = hazeState,
                blur = blur,
                onMeasuredHeight = { navHeightPx = it },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .displayCutoutPadding()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            )
        }
    }
}

private class VisiblePosters(
    private val token: String,
    private val scope: CoroutineScope,
    private val elapsedMillis: () -> Long = { System.nanoTime() / 1_000_000L },
    private val onError: (CatalogException) -> Unit = {},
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
                val outcome = withContext(Dispatchers.IO) {
                    try {
                        Entry(loadPoster(anime, token)) to null
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Exception) {
                        Entry(null, elapsedMillis() + 30_000L) to (error as? CatalogException)
                    }
                }
                ensureActive()
                val (result, error) = outcome
                error?.let(onError)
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

private fun parseEpisodeNumber(episodeKey: String, animeId: Long): Int? =
    episodeKey.removePrefix("al-$animeId-ep-").toIntOrNull()

@Composable
private fun HomeScreen(
    home: Discovery?,
    error: Boolean,
    retry: () -> Unit,
    token: String,
    posters: VisiblePosters,
    state: LazyListState,
    watch: (UInt, Int?) -> Unit,
    open: (UInt) -> Unit,
) {
    val context = LocalContext.current
    val progressVersion by StillDatabase.progressVersion.collectAsState()
    var continueItems by remember { mutableStateOf<List<EpisodeProgress>>(emptyList()) }
    LaunchedEffect(context, progressVersion) {
        continueItems = withContext(Dispatchers.IO) {
            StillDatabase.get(context).continueWatching(12)
        }
    }
    val featuredList = remember(home) {
        val pool = home?.trending?.media.orEmpty().ifEmpty { home?.seasonal?.media.orEmpty() }
        pool.distinctBy { it.id }.take(5)
    }
    HintDuringScroll(state)
    LazyColumn(
        state = state,
        contentPadding = PaddingValues(bottom = LocalCatalogBottomPadding.current),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        item("hero", contentType = "hero") {
            HomeHeroCarousel(
                featuredList = featuredList,
                token = token,
                progressVersion = progressVersion,
                watch = watch,
                open = open,
            )
        }
        if (continueItems.isNotEmpty()) {
            item("continue-watching", contentType = "continue-shelf") {
                ContinueWatchingShelf(
                    items = continueItems,
                    onResume = { entry ->
                        val id = entry.animeId ?: return@ContinueWatchingShelf
                        val ep = parseEpisodeNumber(entry.episodeKey, id)
                        watch(id.toUInt(), ep)
                    },
                    onDetails = { entry ->
                        entry.animeId?.let { open(it.toUInt()) }
                    },
                )
            }
        }
        if (home == null) {
            item("loading", contentType = "status") { Loading(error, retry) }
        } else {
            item("trending", contentType = "shelf") { Shelf("Trending anime", home.trending.media, posters, open) }
            item("seasonal", contentType = "shelf") { Shelf("This season", home.seasonal.media, posters, open) }
        }
    }
}

@Composable
private fun HomeHeroCarousel(
    featuredList: List<AnimeSummary>,
    token: String,
    progressVersion: Long,
    watch: (UInt, Int?) -> Unit,
    open: (UInt) -> Unit,
) {
    val context = LocalContext.current
    val screen = LocalConfiguration.current
    val isLandscape = screen.screenWidthDp > screen.screenHeightDp
    val heroHeight = if (isLandscape) {
        (screen.screenHeightDp * 0.72f).dp.coerceIn(220.dp, 320.dp)
    } else {
        (screen.screenHeightDp * 0.55f).dp.coerceIn(380.dp, 540.dp)
    }
    val effectiveMotion = LocalStillMotionEnabled.current
    val enhancements = remember(token) { mutableStateMapOf<UInt, Artwork>() }
    val failedBanners = remember(featuredList) { mutableStateMapOf<UInt, Boolean>() }

    if (featuredList.isEmpty()) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(heroHeight),
        ) {
            Box(
                Modifier
                    .matchParentSize()
                    .background(
                        Brush.verticalGradient(
                            0f to Color(0xA60D1417),
                            0.45f to Color(0xFF172125),
                            1f to background,
                        ),
                    ),
            )
            HomeBrandHeader(
                Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .displayCutoutPadding()
                    .padding(start = 20.dp, end = 20.dp, top = 8.dp)
                    .align(Alignment.TopStart),
            )
        }
        return
    }

    val pagerState = rememberPagerState(pageCount = { featuredList.size })
    val activeFeatured = featuredList[pagerState.currentPage.coerceIn(0, featuredList.lastIndex)]
    var activeResume by remember(activeFeatured.id) { mutableStateOf<EpisodeProgress?>(null) }

    LaunchedEffect(activeFeatured.id, progressVersion) {
        activeResume = withContext(Dispatchers.IO) {
            StillDatabase.get(context).latestEpisodeForAnime(activeFeatured.id.toLong())
        }
    }

    LaunchedEffect(activeFeatured.id, token) {
        if (token.isBlank() || enhancements.containsKey(activeFeatured.id)) return@LaunchedEffect
        delay(250)
        catalogCall { loadArtwork(loadAnime(activeFeatured.id), token) }?.let { artwork ->
            enhancements[activeFeatured.id] = artwork
        }
    }

    val activeResumeEpisode = remember(activeResume, activeFeatured.id) {
        activeResume?.let { parseEpisodeNumber(it.episodeKey, activeFeatured.id.toLong()) }
    }
    val activeWatchLabel = when {
        activeResumeEpisode != null -> "Resume E$activeResumeEpisode"
        activeResume != null -> "Resume"
        else -> "Watch"
    }

    Box(
        Modifier
            .fillMaxWidth()
            .height(heroHeight),
    ) {
        // Layer 1: HorizontalPager containing artwork only with subtle parallax & crossfade.
        HorizontalPager(
            state = pagerState,
            modifier = Modifier.matchParentSize(),
            beyondViewportPageCount = 1,
            key = { featuredList[it].id.toLong() },
        ) { page ->
            val item = featuredList[page]
            val bannerFailed = failedBanners[item.id] == true
            val safeBanner = item.bannerImage?.takeIf { !bannerFailed && it.startsWith("https://") }
            val cover = item.coverImage?.best()
            val pageOffset = ((pagerState.currentPage - page) + pagerState.currentPageOffsetFraction)
                .coerceIn(-1f, 1f)
            Box(Modifier.fillMaxSize().clipToBounds()) {
                LayeredArtwork(
                    base = safeBanner ?: cover,
                    enhancement = enhancements[item.id]?.backdrop,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            scaleX = 1.12f
                            scaleY = 1.12f
                            translationX = pageOffset * size.width * 0.08f
                            alpha = (1f - abs(pageOffset) * 0.25f).coerceIn(0.45f, 1f)
                        },
                    baseScale = ContentScale.Crop,
                    baseAlignment = Alignment.TopCenter,
                    onBaseError = {
                        if (safeBanner != null) failedBanners[item.id] = true
                    },
                )
            }
        }

        // Layer 2: Stationary gradient scrims (status bar protection + bottom background blend).
        Box(
            Modifier
                .matchParentSize()
                .background(
                    Brush.verticalGradient(
                        0f to Color(0xA60D1417),
                        0.28f to Color(0x1A0D1417),
                        0.56f to Color(0x5812181B),
                        0.84f to Color(0xE012181B),
                        1f to background,
                    ),
                ),
        )

        // Layer 3: Stationary foreground (fixed brand bar + animated active title/metadata + anchored actions).
        HomeBrandHeader(
            Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .displayCutoutPadding()
                .padding(start = 20.dp, end = 20.dp, top = 8.dp)
                .align(Alignment.TopStart),
        )

        Column(
            Modifier
                .fillMaxWidth()
                .align(Alignment.BottomStart)
                .padding(start = 20.dp, end = 20.dp, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            AnimatedContent(
                targetState = activeFeatured,
                transitionSpec = {
                    if (effectiveMotion) {
                        (
                            fadeIn(tween(220)) + slideInVertically(tween(220)) { it / 6 }
                            ) togetherWith (
                            fadeOut(tween(140)) + slideOutVertically(tween(140)) { -it / 8 }
                            )
                    } else {
                        EnterTransition.None togetherWith ExitTransition.None
                    }
                },
                label = "Hero title and metadata",
            ) { featured ->
                val logo = enhancements[featured.id]?.logo
                var logoLoaded by remember(featured.id, logo) { mutableStateOf(false) }
                val metadata = heroMetadata(
                    score = featured.averageScore?.toInt(),
                    year = featured.seasonYear?.toInt(),
                    episodeCount = featured.episodes?.toInt(),
                    genres = featured.genres,
                )
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Box(Modifier.fillMaxWidth().heightIn(min = if (logo == null) 0.dp else 60.dp)) {
                        if (!logoLoaded) {
                            Label(featured.title.display(), size = 30, maxLines = 2, weight = FontWeight.SemiBold)
                        }
                        if (logo != null) AsyncImage(
                            model = ImageRequest.Builder(LocalContext.current)
                                .data(logo)
                                .memoryCacheKey(logo)
                                .diskCacheKey(logo)
                                .crossfade(160)
                                .build(),
                            contentDescription = if (logoLoaded) featured.title.display() else null,
                            modifier = Modifier.fillMaxWidth(.78f).height(60.dp).graphicsLayer {
                                alpha = if (logoLoaded) 1f else 0f
                            },
                            contentScale = ContentScale.Fit,
                            alignment = Alignment.BottomStart,
                            onSuccess = { logoLoaded = true },
                            onError = { logoLoaded = false },
                        )
                    }
                    if (metadata.isNotEmpty()) Label(metadata, size = 13, muted = true)
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                val canWatch = (activeFeatured.episodes ?: 0u) > 0u
                if (canWatch) {
                    StillSplitButton(
                        text = activeWatchLabel,
                        glyph = AlphaIcon.Play,
                        primary = true,
                        solo = false,
                        onClick = { watch(activeFeatured.id, activeResumeEpisode) },
                    )
                }
                StillSplitButton(
                    text = "Details",
                    glyph = AlphaIcon.Right,
                    primary = !canWatch,
                    solo = !canWatch,
                    trailingIcon = true,
                    onClick = { open(activeFeatured.id) },
                )
            }

            // Layer 4: Independent capsule dot/pill indicators positioned cleanly below actions.
            if (featuredList.size > 1) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(percent = 50))
                        .background(Color(0x660E1518))
                        .padding(horizontal = 9.dp, vertical = 5.dp),
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    repeat(featuredList.size) { index ->
                        val active = pagerState.currentPage == index
                        val dotWidth by animateDpAsState(
                            targetValue = if (active) 18.dp else 6.dp,
                            animationSpec = if (effectiveMotion) StillMotion.dpSpatial else tween(0),
                            label = "Hero indicator width",
                        )
                        Box(
                            Modifier
                                .height(6.dp)
                                .width(dotWidth)
                                .clip(CircleShape)
                                .background(if (active) StillColors.accent else Color(0x66F2F4F1)),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun HomeBrandHeader(modifier: Modifier = Modifier) {
    Row(
        modifier = modifier.heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        StillIcon(AlphaIcon.Brand, alphaAccent, Modifier.size(24.dp))
        Label("still.", size = 24, weight = FontWeight.SemiBold)
    }
}

@Composable
private fun ContinueWatchingShelf(
    items: List<EpisodeProgress>,
    onResume: (EpisodeProgress) -> Unit,
    onDetails: (EpisodeProgress) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        StillSectionHeader("Continue watching", Modifier.padding(horizontal = 20.dp))
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            contentPadding = PaddingValues(horizontal = 20.dp),
        ) {
            items(items, key = { it.episodeKey }, contentType = { "continue" }) { entry ->
                val progress = if (entry.durationMs > 0L) {
                    (entry.positionMs.toFloat() / entry.durationMs.toFloat()).coerceIn(0f, 1f)
                } else 0f
                val episodeNum = entry.animeId?.let { parseEpisodeNumber(entry.episodeKey, it) }
                val timeLabel = if (entry.durationMs > 0L) {
                    val left = formatPlayerTime((entry.durationMs - entry.positionMs).coerceAtLeast(0L))
                    "$left left"
                } else {
                    "Resume from ${formatPlayerTime(entry.positionMs)}"
                }
                val sub = if (episodeNum != null) "E$episodeNum · $timeLabel" else timeLabel
                Column(
                    Modifier
                        .width(232.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(StillColors.surfaceHigh)
                        .clickable(enabled = entry.animeId != null, role = Role.Button) { onResume(entry) }
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Label(entry.title.ifBlank { entry.episodeKey }, size = 14, weight = FontWeight.SemiBold, maxLines = 1)
                            Label(sub, size = 12, muted = true, maxLines = 1)
                        }
                        if (entry.animeId != null) {
                            Box(
                                Modifier
                                    .size(30.dp)
                                    .clip(CircleShape)
                                    .clickable(role = Role.Button) { onDetails(entry) }
                                    .semantics { contentDescription = "Details" },
                                contentAlignment = Alignment.Center,
                            ) {
                                StillIcon(AlphaIcon.Info, StillColors.muted, Modifier.size(16.dp))
                            }
                        }
                        Box(
                            Modifier.size(32.dp).clip(CircleShape).background(StillColors.surfaceHighest),
                            contentAlignment = Alignment.Center,
                        ) {
                            StillIcon(AlphaIcon.Play, StillColors.accent, Modifier.size(15.dp))
                        }
                    }
                    if (progress > 0f) {
                        Box(
                            Modifier.fillMaxWidth().height(3.dp).clip(RoundedCornerShape(2.dp)).background(Color(0x33D5EFE9)),
                        ) {
                            Box(
                                Modifier.fillMaxWidth(progress).height(3.dp).clip(RoundedCornerShape(2.dp)).background(StillColors.accent),
                            )
                        }
                    }
                }
            }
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
                if (last == null) return@collectLatest
                val loader = SingletonImageLoader.get(context)
                for (offset in 1..2) {
                    val next = unique.getOrNull(last + offset) ?: continue
                    val base = next.coverImage?.forWidth(width)
                    if (base != null) {
                        loader.enqueue(
                            ImageRequest.Builder(context)
                                .data(base)
                                .size(width, height)
                                .memoryCacheKey(base)
                                .diskCacheKey(base)
                                .build(),
                        )
                    }
                    if (offset == 1) {
                        posters.prefetch(next)?.takeUnless { it == base }?.let { url ->
                            loader.enqueue(
                                ImageRequest.Builder(context)
                                    .data(url)
                                    .size(width, height)
                                    .memoryCacheKey(url)
                                    .diskCacheKey(url)
                                    .build(),
                            )
                        }
                    }
                }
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
                    Poster(anime.coverImage?.forWidth(width), Modifier.fillMaxWidth().height(164.dp), posters.visible(anime))
                    Label(anime.title.display(), maxLines = 1, weight = FontWeight.SemiBold)
                    val meta = listOfNotNull(
                        anime.seasonYear?.toString(),
                        anime.genres.firstOrNull()?.takeIf(String::isNotBlank),
                    ).joinToString(" · ")
                    if (meta.isNotEmpty()) Label(meta, size = 12, muted = true, maxLines = 1)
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
    exploration: List<AnimeSummary>,
    posters: VisiblePosters,
    list: LazyListState,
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

    val context = LocalContext.current
    val density = LocalDensity.current
    val historyPrefs = remember(context.applicationContext) {
        context.applicationContext.getSharedPreferences("search_history", Context.MODE_PRIVATE)
    }
    var recentSearches by remember {
        mutableStateOf(
            historyPrefs.getString("queries", null)
                ?.split('\u001F')
                ?.filter(String::isNotBlank)
                .orEmpty(),
        )
    }
    fun rememberQuery(term: String) {
        val clean = term.trim()
        if (clean.length < 2) return
        val next = (listOf(clean) + recentSearches.filterNot { it.equals(clean, ignoreCase = true) }).take(8)
        recentSearches = next
        historyPrefs.edit().putString("queries", next.joinToString("\u001F")).apply()
    }
    HintDuringScroll(list)
    val thumbPx = with(density) { 60.dp.roundToPx() }
    val exploring = query.isBlank()
    val entries = if (exploring) remember(exploration) { exploration.distinctBy { it.id } } else search.rows
    var solidHeaderHeightPx by remember { mutableIntStateOf(0) }
    val headerBottomInset = with(density) { solidHeaderHeightPx.toDp() } + 8.dp

    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            state = list,
            modifier = Modifier.fillMaxSize().displayCutoutPadding(),
            contentPadding = PaddingValues(top = headerBottomInset, bottom = LocalCatalogBottomPadding.current),
        ) {
            item("heading") {
                StillSectionHeader(
                    if (exploring) "Explore anime" else "Search results",
                    Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                )
            }
            items(entries, key = { it.id.toLong() }, contentType = { "result" }) { entry ->
                Row(
                    Modifier.fillMaxWidth().clickable(role = Role.Button) {
                        if (!exploring) rememberQuery(query)
                        open(entry.id)
                    }
                        .padding(horizontal = 20.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Poster(entry.coverImage?.forWidth(thumbPx), Modifier.size(60.dp, 85.dp), posters.visible(entry))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Label(entry.title.display(), weight = FontWeight.SemiBold)
                        val meta = listOfNotNull(
                            entry.seasonYear?.toString(),
                            entry.genres.take(2).takeIf { it.isNotEmpty() }?.joinToString(" / "),
                        ).joinToString(" · ")
                        if (meta.isNotEmpty()) Label(meta, size = 13, muted = true, maxLines = 1)
                    }
                    StillIcon(AlphaIcon.Right, secondary, Modifier.size(18.dp))
                }
            }
            item("search-status", contentType = "status") {
                when {
                    search.loading -> StillLoadingView("Searching…")
                    search.failed -> Box(Modifier.padding(20.dp)) {
                        StillStatusCard(
                            title = "Search failed",
                            subtitle = "Check your connection and try again.",
                            actionLabel = "Retry",
                            onAction = { search.retry++ },
                            isError = true,
                        )
                    }
                    search.hasMore -> Box(Modifier.padding(horizontal = 20.dp, vertical = 10.dp)) {
                        StillChip(label = "Load more results", selected = false, onClick = { search.page++ })
                    }
                    query.isNotBlank() && search.rows.isEmpty() -> Box(Modifier.padding(20.dp)) {
                        StillStatusCard(
                            title = "No matches found",
                            subtitle = "Try a shorter title or romaji spelling.",
                        )
                    }
                }
            }
        }

        Column(
            Modifier
                .fillMaxWidth()
                .align(Alignment.TopCenter),
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .background(background)
                    .onSizeChanged { solidHeaderHeightPx = it.height }
                    .statusBarsPadding()
                    .displayCutoutPadding()
                    .padding(bottom = 6.dp),
            ) {
                Label("Search", Modifier.padding(horizontal = 20.dp, vertical = 14.dp), size = 32, weight = FontWeight.SemiBold)
                SearchField(query, onQuery)
                if (exploring && recentSearches.isNotEmpty()) {
                    Row(
                        Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Label("Recent searches", size = 13, muted = true, weight = FontWeight.Medium)
                        Action("Clear") {
                            recentSearches = emptyList()
                            historyPrefs.edit().remove("queries").apply()
                        }
                    }
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(recentSearches, key = { it }) { item ->
                            StillChip(label = item, selected = false, onClick = { onQuery(item) })
                        }
                    }
                }
            }
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(16.dp)
                    .background(
                        Brush.verticalGradient(
                            0f to background,
                            0.55f to background.copy(alpha = 0.72f),
                            1f to Color.Transparent,
                        ),
                    ),
            )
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
    onArtworkError: (CatalogException) -> Unit,
    startWatching: Boolean,
    initialEpisode: Int?,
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
    LaunchedEffect(details, token) {
        val anime = details ?: return@LaunchedEffect
        if (token.isBlank()) return@LaunchedEffect
        artwork = try {
            withContext(Dispatchers.IO) { loadArtwork(anime, token) }
        } catch (error: CatalogException) {
            onArtworkError(error)
            null
        }
        artwork?.poster?.let { rememberPoster(id, it) }
    }

    val anime = details
    if (anime == null) {
        Column(Modifier.fillMaxSize().statusBarsPadding().displayCutoutPadding()) {
            Box(Modifier.padding(start = 16.dp, top = 8.dp)) {
                AlphaAction(AlphaIcon.Back, "Back", back)
            }
            Loading(error) { retry++ }
        }
        return
    }
    val context = LocalContext.current
    val progressVersion by StillDatabase.progressVersion.collectAsState()
    var savedProgress by remember(id) { mutableStateOf<Map<String, EpisodeProgress>>(emptyMap()) }
    var latestResume by remember(id) { mutableStateOf<EpisodeProgress?>(null) }
    var resumeLoaded by remember(id) { mutableStateOf(false) }
    LaunchedEffect(id, progressVersion) {
        val db = StillDatabase.get(context)
        savedProgress = withContext(Dispatchers.IO) { db.progressForAnime(id.toLong()) }
        latestResume = withContext(Dispatchers.IO) { db.latestEpisodeForAnime(id.toLong()) }
        resumeLoaded = true
    }
    val resumeEpisodeNumber = remember(latestResume, id) {
        latestResume?.let { parseEpisodeNumber(it.episodeKey, id.toLong()) }
    }
    val episodeImages = remember(artwork) { artwork?.episodes.orEmpty().associate { it.number to it.url } }
    val synopsis = remember(anime.description) {
        anime.description?.let { Html.fromHtml(it, Html.FROM_HTML_MODE_LEGACY).toString().trim() }
    }
    val list = rememberLazyListState()
    HintDuringScroll(list)
    val scope = rememberCoroutineScope()
    val episodeCount = anime.episodes?.toInt()?.coerceAtLeast(0) ?: 0
    val ranges = remember(episodeCount) { buildEpisodeRanges(episodeCount) }
    var selectedRange by rememberSaveable(id.toLong()) { mutableIntStateOf(0) }
    var descending by rememberSaveable(id.toLong()) { mutableStateOf(false) }
    var autoOpened by rememberSaveable(id.toLong(), startWatching, initialEpisode) { mutableStateOf(false) }
    var watchEpisode by rememberSaveable(id.toLong()) {
        mutableStateOf<Int?>(
            if (startWatching && episodeCount > 0 && initialEpisode != null) {
                initialEpisode.coerceIn(1, episodeCount)
            } else {
                null
            },
        )
    }
    LaunchedEffect(startWatching, initialEpisode, episodeCount, resumeLoaded, resumeEpisodeNumber) {
        if (startWatching && !autoOpened && episodeCount > 0 && (initialEpisode != null || resumeLoaded)) {
            watchEpisode = (initialEpisode ?: resumeEpisodeNumber ?: 1).coerceIn(1, episodeCount)
            autoOpened = true
        }
    }
    val visibleNumbers = remember(episodeCount, ranges, selectedRange, descending) {
        val base = if (ranges.isNotEmpty()) {
            val safe = selectedRange.coerceIn(0, ranges.lastIndex)
            ranges[safe].toList()
        } else {
            (1..episodeCount).toList()
        }
        if (descending) base.asReversed() else base
    }
    val hasSynopsisSection = !synopsis.isNullOrBlank() || anime.genres.isNotEmpty()
    val episodeAnchor = 1 + (if (hasSynopsisSection) 1 else 0) +
        (if (anime.related.isNotEmpty()) 1 else 0) + (if (anime.nextAiringEpisode != null) 1 else 0)

    LazyColumn(
        state = list,
        contentPadding = PaddingValues(bottom = LocalCatalogBottomPadding.current + 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item("hero", contentType = "hero") {
            AlphaHero(
                title = anime.title.display(),
                metadata = titleMetadata(anime.averageScore?.toInt(), anime.startDate.year?.toInt(), anime.episodes?.toInt()),
                banner = anime.bannerImage,
                cover = anime.coverImage?.best(),
                backdrop = artwork?.backdrop,
                logo = artwork?.logo,
                watchLabel = if (resumeEpisodeNumber != null) "Resume E$resumeEpisodeNumber" else "Watch",
                back = back,
                onWatch = if (episodeCount > 0) ({ watchEpisode = resumeEpisodeNumber ?: 1 }) else null,
                onEpisodes = if (episodeCount > 0) ({ scope.launch { list.animateScrollToItem(episodeAnchor) } }) else null,
            )
        }
        anime.nextAiringEpisode?.let { next ->
            item("airing", contentType = "metadata") {
                val date = Instant.ofEpochSecond(next.airingAt).atZone(ZoneId.systemDefault())
                    .format(DateTimeFormatter.ofPattern("MMM d, HH:mm"))
                Box(
                    Modifier
                        .padding(horizontal = 20.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(StillColors.surfaceHigh)
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    Label("Episode ${next.episode} airs $date", size = 13, muted = true)
                }
            }
        }
        if (hasSynopsisSection) {
            item("synopsis", contentType = "synopsis") {
                Column(
                    Modifier
                        .padding(horizontal = 20.dp)
                        .animateContentSize(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (anime.genres.isNotEmpty()) {
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(anime.genres.take(5), key = { it }) { genre ->
                                Box(
                                    Modifier
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(StillColors.surfaceHigh)
                                        .padding(horizontal = 10.dp, vertical = 5.dp),
                                ) {
                                    Label(genre, size = 12, muted = true)
                                }
                            }
                        }
                    }
                    if (!synopsis.isNullOrBlank()) {
                        Label(synopsis, maxLines = if (expanded) Int.MAX_VALUE else 4, size = 14)
                        if (synopsis.length > 180 || expanded) {
                            StillChip(
                                label = if (expanded) "Show less" else "Read more",
                                selected = false,
                                onClick = { expanded = !expanded },
                            )
                        }
                    }
                }
            }
        }
        if (anime.related.isNotEmpty()) {
            item("seasons", contentType = "seasons") {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    StillSectionHeader("Seasons and related titles", Modifier.padding(horizontal = 20.dp))
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 20.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        items(anime.related, key = { it.id.toLong() }, contentType = { "season" }) { related ->
                            Row(
                                Modifier
                                    .width(196.dp)
                                    .height(78.dp)
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(StillColors.surfaceHigh)
                                    .clickable(role = Role.Button) { open(related.id) }
                                    .padding(8.dp),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Poster(related.coverImage?.forWidth(120), Modifier.size(42.dp, 62.dp))
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                    Label(related.title.display(), maxLines = 2, size = 13, weight = FontWeight.SemiBold)
                                    val meta = listOfNotNull(
                                        related.format?.takeIf(String::isNotBlank)?.replace('_', ' '),
                                        related.startDate.year?.toString(),
                                    ).joinToString(" · ")
                                    if (meta.isNotEmpty()) Label(meta, size = 11, muted = true, maxLines = 1)
                                }
                            }
                        }
                    }
                }
            }
        }
        if (episodeCount > 0) {
            item("episode-heading", contentType = "episode-heading") {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    StillSectionHeader(
                        title = "Episodes",
                        trailing = if (descending) "Newest first" else "Oldest first",
                        onTrailingClick = { descending = !descending },
                        modifier = Modifier.padding(horizontal = 20.dp),
                    )
                    if (ranges.isNotEmpty()) {
                        EpisodeRangeSelector(
                            ranges = ranges,
                            selectedIndex = selectedRange.coerceIn(0, ranges.lastIndex),
                            onSelect = { selectedRange = it },
                        )
                    }
                }
            }
            items(visibleNumbers, key = { it }, contentType = { "episode" }) { number ->
                val epKey = "al-${anime.id}-ep-$number"
                val progress = savedProgress[epKey]
                Box(Modifier.padding(horizontal = 20.dp)) {
                    EpisodeBrowserRow(
                        item = BrowserEpisodeItem(
                            key = epKey,
                            number = number,
                            title = "Episode $number",
                            thumbnailUrl = episodeImages[number.toUInt()],
                            positionMs = progress?.positionMs ?: 0L,
                            durationMs = progress?.durationMs ?: 0L,
                            completed = progress?.completed == true,
                            isCurrent = resumeEpisodeNumber == number,
                        ),
                        onClick = { watchEpisode = number },
                    )
                }
            }
        }
    }
    val selected = watchEpisode
    if (selected != null) {
        AlphaSheet(onDismiss = { watchEpisode = null }, blur = blur) {
            Label("Episode $selected", size = 22, weight = FontWeight.SemiBold)
            Label(anime.title.display(), muted = true)
            StillStatusCard(
                title = "Playback unavailable",
                subtitle = "Playback is currently unavailable. Please try again later.",
                actionLabel = "Close",
                onAction = { watchEpisode = null },
            )
        }
    }
}

private fun titleMetadata(score: Int?, year: Int?, episodeCount: Int?): String =
    listOfNotNull(score?.let { "$it%" }, year?.toString(), episodeCount?.let { "$it episodes" })
        .joinToString(" · ")

internal fun heroMetadata(score: Int?, year: Int?, episodeCount: Int?, genres: List<String>): String =
    titleMetadata(score, year, episodeCount).ifBlank {
        genres.filter(String::isNotBlank).take(2).joinToString(" · ")
    }

@Composable
private fun AlphaHero(
    title: String?,
    metadata: String,
    brand: Boolean = false,
    banner: String? = null,
    cover: String? = null,
    backdrop: String? = null,
    logo: String? = null,
    watchLabel: String = "Watch",
    back: (() -> Unit)? = null,
    onWatch: (() -> Unit)? = null,
    onEpisodes: (() -> Unit)? = null,
    onDetails: (() -> Unit)? = null,
) {
    val screen = LocalConfiguration.current
    val isLandscape = screen.screenWidthDp > screen.screenHeightDp
    val heroHeight = if (isLandscape) {
        (screen.screenHeightDp * 0.72f).dp.coerceIn(220.dp, 320.dp)
    } else {
        (screen.screenHeightDp * 0.55f).dp.coerceIn(320.dp, 480.dp)
    }
    val artHeight = (heroHeight * 0.86f).coerceAtLeast(200.dp)
    var bannerFailed by remember(banner) { mutableStateOf(false) }
    val safeBanner = banner?.takeIf { !bannerFailed && it.startsWith("https://") }
    val showArt = safeBanner != null || cover != null || backdrop != null
    var logoLoaded by remember(logo) { mutableStateOf(false) }
    Box(Modifier.fillMaxWidth().then(if (showArt) Modifier.heightIn(min = heroHeight) else Modifier)) {
        if (showArt) {
            LayeredArtwork(
                base = safeBanner ?: cover,
                enhancement = backdrop,
                modifier = Modifier.fillMaxWidth().height(artHeight),
                baseScale = ContentScale.Crop,
                baseAlignment = Alignment.TopCenter,
                onBaseError = { if (safeBanner != null) bannerFailed = true },
            )
            Box(
                Modifier.fillMaxWidth().height(artHeight).background(
                    Brush.verticalGradient(
                        0f to Color(0x990D1417),
                        0.28f to Color(0x1A0D1417),
                        0.58f to Color(0x5212181B),
                        0.84f to Color(0xDC12181B),
                        1f to background,
                    ),
                ),
            )
        }
        Column(
            Modifier.fillMaxWidth()
                .statusBarsPadding()
                .displayCutoutPadding()
                .padding(start = 20.dp, end = 20.dp, top = 8.dp)
                .align(Alignment.TopStart),
        ) {
            if (brand) {
                Row(
                    Modifier.heightIn(min = 48.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    AlphaGlyph(AlphaIcon.Brand, alphaAccent, Modifier.size(24.dp))
                    Label("still.", size = 24, weight = FontWeight.SemiBold)
                }
            } else if (back != null) {
                AlphaAction(AlphaIcon.Back, "Back", back)
            }
        }
        if (title != null) {
            Column(
                Modifier.fillMaxWidth()
                    .align(Alignment.BottomStart)
                    .padding(start = 20.dp, end = 20.dp, top = 88.dp, bottom = 8.dp),
                verticalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                Box(Modifier.fillMaxWidth().heightIn(min = if (logo == null) 0.dp else 64.dp)) {
                    if (!logoLoaded) {
                        Label(title, size = 30, maxLines = 2, weight = FontWeight.SemiBold)
                    }
                    if (logo != null) AsyncImage(
                        model = ImageRequest.Builder(LocalContext.current)
                            .data(logo)
                            .memoryCacheKey(logo)
                            .diskCacheKey(logo)
                            .crossfade(160)
                            .build(),
                        contentDescription = if (logoLoaded) title else null,
                        modifier = Modifier.fillMaxWidth(.78f).height(64.dp).graphicsLayer {
                            alpha = if (logoLoaded) 1f else 0f
                        },
                        contentScale = ContentScale.Fit,
                        alignment = Alignment.BottomStart,
                        onSuccess = { logoLoaded = true },
                        onError = { logoLoaded = false },
                    )
                }
                if (metadata.isNotEmpty()) Label(metadata, size = 13, muted = true)
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    val hasPair = listOfNotNull(onWatch, onEpisodes, onDetails).size >= 2
                    if (onWatch != null) StillSplitButton(watchLabel, AlphaIcon.Play, primary = true, solo = !hasPair, onClick = onWatch)
                    if (onEpisodes != null) StillSplitButton("Episodes", AlphaIcon.List, primary = false, solo = !hasPair, onClick = onEpisodes)
                    if (onDetails != null) StillSplitButton(
                        text = "Details",
                        glyph = AlphaIcon.Right,
                        primary = onWatch == null,
                        solo = !hasPair,
                        trailingIcon = true,
                        onClick = onDetails,
                    )
                }
            }
        }
    }
}

@Composable
private fun AlphaAction(glyph: AlphaIcon, description: String, onClick: () -> Unit) {
    StillIconButton(description = description, onClick = onClick) {
        AlphaGlyph(glyph, foreground, Modifier.size(20.dp))
    }
}

private fun CoverImage.best(): String? = listOf(extraLarge, large, medium).firstOrNull { it?.startsWith("https://") == true }

private fun CoverImage.forWidth(pixels: Int): String? = when {
    pixels <= 120 -> listOf(medium, large, extraLarge).firstOrNull { it?.startsWith("https://") == true }
    pixels <= 230 -> listOf(large, extraLarge, medium).firstOrNull { it?.startsWith("https://") == true }
    else -> best()
}?.takeIf(String::isNotBlank)

@Composable
private fun Poster(url: String?, modifier: Modifier, enhancement: String? = null) {
    LayeredArtwork(url, enhancement, modifier.clip(RoundedCornerShape(StillSpacing.posterRadius)).background(panel))
}

@Composable
private fun LayeredArtwork(
    base: String?,
    enhancement: String?,
    modifier: Modifier,
    baseScale: ContentScale = ContentScale.Crop,
    baseAlignment: Alignment = Alignment.Center,
    onBaseError: () -> Unit = {},
) {
    val context = LocalContext.current
    var baseLoaded by remember(base) { mutableStateOf(false) }
    var enhancedLoaded by remember(base, enhancement) { mutableStateOf(false) }
    val baseRequest = remember(context, base) {
        base?.let {
            ImageRequest.Builder(context)
                .data(it)
                .memoryCacheKey(it)
                .diskCacheKey(it)
                .crossfade(160)
                .build()
        }
    }
    val enhancementRequest = remember(context, enhancement, base) {
        if (enhancement != null && enhancement != base) {
            ImageRequest.Builder(context)
                .data(enhancement)
                .memoryCacheKey(enhancement)
                .diskCacheKey(enhancement)
                .crossfade(180)
                .build()
        } else null
    }
    Box(modifier.then(if (baseLoaded) Modifier.testTag("anilist_artwork_loaded") else Modifier)) {
        if (baseRequest != null) AsyncImage(
            model = baseRequest,
            contentDescription = null,
            modifier = Modifier.matchParentSize(),
            contentScale = baseScale,
            alignment = baseAlignment,
            onSuccess = { baseLoaded = true },
            onError = {
                baseLoaded = false
                onBaseError()
            },
        )
        if (enhancementRequest != null) AsyncImage(
            model = enhancementRequest,
            contentDescription = null,
            modifier = Modifier.matchParentSize().graphicsLayer {
                alpha = if (enhancedLoaded) 1f else 0f
            },
            contentScale = ContentScale.Crop,
            alignment = baseAlignment,
            onSuccess = { enhancedLoaded = true },
            onError = { enhancedLoaded = false },
        )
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
    if (error) {
        Box(Modifier.padding(20.dp)) {
            StillStatusCard(
                title = "Could not load AniList",
                subtitle = "Check your connection and try again.",
                actionLabel = "Retry",
                onAction = retry,
                isError = true,
            )
        }
    } else {
        StillLoadingView("Loading catalog…")
    }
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
