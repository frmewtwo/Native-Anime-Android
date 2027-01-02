package dev.nativeanime.alpha

import android.content.Context
import androidx.lifecycle.repeatOnLifecycle
import android.text.Html
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.zIndex
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.animation.core.Animatable
import kotlinx.coroutines.CoroutineStart
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.SingletonImageLoader
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.async
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uniffi.native_anime_core.AnimeSummary
import uniffi.native_anime_core.Artwork
import uniffi.native_anime_core.CatalogException
import uniffi.native_anime_core.CoverImage
import uniffi.native_anime_core.Details
import uniffi.native_anime_core.Discovery
import uniffi.native_anime_core.DiscoveryExtra
import uniffi.native_anime_core.RelatedAnime
import uniffi.native_anime_core.SearchFilter
import uniffi.native_anime_core.Season
import uniffi.native_anime_core.Titles
import uniffi.native_anime_core.TrailerInfo
import uniffi.native_anime_core.configureCatalogCache
import uniffi.native_anime_core.loadAnime
import uniffi.native_anime_core.loadArtwork
import uniffi.native_anime_core.loadDiscovery
import uniffi.native_anime_core.loadDiscoveryExtra
import uniffi.native_anime_core.loadPoster
import uniffi.native_anime_core.searchAnime
import uniffi.native_anime_core.searchAnimeFiltered
import uniffi.native_anime_core.setTmdbArtworkScope

internal val LocalCatalogBottomPadding = staticCompositionLocalOf { 0.dp }
internal const val HOME_HERO_FEATURED_LIMIT = 8

private enum class DetailsSegment(val label: String) {
    Overview("Overview"),
    Episodes("Episodes"),
    Related("Related"),
}

private object SeriesArtCache {
    data class Entry(
        val title: String? = null,
        val format: String? = null,
        val bannerUrl: String? = null,
        val coverUrl: String? = null,
    )
    private const val MAX_ENTRIES = 64
    private val map = object : LinkedHashMap<Long, Entry>(MAX_ENTRIES, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, Entry>?): Boolean =
            size > MAX_ENTRIES
    }

    @Synchronized
    fun get(animeId: Long): Entry? = map[animeId]

    @Synchronized
    fun put(animeId: Long, entry: Entry) {
        map[animeId] = entry
    }

    @Synchronized
    fun clear() {
        map.clear()
    }
}

@Composable
internal fun CatalogApp(playback: PlaybackSessionModel) {
    val context = LocalContext.current
    val palette = LocalStillPalette.current
    val themeConfig = LocalStillThemeConfig.current
    val effectiveMotion = LocalStillMotionEnabled.current
    val store = remember(context.applicationContext) {
        StillPreferencesStore.get(context.applicationContext)
    }
    val cacheClearEpoch by store.cacheClearEpoch.collectAsState()
    val credential = remember(context.applicationContext) {
        ArtworkCredential(context.applicationContext)
    }
    val scope = rememberCoroutineScope()
    val preferences = remember(context.applicationContext) {
        context.applicationContext.getSharedPreferences("appearance", Context.MODE_PRIVATE)
    }

    var token by remember { mutableStateOf("") }
    var catalogReady by remember { mutableStateOf(false) }
    var tabHistory by rememberSaveable { mutableStateOf(arrayListOf(CatalogTab.Home.name)) }
    val tab = CatalogTab.valueOf(tabHistory.last())
    val selectTab: (CatalogTab) -> Unit = { selected ->
        if (selected != tab) {
            tabHistory = ArrayList(tabHistory.filterNot { it == selected.name } + selected.name)
        }
    }
    var animeId by rememberSaveable { mutableStateOf<Long?>(null) }
    var watchFromHome by rememberSaveable { mutableStateOf(false) }
    var watchEpisodeFromHome by rememberSaveable { mutableStateOf<String?>(null) }
    val activePlayback = playback.session
    val activity = LocalActivity.current

    var query by rememberSaveable { mutableStateOf("") }
    val search = remember { CatalogSearch() }
    val homeListState = rememberLazyListState()
    val searchListState = rememberLazyListState()
    val tabState = rememberSaveableStateHolder()

    var connection by remember { mutableStateOf(ArtworkConnection.Off) }
    var enhancement by remember { mutableStateOf(false) }
    var validated by remember { mutableStateOf(false) }
    var savingCredential by remember { mutableStateOf(false) }
    var artworkRetry by remember { mutableIntStateOf(0) }
    var logoCredentialScope by remember { mutableStateOf("") }
    val artworkToken = token.takeIf { enhancement && validated }.orEmpty()
    val reportArtworkError: (CatalogException) -> Unit = { error ->
        if (artworkToken.isNotEmpty() && token == artworkToken && enhancement) {
            connection = artworkFailure(error)
            if (connection == ArtworkConnection.Rejected) validated = false
        }
    }
    LaunchedEffect(cacheClearEpoch) {
        if (cacheClearEpoch > 0L) SeriesArtCache.clear()
    }
    val posters = remember(artworkToken, cacheClearEpoch) {
        VisiblePosters(artworkToken, scope, onError = reportArtworkError)
    }
    androidx.compose.runtime.DisposableEffect(posters) {
        onDispose { posters.clear() }
    }

    val titleLogos = remember(token, validated, logoCredentialScope, cacheClearEpoch) {
        val activeToken = token.takeIf { it.isNotBlank() && validated && logoCredentialScope.isNotEmpty() }.orEmpty()
        val activeScope = if (activeToken.isNotEmpty()) logoCredentialScope else ""
        TitleLogoRepository(activeToken, activeScope, scope) {
            if (activeToken.isNotEmpty() && token == activeToken) {
                connection = ArtworkConnection.Rejected
                validated = false
            }
        }
    }
    androidx.compose.runtime.DisposableEffect(titleLogos) {
        onDispose { titleLogos?.close() }
    }

    var home by remember { mutableStateOf<Discovery?>(null) }
    var homeError by remember { mutableStateOf(false) }
    var homeLoading by remember { mutableStateOf(false) }
    var homeRetry by remember { mutableIntStateOf(0) }
    var homeExtra by remember { mutableStateOf<DiscoveryExtra?>(null) }
    var homeExtraLoading by remember { mutableStateOf(false) }

    LaunchedEffect(credential) {
        withContext(Dispatchers.IO) { configureCatalogCache(context.cacheDir.absolutePath) }
        catalogReady = true
        val stored = withContext(Dispatchers.IO) {
            val credentialScope = credential.scope()
            setTmdbArtworkScope(credentialScope)
            val value = runCatching { credential.read() }.getOrDefault("")
            Triple(value, preferences.getBoolean("tmdb_enhanced", value.isNotEmpty()), credentialScope)
        }
        token = stored.first
        enhancement = stored.second
        logoCredentialScope = stored.third
    }

    val usesTmdb = enhancement || themeConfig.titleArtworkMode != TitleArtworkMode.TextOnly
    LaunchedEffect(token, artworkRetry, usesTmdb) {
        if (token.isBlank() || !usesTmdb) {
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
        if (!catalogReady) return@LaunchedEffect
        homeError = false
        homeLoading = true
        val fetched = catalogCall {
            val today = LocalDate.now()
            val season = when (today.monthValue) {
                in 1..3 -> Season.WINTER
                in 4..6 -> Season.SPRING
                in 7..9 -> Season.SUMMER
                else -> Season.FALL
            }
            loadDiscovery(season, today.year.toUShort())
        }
        if (fetched != null) {
            home = fetched
            homeError = false
        } else if (home == null) {
            homeError = true
        }
        homeLoading = false
    }

    LaunchedEffect(catalogReady, homeRetry) {
        if (!catalogReady) return@LaunchedEffect
        homeExtraLoading = true
        val fetched = catalogCall { loadDiscoveryExtra() }
        if (fetched != null) homeExtra = fetched
        homeExtraLoading = false
    }

    val homeFrameEligible = home != null && animeId == null && tab == CatalogTab.Home && activePlayback == null
    LaunchedEffect(homeFrameEligible) {
        if (homeFrameEligible) {
            withFrameNanos { }
            withFrameNanos { }
            StillExtensionController.warmUpAfterHomeFrame(context)
        }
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

    val miniPlayer = playback.miniPlayer
    val playbackExpanded = activePlayback != null && miniPlayer.ownsFullScreen
    val miniPlayerReservesSpace = activePlayback != null && miniPlayer.reservesCatalogSpace
    LaunchedEffect(activePlayback) {
        if (activePlayback != null) {
            val initialDest = activity?.let(playback::initialDestinationFor) ?: PlayerDestination.ExpandedPortrait
            miniPlayer.onSessionOpened(scope, initialDest, effectiveMotion)
        } else {
            miniPlayer.onSessionClosedExternally(scope)
        }
    }

    var predictiveProgress by remember { mutableFloatStateOf(0f) }
    PredictiveBackHandler(enabled = !playbackExpanded && (animeId != null || tabHistory.size > 1)) { progress ->
        try {
            progress.collect { event ->
                predictiveProgress = event.progress.coerceIn(0f, 1f)
            }
            predictiveProgress = 0f
            back()
        } catch (e: CancellationException) {
            predictiveProgress = 0f
            throw e
        }
    }

    CompositionLocalProvider(LocalTitleLogos provides titleLogos) {
    Box(
        Modifier
            .fillMaxSize()
            .background(palette.background),
    ) {
        CatalogFrameRate {
            val activeListAtTop by remember(tab, homeListState, searchListState) {
                derivedStateOf {
                    when (tab) {
                        CatalogTab.Home -> homeListState.firstVisibleItemIndex == 0 && homeListState.firstVisibleItemScrollOffset == 0
                        CatalogTab.Search -> searchListState.firstVisibleItemIndex == 0 && searchListState.firstVisibleItemScrollOffset == 0
                        CatalogTab.Settings -> true
                    }
                }
            }
            CatalogBody(
                playbackExpanded = playbackExpanded,
                miniPlayerReservesSpace = miniPlayerReservesSpace,
                miniPlayerController = miniPlayer,
                motion = themeConfig.expressiveMotion,
                animeId = animeId,
                tab = tab,
                atTop = activeListAtTop,
                select = selectTab,
            ) {
                val detailsId = animeId
                val backTransformModifier = if (effectiveMotion && predictiveProgress > 0f) {
                    Modifier.graphicsLayer {
                        val s = 1f - predictiveProgress * 0.055f
                        scaleX = s
                        scaleY = s
                        translationX = predictiveProgress * 22.dp.toPx()
                        alpha = (1f - predictiveProgress * 0.14f).coerceIn(0.8f, 1f)
                    }
                } else {
                    Modifier
                }

                val spatialScaleSpec = MaterialTheme.motionScheme.defaultSpatialSpec<Float>()
                val fastEffectsSpec = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
                AnimatedContent(
                    targetState = detailsId to tab,
                    modifier = backTransformModifier,
                    transitionSpec = {
                        val detailsTransition = (initialState.first == null) != (targetState.first == null)
                        when {
                            !effectiveMotion -> EnterTransition.None togetherWith ExitTransition.None
                            detailsTransition -> (
                                fadeIn(fastEffectsSpec) + scaleIn(
                                    initialScale = 0.95f,
                                    animationSpec = spatialScaleSpec,
                                )
                                ) togetherWith fadeOut(fastEffectsSpec)
                            else -> fadeIn(fastEffectsSpec) togetherWith fadeOut(fastEffectsSpec)
                        }
                    },
                    label = "Catalog destination transition",
                ) { (activeDetailsId, activeTab) ->
                    CompositionLocalProvider(
                        LocalNavAnimatedContentScope provides this,
                    ) {
                        if (activeDetailsId != null) {
                            if (catalogReady) DetailsScreen(
                                id = activeDetailsId.toUInt(),
                                summary = sequenceOf(
                                    home?.trending?.media.orEmpty(),
                                    home?.seasonal?.media.orEmpty(),
                                    homeExtra?.recentlyReleased?.media.orEmpty(),
                                    homeExtra?.popular?.media.orEmpty(),
                                    homeExtra?.upcoming?.media.orEmpty(),
                                    homeExtra?.topRated?.media.orEmpty(),
                                    homeExtra?.movies?.media.orEmpty(),
                                    search.rows,
                                ).flatten().firstOrNull { it.id.toLong() == activeDetailsId },
                                token = artworkToken,
                                onArtworkError = reportArtworkError,
                                startWatching = watchFromHome,
                                initialEpisodeKey = watchEpisodeFromHome,
                                back = back,
                                cacheClearEpoch = cacheClearEpoch,
                                open = {
                                    watchFromHome = false
                                    watchEpisodeFromHome = null
                                    animeId = it.toLong()
                                },
                                launchPlayback = { request ->
                                    activity?.let { act ->
                                        val before = playback.session
                                        playback.open(act, request)
                                        if (before != null && playback.session === before && !miniPlayer.ownsFullScreen) {
                                            miniPlayer.expandToPortrait(
                                                scope = scope,
                                                motionEnabled = effectiveMotion,
                                            )
                                        }
                                    }
                                },
                                rememberArtwork = { anime, artwork ->
                                    posters.cacheHero(anime.id, artwork)
                                },
                            )
                        } else tabState.SaveableStateProvider(activeTab.name) {
                            when (activeTab) {
                                CatalogTab.Home -> HomeScreen(
                                    home = home,
                                    homeExtra = homeExtra,
                                    extraLoading = homeExtraLoading,
                                    loading = homeLoading,
                                    error = homeError,
                                    retry = { homeRetry++ },
                                    token = artworkToken,
                                    posters = posters,
                                    state = homeListState,
                                    predictiveEnabled = homeFrameEligible,
                                    watch = { id, episodeKey ->
                                        watchFromHome = true
                                        watchEpisodeFromHome = episodeKey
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
                                        open = {
                                            watchFromHome = false
                                            watchEpisodeFromHome = null
                                            animeId = it.toLong()
                                        },
                                    )
                                }
                                CatalogTab.Settings -> AlphaSettings(
                                    configured = token.isNotEmpty(),
                                    connection = connection,
                                    saving = savingCredential,
                                    enhancement = enhancement,
                                    onRetry = { artworkRetry++ },
                                    setEnhancement = { enabled ->
                                        enhancement = enabled
                                        preferences.edit().putBoolean("tmdb_enhanced", enabled).apply()
                                    },
                                    motion = themeConfig.expressiveMotion,
                                    onMotion = { enabled -> store.setExpressiveMotion(enabled) },
                                    onToken = onToken@{ value ->
                                        if (savingCredential) return@onToken null
                                        savingCredential = true
                                        run {
                                            val previous = connection
                                            try {
                                                val status = if (value.isEmpty()) ArtworkConnection.Off else checkArtworkCredential(value)
                                                if (value.isEmpty() || status == ArtworkConnection.Connected) {
                                                    logoCredentialScope = withContext(Dispatchers.IO) {
                                                        credential.save(value)
                                                        credential.scope().also(::setTmdbArtworkScope)
                                                    }
                                                    enhancement = value.isNotEmpty() && (token.isEmpty() || enhancement)
                                                    token = value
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

        val session = activePlayback
        if (session != null) {
            PlaybackScreen(
                session = session,
                miniPlayer = miniPlayer,
                onMinimize = {
                    miniPlayer.minimize(
                        scope = scope,
                        motionEnabled = effectiveMotion,
                        onStartMinimize = { activity?.let(playback::minimizeOrientation) },
                    )
                },
                onExpand = {
                    miniPlayer.expandToPortrait(
                        scope = scope,
                        motionEnabled = effectiveMotion,
                        onStartExpand = { activity?.let(playback::expandToPortraitOrientation) },
                    )
                },
                close = {
                    activity?.let(playback::close)
                    watchFromHome = false
                    watchEpisodeFromHome = null
                },
            )
        }
    }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun CatalogBody(
    playbackExpanded: Boolean,
    miniPlayerReservesSpace: Boolean,
    miniPlayerController: MiniPlayerController,
    motion: Boolean,
    animeId: Long?,
    tab: CatalogTab,
    atTop: Boolean,
    select: (CatalogTab) -> Unit,
    content: @Composable () -> Unit,
) {
    val palette = LocalStillPalette.current
    val effectiveMotion = LocalStillMotionEnabled.current && motion
    val density = LocalDensity.current
    val imeInsets = WindowInsets.ime
    val imeVisible by remember(density, imeInsets) {
        derivedStateOf { imeInsets.getBottom(density) > with(density) { 48.dp.roundToPx() } }
    }
    var modalDepth by remember { mutableIntStateOf(0) }
    val setModalSuppressed = remember {
        { suppressed: Boolean ->
            modalDepth = (modalDepth + if (suppressed) 1 else -1).coerceAtLeast(0)
        }
    }
    var dockHiddenByScroll by remember { mutableStateOf(false) }
    val scrollDeadZonePx = with(density) { 48.dp.toPx() }
    val dockScrollConnection = remember(scrollDeadZonePx) {
        var accumulatedDelta = 0f
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                val dy = available.y
                if (dy == 0f) return Offset.Zero
                if ((dy < 0f && accumulatedDelta > 0f) || (dy > 0f && accumulatedDelta < 0f)) {
                    accumulatedDelta = 0f
                }
                accumulatedDelta += dy
                if (accumulatedDelta <= -scrollDeadZonePx) {
                    dockHiddenByScroll = true
                    accumulatedDelta = 0f
                } else if (accumulatedDelta >= scrollDeadZonePx) {
                    dockHiddenByScroll = false
                    accumulatedDelta = 0f
                }
                return Offset.Zero
            }
        }
    }
    LaunchedEffect(atTop, tab, animeId) {
        if (atTop || animeId != null) dockHiddenByScroll = false
    }
    val dockShown = animeId == null && !playbackExpanded && !imeVisible && modalDepth == 0 && !dockHiddenByScroll
    val dockTranslationSpec = MaterialTheme.motionScheme.fastSpatialSpec<Float>()
    val dockAlphaSpec = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
    val dockTranslationProgress by animateFloatAsState(
        targetValue = if (dockShown) 0f else 1f,
        animationSpec = if (effectiveMotion) dockTranslationSpec else tween(0),
        label = "Floating dock translationY",
    )
    val dockAlphaProgress by animateFloatAsState(
        targetValue = if (dockShown) 1f else 0f,
        animationSpec = if (effectiveMotion) dockAlphaSpec else tween(0),
        label = "Floating dock alpha",
    )
    var navHeightPx by remember { mutableIntStateOf(with(density) { 64.dp.roundToPx() }) }
    val navInsetBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val miniPlayerClearance = if (miniPlayerReservesSpace) MiniPlayerCardHeight + MiniPlayerVerticalGap else 0.dp
    val stableBottomPadding = if (animeId == null) {
        with(density) { navHeightPx.toDp() } + 10.dp + navInsetBottom + 16.dp + miniPlayerClearance
    } else {
        navInsetBottom + 16.dp + miniPlayerClearance
    }
    val dockSlidePx = with(density) { 96.dp.toPx() }
    Box(
        Modifier
            .fillMaxSize()
            .background(palette.background)
            .nestedScroll(dockScrollConnection)
            .semantics { testTagsAsResourceId = true },
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .then(if (modalDepth == 0) Modifier.imePadding() else Modifier),
        ) {
            CompositionLocalProvider(
                LocalCatalogBottomPadding provides stableBottomPadding,
                LocalStillModalSuppressDock provides setModalSuppressed,
                content = content,
            )
        }
        // Measured destination anchor positioned directly above AlphaNavigation (or above nav bar on Details).
        // Kept stable across playbackExpanded flips so mini-player transitions never jump mid-flight.
        val navSlotOccupied = animeId == null && !imeVisible && modalDepth == 0
        val miniBottomOffset = if (navSlotOccupied) {
            with(density) { navHeightPx.toDp() } + 10.dp + MiniPlayerVerticalGap
        } else {
            MiniPlayerVerticalGap
        }
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .displayCutoutPadding()
                .padding(horizontal = MiniPlayerHorizontalMargin)
                .padding(bottom = miniBottomOffset)
                .fillMaxWidth()
                .height(MiniPlayerCardHeight)
                .onGloballyPositioned { coords ->
                    miniPlayerController.measuredMiniCardBounds = coords.boundsInRoot()
                    miniPlayerController.measuredMiniHeightPx = coords.size.height
                },
        )
        if (animeId == null && !playbackExpanded) {
            AlphaNavigation(
                selected = tab,
                select = { if (dockShown) select(it) },
                motion = motion,
                onMeasuredHeight = { navHeightPx = it },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .displayCutoutPadding()
                    .padding(horizontal = 12.dp, vertical = 10.dp)
                    .graphicsLayer {
                        alpha = dockAlphaProgress
                        translationY = dockTranslationProgress * dockSlidePx
                    }
                    .then(if (!dockShown) Modifier.clearAndSetSemantics {} else Modifier),
            )
        }
    }
}

internal class VisiblePosters(
    private val token: String,
    private val scope: CoroutineScope,
    private val elapsedMillis: () -> Long = { System.nanoTime() / 1_000_000L },
    private val onError: (CatalogException) -> Unit = {},
) {
    private data class Entry(val url: String?, val retryAt: Long? = null)
    private class Pending(val request: Deferred<Unit>, var readers: Int = 0)

    private data class HeroEntry(val artwork: Artwork?, val retryAt: Long)
    private val heroValues = mutableStateMapOf<UInt, HeroEntry>()
    private val heroPending = mutableMapOf<UInt, Pending>()

    fun hero(id: UInt): Artwork? = heroValues[id]?.artwork

    fun cacheHero(id: UInt, artwork: Artwork) {
        storeHero(id, HeroEntry(artwork, Long.MAX_VALUE))
        artwork.poster?.let { cache(id, it) }
    }

    private fun storeHero(id: UInt, entry: HeroEntry) {
        if (heroValues.size >= 32 && id !in heroValues) {
            heroValues.keys.firstOrNull()?.let(heroValues::remove)
        }
        heroValues[id] = entry
    }

    suspend fun loadHero(anime: AnimeSummary) {
        val id = anime.id
        if (token.isBlank()) return
        val cached = heroValues[id]
        if (cached != null && elapsedMillis() < cached.retryAt) {
            android.util.Log.d("StillArtwork", "hero memory cache hit")
            return
        }
        val job = heroPending.getOrPut(id) {
            Pending(scope.async<Unit>(start = kotlinx.coroutines.CoroutineStart.LAZY) {
                try {
                    val result = withContext(Dispatchers.IO) {
                        uniffi.native_anime_core.loadHeroArtwork(id, token)
                    }
                    ensureActive()
                    if (result.cacheHit) android.util.Log.d("StillArtwork", "hero shared cache hit")
                    val art = result.artwork
                    if (art == null) {
                        storeHero(id, HeroEntry(null, elapsedMillis() + 3_600_000L))
                        android.util.Log.d("StillArtwork", "hero title unmatched")
                    } else {
                        cacheHero(id, art)
                        if (art.backdrop == null) android.util.Log.d("StillArtwork", "hero backdrop missing")
                    }
                } catch (error: CatalogException) {
                    storeHero(id, HeroEntry(null, elapsedMillis() + 30_000L))
                    val reason = if (error is CatalogException.Unauthorized) "authentication failed" else "lookup failed"
                    android.util.Log.d("StillArtwork", "hero $reason")
                    onError(error)
                }
            })
        }
        job.readers++
        try {
            job.request.await()
        } finally {
            job.readers--
            if (job.readers == 0 && heroPending[id] === job) {
                heroPending.remove(id)
                job.request.cancel()
            }
        }
    }

    private val values = mutableStateMapOf<UInt, Entry>()
    private val pending = mutableMapOf<UInt, Pending>()

    fun clear() {
        pending.values.forEach { it.request.cancel() }
        heroPending.values.forEach { it.request.cancel() }
        pending.clear()
        heroPending.clear()
        heroValues.clear()
        values.clear()
    }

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
    EpisodeDisplayResolver.parseEpisodeKey(episodeKey, animeId).episodeNumber

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun HomeScreen(
    home: Discovery?,
    homeExtra: DiscoveryExtra?,
    extraLoading: Boolean,
    loading: Boolean,
    error: Boolean,
    retry: () -> Unit,
    token: String,
    posters: VisiblePosters,
    state: LazyListState,
    predictiveEnabled: Boolean,
    watch: (UInt, String?) -> Unit,
    open: (UInt) -> Unit,
) {
    val context = LocalContext.current
    val palette = LocalStillPalette.current
    val themeConfig = LocalStillThemeConfig.current
    val progressVersion by StillDatabase.progressVersion.collectAsState()
    val watchlistVersion by StillDatabase.watchlistVersion.collectAsState()
    var continueItems by remember { mutableStateOf<List<EpisodeProgress>>(emptyList()) }
    var watchlistItems by remember { mutableStateOf<List<WatchlistEntry>>(emptyList()) }
    var pullRefreshing by remember { mutableStateOf(false) }
    val refreshState = rememberPullToRefreshState()

    LaunchedEffect(pullRefreshing, loading, extraLoading) {
        if (pullRefreshing && !loading && !extraLoading) {
            pullRefreshing = false
        }
    }

    LaunchedEffect(context, progressVersion) {
        continueItems = withContext(Dispatchers.IO) {
            StillDatabase.get(context).continueWatching(12)
        }
    }
    LaunchedEffect(context, watchlistVersion) {
        watchlistItems = withContext(Dispatchers.IO) {
            StillDatabase.get(context).getWatchlist(24)
        }
    }

    // Verified from upstream NuvioMedia/NuvioMobile (HomeRepository.kt:500): HOME_HERO_ITEM_LIMIT = 8.
    val featuredList = remember(home) {
        val pool = home?.trending?.media.orEmpty().ifEmpty { home?.seasonal?.media.orEmpty() }
        pool.distinctBy { it.id }.take(HOME_HERO_FEATURED_LIMIT)
    }
    val knownSeries = remember(home, homeExtra, watchlistItems) {
        val map = HashMap<Long, SeriesArtCache.Entry>()
        watchlistItems.forEach { wl ->
            map[wl.animeId] = SeriesArtCache.Entry(
                title = wl.title,
                format = wl.format,
                bannerUrl = null,
                coverUrl = wl.coverUrl,
            )
        }
        sequenceOf(
            home?.trending?.media.orEmpty(),
            home?.seasonal?.media.orEmpty(),
            homeExtra?.recentlyReleased?.media.orEmpty(),
            homeExtra?.popular?.media.orEmpty(),
            homeExtra?.upcoming?.media.orEmpty(),
            homeExtra?.topRated?.media.orEmpty(),
            homeExtra?.movies?.media.orEmpty(),
        ).flatten().forEach { summary ->
            map[summary.id.toLong()] = SeriesArtCache.Entry(
                title = summary.title.display(),
                format = summary.format,
                bannerUrl = summary.bannerImage?.takeIf { it.startsWith("https://") },
                coverUrl = summary.coverImage?.best(),
            )
        }
        map
    }
    val trendingList = remember(home) {
        home?.trending?.media.orEmpty().distinctBy { it.id }
    }
    val trendingIds = remember(trendingList) {
        trendingList.mapTo(HashSet()) { it.id }
    }
    val seasonalList = remember(home) {
        home?.seasonal?.media.orEmpty().distinctBy { it.id }
    }
    val recentList = remember(homeExtra) {
        homeExtra?.recentlyReleased?.media.orEmpty().distinctBy { it.id }
    }
    val popularList = remember(homeExtra, trendingIds) {
        homeExtra?.popular?.media.orEmpty().distinctBy { it.id }.filterNot { it.id in trendingIds }
    }
    val upcomingList = remember(homeExtra) {
        homeExtra?.upcoming?.media.orEmpty().distinctBy { it.id }
    }
    val topRatedList = remember(homeExtra) {
        homeExtra?.topRated?.media.orEmpty().distinctBy { it.id }
    }
    val moviesList = remember(homeExtra) {
        homeExtra?.movies?.media.orEmpty().distinctBy { it.id }
    }

    val isRefreshing = pullRefreshing && (loading || extraLoading)
    HintDuringScroll(state)
    PullToRefreshBox(
        isRefreshing = isRefreshing,
        onRefresh = {
            if (!loading && !extraLoading) {
                pullRefreshing = true
                retry()
            }
        },
        state = refreshState,
        modifier = Modifier.fillMaxSize().background(palette.background),
        indicator = {
            PullToRefreshDefaults.LoadingIndicator(
                state = refreshState,
                isRefreshing = isRefreshing,
                color = palette.accent,
                containerColor = palette.surfaceHigh,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .zIndex(3f)
                    .statusBarsPadding()
                    .displayCutoutPadding()
                    .padding(top = 6.dp),
            )
        },
    ) {
        LazyColumn(
            state = state,
            contentPadding = PaddingValues(bottom = LocalCatalogBottomPadding.current),
            verticalArrangement = Arrangement.spacedBy(22.dp),
        ) {
            item("hero", contentType = "hero") {
                HomeHeroShowcase(
                    featuredList = featuredList,
                    token = token,
                    posters = posters,
                    progressVersion = progressVersion,
                    predictiveEnabled = predictiveEnabled,
                    resumeTitleId = continueItems.firstOrNull()?.animeId,
                    watch = watch,
                    open = open,
                )
            }
            if (continueItems.isNotEmpty()) {
                item("continue-watching", contentType = "continue-shelf") {
                    ContinueWatchingShelf(
                        items = continueItems,
                        posters = posters,
                        knownSeries = knownSeries,
                        onResume = { entry ->
                            val id = entry.animeId ?: return@ContinueWatchingShelf
                            watch(id.toUInt(), entry.episodeKey)
                        },
                        onDetails = { entry ->
                            entry.animeId?.let { open(it.toUInt()) }
                        },
                    )
                }
            }
            if (home == null) {
                if (error) {
                    item("error", contentType = "status") { Loading(error = true, retry = retry) }
                } else {
                    item("skeleton-trending", contentType = "skeleton") { ShelfSkeleton("Trending Now") }
                    item("skeleton-seasonal", contentType = "skeleton") { ShelfSkeleton("This Season") }
                }
            } else {
                item("trending", contentType = "shelf") {
                    Shelf("Trending Now", trendingList, posters, open)
                }
                item("seasonal", contentType = "shelf") {
                    Shelf("This Season", seasonalList, posters, open)
                }
                if (homeExtra == null && extraLoading) {
                    item("skeleton-recent", contentType = "skeleton") { ShelfSkeleton("Recently Released") }
                    item("skeleton-popular", contentType = "skeleton") { ShelfSkeleton("Popular Anime") }
                } else if (homeExtra != null) {
                    if (recentList.isNotEmpty()) {
                        item("recently-released", contentType = "shelf") {
                            Shelf("Recently Released", recentList, posters, open)
                        }
                    }
                    if (popularList.isNotEmpty()) {
                        item("popular", contentType = "shelf") {
                            Shelf("Popular Anime", popularList, posters, open)
                        }
                    }
                    if (upcomingList.isNotEmpty()) {
                        item("upcoming", contentType = "shelf") {
                            Shelf("Upcoming Anime", upcomingList, posters, open)
                        }
                    }
                    if (topRatedList.isNotEmpty()) {
                        item("top-rated", contentType = "shelf") {
                            Shelf("Top Rated", topRatedList, posters, open)
                        }
                    }
                    if (moviesList.isNotEmpty()) {
                        item("movies", contentType = "shelf") {
                            Shelf("Anime Movies", moviesList, posters, open)
                        }
                    }
                }
            }
            if (watchlistItems.isNotEmpty()) {
                item("watchlist", contentType = "watchlist-shelf") {
                    WatchlistShelf(
                        entries = watchlistItems,
                        posters = posters,
                        open = open,
                    )
                }
            }
        }
    }
}

@Composable
private fun HomeHeroShowcase(
    featuredList: List<AnimeSummary>,
    token: String,
    posters: VisiblePosters,
    progressVersion: Long,
    resumeTitleId: Long?,
    predictiveEnabled: Boolean,
    watch: (UInt, String?) -> Unit,
    open: (UInt) -> Unit,
) {
    val context = LocalContext.current
    val palette = LocalStillPalette.current
    val haptics = LocalHapticFeedback.current
    val hapticsEnabled = LocalStillHapticsEnabled.current
    val effectiveMotion = LocalStillMotionEnabled.current
    val screen = LocalConfiguration.current
    val isLandscape = screen.screenWidthDp > screen.screenHeightDp
    val heroHeight = if (isLandscape) {
        (screen.screenHeightDp * 0.72f).dp.coerceIn(260.dp, 360.dp)
    } else {
        val maxPortraitHeight = if (screen.smallestScreenWidthDp >= 600) 520.dp else 550.dp
        (screen.screenHeightDp * 0.65f).dp.coerceIn(420.dp, maxPortraitHeight)
            .coerceAtMost(screen.screenHeightDp.dp)
    }

    var activeIndex by rememberSaveable(featuredList.size) { mutableIntStateOf(0) }

    if (featuredList.isEmpty()) {
        Column(Modifier.fillMaxWidth()) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(heroHeight)
                    .background(
                        Brush.verticalGradient(
                            0f to palette.surfaceHigh,
                            0.7f to palette.surface,
                            1f to palette.background,
                        ),
                    ),
            ) {
                HomeBrandHeader(
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .displayCutoutPadding()
                        .padding(start = 20.dp, end = 20.dp, top = if (isLandscape) 12.dp else 18.dp)
                        .align(Alignment.TopStart)
                        .zIndex(2f),
                )
            }
        }
        return
    }

    val safeIndex = activeIndex.coerceIn(0, featuredList.lastIndex)
    val activeFeatured = featuredList[safeIndex]
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle, activeFeatured.id, resumeTitleId, featuredList, predictiveEnabled) {
        if (!predictiveEnabled) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
            delay(550)
            val adjacent = featuredList.getOrNull(safeIndex + 1) ?: featuredList.getOrNull(safeIndex - 1)
            val ids = listOfNotNull(
                resumeTitleId?.takeIf { it in 1L..UInt.MAX_VALUE.toLong() }?.toUInt(),
                activeFeatured.id,
                adjacent?.id,
            ).distinct()
            for (id in ids) {
                if (!withContext(Dispatchers.IO) { allowsSpeculativeProviderNetwork(context) }) break
                if (ProviderCatalog.cachedAvailability(id) != null ||
                    ProviderCatalog.cachedEpisodeCatalog(context, id, foreground = false) != null
                ) continue
                val summary = featuredList.firstOrNull { it.id == id }
                val identity = summary?.episodeIdentity() ?: catalogCall { loadAnime(id) } ?: continue
                try {
                    ProviderCatalog.loadAnimeAvailability(
                        context, identity, traceId = StartupLatency.begin().id.toULong(), speculative = true,
                    )
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // A later title open can retry through foreground discovery.
                }
            }
        }
    }
    var activeResume by remember(activeFeatured.id) { mutableStateOf<EpisodeProgress?>(null) }

    LaunchedEffect(activeFeatured.id, progressVersion) {
        activeResume = withContext(Dispatchers.IO) {
            StillDatabase.get(context).latestEpisodeForAnime(activeFeatured.id.toLong())
        }
    }

    LaunchedEffect(activeFeatured.id, posters) {
        if (token.isBlank()) return@LaunchedEffect
        posters.loadHero(activeFeatured)
        // Limit speculative lookups to the immediately adjacent slides.
        if (featuredList.size > 1) {
            listOf(
                featuredList[(safeIndex + 1) % featuredList.size],
                featuredList[(safeIndex + featuredList.size - 1) % featuredList.size],
            ).distinctBy { it.id }.forEach { posters.loadHero(it) }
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
        modifier = Modifier
            .fillMaxWidth()
            .height(heroHeight)
            .clipToBounds(),
    ) {
        val heroEffectsSpec = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
        val pagerState = rememberPagerState(initialPage = safeIndex) { featuredList.size }
        LaunchedEffect(pagerState.currentPage) {
            if (pagerState.currentPage != safeIndex) {
                activeIndex = pagerState.currentPage
            }
        }
        LaunchedEffect(safeIndex) {
            if (pagerState.currentPage != safeIndex && safeIndex in featuredList.indices) {
                pagerState.animateScrollToPage(safeIndex)
            }
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight()
                .align(Alignment.TopCenter),
        ) {
            HorizontalPager(
                state = pagerState,
                pageSpacing = 0.dp,
                contentPadding = PaddingValues(0.dp),
                modifier = Modifier.fillMaxSize(),
            ) { page ->
                val item = featuredList[page]
                val artwork = posters.hero(item.id).takeIf { token.isNotBlank() }
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .clipToBounds()
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            role = Role.Button,
                            onClick = { open(item.id) },
                        )
                        .graphicsLayer {
                            if (effectiveMotion) {
                                val pageOffset = ((pagerState.currentPage - page) + pagerState.currentPageOffsetFraction)
                                    .coerceIn(-1f, 1f)
                                translationX = -pageOffset * size.width * 0.14f
                                val s = 1f + abs(pageOffset) * 0.04f
                                scaleX = s
                                scaleY = s
                            }
                        },
                ) {
                    HomeHeroArtwork(
                        candidates = heroArtworkCandidates(
                            artwork?.backdrop, item.bannerImage, artwork?.poster, item.coverImage?.best(),
                        ),
                        repository = posters,
                    )
                }
            }

            // Deep bottom gradient scrim merging seamlessly into StillColors.background.
            Box(
                Modifier
                    .matchParentSize()
                    .background(
                        Brush.verticalGradient(
                            0f to Color.Transparent,
                            0.38f to Color.Transparent,
                            0.58f to palette.background.copy(alpha = 0.28f),
                            0.74f to palette.background.copy(alpha = 0.68f),
                            0.88f to palette.background.copy(alpha = 0.92f),
                            1f to palette.background,
                        ),
                    ),
            )
        }

        // Stationary brand bar aligned cleanly to StillSpacing.screenHorizontal inside statusBarsPadding.
        HomeBrandHeader(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .displayCutoutPadding()
                .padding(
                    start = StillSpacing.screenHorizontal,
                    end = StillSpacing.screenHorizontal,
                    top = if (isLandscape) 10.dp else 14.dp,
                )
                .align(Alignment.TopStart)
                .zIndex(2f),
        )

        // Anchor title, metadata, actions, and pagination dots cleanly to StillSpacing.screenHorizontal.
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.BottomStart)
                .padding(start = StillSpacing.screenHorizontal, end = StillSpacing.screenHorizontal, bottom = 14.dp),
            horizontalAlignment = Alignment.Start,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            AnimatedContent(
                targetState = activeFeatured,
                transitionSpec = {
                    if (effectiveMotion) {
                        fadeIn(heroEffectsSpec) togetherWith fadeOut(heroEffectsSpec)
                    } else {
                        EnterTransition.None togetherWith ExitTransition.None
                    }
                },
                label = "Hero title and metadata",
            ) { featured ->
                val metadata = heroMetadata(
                    score = featured.averageScore?.toInt(),
                    year = featured.seasonYear?.toInt(),
                    episodeCount = featured.episodes?.toInt(),
                    genres = featured.genres,
                )
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.Start,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    val heroArt = posters.hero(featured.id)
                    val excludedHeroUrls = remember(heroArt, featured.bannerImage, featured.coverImage) {
                        listOfNotNull(
                            heroArt?.backdrop,
                            heroArt?.poster,
                            featured.bannerImage,
                            featured.coverImage?.extraLarge,
                            featured.coverImage?.large,
                            featured.coverImage?.medium,
                        )
                    }
                    HeroTitle(
                        title = featured.title.display(),
                        animeId = featured.id.toLong(),
                        logoModifier = Modifier.fillMaxWidth(.72f).height(62.dp),
                        contentAlignment = Alignment.CenterStart,
                        excludedSeriesUrls = excludedHeroUrls,
                    ) { title ->
                        val responsiveHeroSize = (screen.screenWidthDp * 0.095f).coerceIn(32f, 52f)
                        val heroFontSize = if (isLandscape) (screen.screenWidthDp * 0.05f).coerceIn(32f, 44f) else responsiveHeroSize
                        BasicText(
                            text = title,
                            style = TextStyle(
                                color = palette.ink,
                                fontSize = heroFontSize.sp,
                                fontFamily = StillTitleFont,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = (-heroFontSize * 0.05f).sp,
                                lineHeight = (heroFontSize * 1.02f).sp,
                            ),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    StillAnimeMetadataBadgeGroup(
                        averageScore = featured.averageScore?.toInt(),
                        format = featured.format,
                        year = featured.seasonYear?.toInt(),
                        episodes = featured.episodes?.toInt(),
                        status = featured.status,
                    )
                }
            }

            val canWatch = activeFeatured.status?.equals("NOT_YET_RELEASED", ignoreCase = true) != true
            val inlinePager = featuredList.size > 1 && screen.screenWidthDp >= 340
            val pagerRow: @Composable () -> Unit = {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    repeat(featuredList.size) { index ->
                        val active = safeIndex == index
                        val dotWidth by animateDpAsState(
                            targetValue = if (active) 16.dp else 6.dp,
                            animationSpec = if (effectiveMotion) StillMotion.paginationDp else tween(0),
                            label = "Hero indicator width",
                        )
                        val slotWidth = if (active) 24.dp else 17.dp
                        Box(
                            Modifier
                                .width(slotWidth)
                                .height(48.dp)
                                .semantics {
                                    contentDescription = "Featured title ${index + 1}"
                                    selected = active
                                }
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                    role = Role.Tab,
                                ) {
                                    if (safeIndex != index) {
                                        if (hapticsEnabled) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        activeIndex = index
                                    }
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Box(
                                Modifier
                                    .size(dotWidth, 6.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (active) palette.accent else palette.subtle.copy(alpha = 0.55f)),
                            )
                        }
                    }
                }
            }
            val actionButtons: @Composable () -> Unit = {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (canWatch) {
                        StillSplitButton(
                            text = activeWatchLabel,
                            glyph = AlphaIcon.Play,
                            primary = true,
                            solo = false,
                            onClick = { watch(activeFeatured.id, activeResume?.episodeKey) },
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
            }

            if (inlinePager) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    actionButtons()
                    pagerRow()
                }
            } else {
                actionButtons()
                if (featuredList.size > 1) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        pagerRow()
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
private fun Modifier.stillSharedPoster(animeId: Long): Modifier {
    val sharedScope = LocalSharedTransitionScope.current
    val navScope = LocalNavAnimatedContentScope.current
    if (sharedScope == null || navScope == null) return this
    return with(sharedScope) {
        this@stillSharedPoster.sharedElement(
            sharedContentState = rememberSharedContentState(key = "poster:$animeId"),
            animatedVisibilityScope = navScope,
        )
    }
}

@Composable
private fun HomeBrandHeader(
    modifier: Modifier = Modifier,
) {
    val palette = LocalStillPalette.current
    Row(
        modifier = modifier
            .heightIn(min = 48.dp)
            .semantics { contentDescription = "STILL" },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        StillIcon(AlphaIcon.Brand, palette.accent, Modifier.size(24.dp))
        BasicText(
            text = "still.",
            style = TextStyle(
                color = Color(0xFFF2F4F1),
                fontSize = 29.sp,
                fontFamily = StillTitleFont,
                fontWeight = FontWeight.ExtraBold,
                letterSpacing = (-2.3).sp,
                shadow = Shadow(
                    color = Color.Black.copy(alpha = 0.45f),
                    blurRadius = 8f,
                ),
            ),
        )
    }
}

@Composable
private fun ContinueWatchingShelf(
    items: List<EpisodeProgress>,
    posters: VisiblePosters,
    knownSeries: Map<Long, SeriesArtCache.Entry> = emptyMap(),
    onResume: (EpisodeProgress) -> Unit,
    onDetails: (EpisodeProgress) -> Unit,
) {
    val palette = LocalStillPalette.current
    val context = LocalContext.current
    Column(verticalArrangement = Arrangement.spacedBy(13.dp)) {
        StillSectionHeader("Continue watching", Modifier.padding(horizontal = 16.dp))
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = PaddingValues(horizontal = 16.dp),
        ) {
            items(
                items,
                key = { it.animeId?.let { id -> "cw-$id-${it.episodeKey}" } ?: it.episodeKey },
                contentType = { "continue" },
            ) { entry ->
                val animeId = entry.animeId
                val parsed = remember(entry.episodeKey, animeId) {
                    EpisodeDisplayResolver.parseEpisodeKey(entry.episodeKey, animeId)
                }
                val progress = remember(entry.positionMs, entry.durationMs) {
                    if (entry.durationMs > 0L) {
                        (entry.positionMs.toFloat() / entry.durationMs.toFloat()).coerceIn(0f, 1f)
                    } else {
                        0f
                    }
                }

                // Seed immediately from in-memory caches so Home never waits on network calls.
                val initialSeries = remember(animeId, knownSeries) {
                    animeId?.let { knownSeries[it] ?: SeriesArtCache.get(it) }
                }
                var artEntry by remember(animeId, entry.episodeKey) { mutableStateOf(initialSeries) }
                var aniZipMapping by remember(animeId, entry.episodeKey) {
                    mutableStateOf(animeId?.let(AniZipClient::getMemoryCached))
                }
                var providerEpisode by remember(animeId, entry.episodeKey) {
                    mutableStateOf<ProviderEpisodeItem?>(null)
                }

                LaunchedEffect(animeId, entry.episodeKey) {
                    val id = animeId ?: return@LaunchedEffect
                    // 1) Publish local SQLite caches immediately for instant offline Continue Watching rendering.
                    val cachedSeries = knownSeries[id] ?: SeriesArtCache.get(id)
                    if (cachedSeries != null) artEntry = cachedSeries

                    val cachedZip = AniZipClient.readCachedMapping(context, id, allowStale = true)
                    if (cachedZip != null) aniZipMapping = cachedZip

                    val cachedCatalog = ProviderCatalog.cachedEpisodeCatalog(
                        context = context,
                        animeId = id.toUInt(),
                        foreground = false,
                        allowStale = true,
                    )
                    if (cachedCatalog != null) {
                        val matchedProviderEp = cachedCatalog.episodes.firstOrNull { it.key == entry.episodeKey }
                            ?: if (!parsed.isSpecial && parsed.episodeNumber != null) {
                                cachedCatalog.episodes.filter { it.number == parsed.episodeNumber }.singleOrNull()
                            } else null
                        if (matchedProviderEp != null) providerEpisode = matchedProviderEp
                    }

                    // 2) Refresh series metadata if missing title/format/backdrop (never blocks Home frame).
                    if (artEntry == null || artEntry?.title.isNullOrBlank() || (artEntry?.bannerUrl == null && artEntry?.coverUrl == null)) {
                        val details = catalogCall { loadAnime(id.toUInt()) }
                        if (details != null) {
                            val loaded = SeriesArtCache.Entry(
                                title = details.title.display(),
                                format = details.format,
                                bannerUrl = details.bannerImage?.takeIf { it.startsWith("https://") },
                                coverUrl = details.coverImage?.best(),
                            )
                            SeriesArtCache.put(id, loaded)
                            artEntry = loaded
                        }
                    }

                    // 3) Single-flight AniZip enrichment (24h WAL cache, stale fallback offline).
                    val refreshedZip = AniZipClient.fetchMapping(context, id)
                    if (refreshedZip != null) aniZipMapping = refreshedZip
                }

                val aniZipMeta = remember(aniZipMapping, parsed) {
                    EpisodeDisplayResolver.findAniZipMeta(aniZipMapping, parsed)
                }
                val isMovie = artEntry?.format?.equals("MOVIE", ignoreCase = true) == true
                val tmdbHero = animeId?.takeIf { it in 1L..UInt.MAX_VALUE.toLong() }?.let { posters.hero(it.toUInt()) }
                val tmdbEpisodeStill = if (!parsed.isSpecial && parsed.episodeNumber != null) {
                    tmdbHero?.episodes?.firstOrNull { it.number.toInt() == parsed.episodeNumber }?.url
                } else {
                    null
                }
                val resolvedArt = remember(aniZipMeta?.image, providerEpisode?.thumbnailUrl, tmdbEpisodeStill, artEntry, tmdbHero) {
                    EpisodeDisplayResolver.resolveEpisodeArtwork(
                        aniZipImageUrl = aniZipMeta?.image,
                        providerEpisodeThumbUrl = providerEpisode?.thumbnailUrl,
                        tmdbEpisodeStillUrl = tmdbEpisodeStill,
                        backdropUrl = tmdbHero?.backdrop ?: artEntry?.bannerUrl,
                        posterUrl = artEntry?.coverUrl ?: tmdbHero?.poster,
                    )
                }
                val labels = remember(entry.title, parsed, artEntry?.title, aniZipMeta, providerEpisode?.title, entry.positionMs, entry.durationMs, isMovie) {
                    EpisodeDisplayResolver.resolveContinueWatchingLabels(
                        savedTitle = entry.title,
                        parsed = parsed,
                        animeTitle = artEntry?.title,
                        aniZipMeta = aniZipMeta,
                        providerEpisodeTitle = providerEpisode?.title,
                        positionMs = entry.positionMs,
                        durationMs = entry.durationMs,
                        isMovie = isMovie,
                    )
                }

                val cardWidth = 248.dp
                val interaction = remember { MutableInteractionSource() }
                Column(
                    Modifier
                        .animateItem()
                        .width(cardWidth)
                        .clickable(
                            enabled = animeId != null,
                            interactionSource = interaction,
                            indication = null,
                            role = Role.Button,
                        ) { onResume(entry) },
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .aspectRatio(16f / 9f)
                            .pressMorph(interactionSource = interaction, restingCorner = 22.dp, pressedScale = 0.975f)
                            .clip(RoundedCornerShape(22.dp))
                            .background(lerp(palette.surfaceHigh, palette.accent, 0.08f)),
                    ) {
                        val artUrl = resolvedArt.url
                        if (artUrl != null) {
                            val fillCrop = resolvedArt.isEpisodeSpecific || resolvedArt.isLandscapeFallback
                            key(entry.episodeKey, artUrl) {
                                AsyncImage(
                                    model = ImageRequest.Builder(context)
                                        .data(artUrl)
                                        .memoryCacheKey(artUrl)
                                        .diskCacheKey(artUrl)
                                        .crossfade(160)
                                        .build(),
                                    contentDescription = null,
                                    contentScale = if (fillCrop) ContentScale.Crop else ContentScale.Fit,
                                    alignment = if (fillCrop) Alignment.Center else Alignment.Center,
                                    modifier = if (fillCrop) {
                                        Modifier.matchParentSize()
                                    } else {
                                        Modifier.matchParentSize().padding(vertical = 8.dp, horizontal = 12.dp)
                                    },
                                )
                            }
                        } else {
                            TonalPlateMonogram(labels.secondaryTitle.ifBlank { labels.primaryTitle }, Modifier.matchParentSize())
                        }
                        Box(
                            Modifier
                                .matchParentSize()
                                .background(
                                    Brush.verticalGradient(
                                        0f to Color.Transparent,
                                        0.45f to Color.Transparent,
                                        1f to Color(0xC2060C10),
                                    ),
                                ),
                        )
                        if (labels.badgeLabel != null) {
                            Box(
                                Modifier
                                    .align(Alignment.TopStart)
                                    .padding(start = 10.dp, top = 10.dp)
                                    .clip(RoundedCornerShape(20.dp))
                                    .background(Color(0xC410191D))
                                    .padding(horizontal = 9.dp, vertical = 4.dp),
                            ) {
                                BasicText(
                                    text = labels.badgeLabel,
                                    style = TextStyle(
                                        color = Color(0xFFEFF4EE),
                                        fontFamily = StillTitleFont,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold,
                                        fontFeatureSettings = "tnum",
                                    ),
                                )
                            }
                        }
                        Box(
                            Modifier
                                .align(Alignment.BottomStart)
                                .padding(start = 12.dp, bottom = 22.dp)
                                .size(38.dp)
                                .clip(CircleShape)
                                .background(if (palette.isDark) Color(0xFFE4F1E8) else palette.accent),
                            contentAlignment = Alignment.Center,
                        ) {
                            StillIcon(
                                AlphaIcon.Play,
                                if (palette.isDark) Color(0xFF132E29) else palette.onAccent,
                                Modifier.size(18.dp),
                            )
                        }
                        if (progress > 0f) {
                            Box(
                                Modifier
                                    .align(Alignment.BottomCenter)
                                    .fillMaxWidth()
                                    .padding(start = 12.dp, end = 12.dp, bottom = 10.dp)
                                    .height(5.dp)
                                    .clip(CircleShape)
                                    .background(Color.White.copy(alpha = 0.24f)),
                            ) {
                                Box(
                                    Modifier
                                        .fillMaxWidth(progress)
                                        .height(5.dp)
                                        .clip(CircleShape)
                                        .background(palette.accent),
                                )
                            }
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            BasicText(
                                text = labels.primaryTitle,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = TextStyle(
                                    color = palette.ink,
                                    fontFamily = StillTitleFont,
                                    fontSize = 14.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = (-0.3).sp,
                                ),
                            )
                            BasicText(
                                text = labels.secondaryTitle,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = TextStyle(
                                    color = palette.ink.copy(alpha = 0.78f),
                                    fontFamily = StillTitleFont,
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                ),
                            )
                            BasicText(
                                text = labels.supportingMeta,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = TextStyle(
                                    color = palette.muted,
                                    fontFamily = StillTitleFont,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Medium,
                                    fontFeatureSettings = "tnum",
                                ),
                            )
                        }
                        if (animeId != null) {
                            Box(
                                Modifier
                                    .size(48.dp)
                                    .clip(CircleShape)
                                    .clickable(role = Role.Button) { onDetails(entry) }
                                    .semantics { contentDescription = "Details for ${labels.secondaryTitle}" },
                                contentAlignment = Alignment.Center,
                            ) {
                                StillIcon(AlphaIcon.Info, palette.muted, Modifier.size(18.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TonalPlateMonogram(title: String, modifier: Modifier = Modifier) {
    val palette = LocalStillPalette.current
    val initials = remember(title) {
        title.trim()
            .split(Regex("\\s+"))
            .filter { it.isNotBlank() }
            .take(2)
            .mapNotNull { it.firstOrNull()?.uppercaseChar() }
            .joinToString("")
            .ifEmpty { "S" }
    }
    Box(
        modifier.background(
            Brush.linearGradient(
                0f to lerp(palette.surfaceHigh, palette.accent, 0.14f),
                1f to lerp(palette.surface, palette.tertiary, 0.08f),
            ),
        ),
        contentAlignment = Alignment.Center,
    ) {
        BasicText(
            text = initials,
            style = TextStyle(
                fontFamily = StillTitleFont,
                color = palette.ink.copy(alpha = 0.28f),
                fontSize = 34.sp,
                fontWeight = FontWeight.ExtraBold,
                letterSpacing = (-1.2).sp,
            ),
        )
    }
}

@Composable
private fun WatchlistShelf(
    entries: List<WatchlistEntry>,
    posters: VisiblePosters,
    open: (UInt) -> Unit,
) {
    val palette = LocalStillPalette.current
    Column(verticalArrangement = Arrangement.spacedBy(13.dp)) {
        StillSectionHeader("Watchlist", Modifier.padding(horizontal = 16.dp))
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(11.dp),
            contentPadding = PaddingValues(horizontal = 16.dp),
        ) {
            items(entries, key = { "wl-${it.animeId}" }, contentType = { "watchlist-poster" }) { item ->
                val interaction = remember { MutableInteractionSource() }
                Column(
                    Modifier
                        .animateItem()
                        .width(116.dp)
                        .pressMorph(interactionSource = interaction, restingCorner = 12.dp, pressedScale = 0.96f)
                        .clickable(
                            interactionSource = interaction,
                            indication = null,
                            role = Role.Button,
                        ) { open(item.animeId.toUInt()) },
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Poster(
                        url = item.coverUrl,
                        modifier = Modifier
                            .stillSharedPoster(item.animeId)
                            .fillMaxWidth()
                            .height(164.dp),
                    )
                    BasicText(
                        text = item.title,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = TextStyle(
                            color = palette.ink,
                            fontFamily = StillTitleFont,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = (-0.3).sp,
                        ),
                    )
                    val meta = remember(item.year, item.format) {
                        listOfNotNull(
                            item.year?.toString(),
                            item.format?.replace('_', ' '),
                        ).joinToString(" · ")
                    }
                    if (meta.isNotEmpty()) Label(meta, size = 12, muted = true, maxLines = 1)
                }
            }
        }
    }
}

private val discoveryRailWidths = listOf(260.dp, 180.dp, 238.dp)

@Composable
private fun Shelf(
    name: String,
    entries: List<AnimeSummary>,
    posters: VisiblePosters,
    open: (UInt) -> Unit,
) {
    val palette = LocalStillPalette.current
    val themeConfig = LocalStillThemeConfig.current
    val portraitMode = themeConfig.posterLayout == PosterLayoutMode.Portrait
    val unique = remember(entries) { entries.distinctBy { it.id } }
    val list = rememberLazyListState()
    HintDuringScroll(list)
    val context = LocalContext.current
    val density = LocalDensity.current
    val portraitWidth = 116.dp
    val portraitHeight = 164.dp
    val landscapeHeight = 133.dp
    val cardHeight = if (portraitMode) portraitHeight else landscapeHeight
    val cardHeightPx = with(density) { cardHeight.roundToPx() }
    val cardWidthsPx = remember(density, portraitMode) {
        if (portraitMode) {
            listOf(with(density) { portraitWidth.roundToPx() })
        } else {
            discoveryRailWidths.map { with(density) { it.roundToPx() } }
        }
    }
    LaunchedEffect(list, unique, posters, cardWidthsPx, cardHeightPx, portraitMode) {
        snapshotFlow { list.layoutInfo.visibleItemsInfo.lastOrNull()?.index }
            .collectLatest { last ->
                if (last == null) return@collectLatest
                val loader = SingletonImageLoader.get(context)
                for (offset in 1..2) {
                    val idx = last + offset
                    val next = unique.getOrNull(idx) ?: continue
                    val targetWidthPx = cardWidthsPx[idx % cardWidthsPx.size]
                    val banner = next.bannerImage?.takeIf { it.startsWith("https://") }
                    val base = if (portraitMode) {
                        next.coverImage?.forWidth(targetWidthPx)
                    } else {
                        banner ?: next.coverImage?.forWidth(targetWidthPx)
                    }
                    if (base != null) {
                        loader.enqueue(
                            ImageRequest.Builder(context)
                                .data(base)
                                .size(targetWidthPx, cardHeightPx)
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
                                    .size(targetWidthPx, cardHeightPx)
                                    .memoryCacheKey(url)
                                    .diskCacheKey(url)
                                    .build(),
                            )
                        }
                    }
                }
            }
    }
    Column(verticalArrangement = Arrangement.spacedBy(13.dp)) {
        StillSectionHeader(name, Modifier.padding(horizontal = 16.dp))
        if (entries.isEmpty()) Label("No titles available", Modifier.padding(horizontal = 16.dp), muted = true)
        LazyRow(
            state = list,
            horizontalArrangement = Arrangement.spacedBy(11.dp),
            contentPadding = PaddingValues(horizontal = 16.dp),
        ) {
            itemsIndexed(
                unique,
                key = { _, anime -> anime.id.toLong() },
                contentType = { _, _ -> if (portraitMode) "discovery-portrait" else "discovery-landscape" },
            ) { index, anime ->
                val cardWidth = if (portraitMode) portraitWidth else discoveryRailWidths[index % discoveryRailWidths.size]
                val cardWidthPx = cardWidthsPx[index % cardWidthsPx.size]
                val bannerUrl = anime.bannerImage?.takeIf { it.startsWith("https://") }
                val coverUrl = anime.coverImage?.forWidth(cardWidthPx)
                val interaction = remember { MutableInteractionSource() }
                val restingRadius = if (portraitMode) 20.dp else 24.dp
                Column(
                    Modifier
                        .animateItem()
                        .width(cardWidth)
                        .clickable(
                            interactionSource = interaction,
                            indication = null,
                            role = Role.Button,
                        ) { open(anime.id) },
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Box(
                        Modifier
                            .stillSharedPoster(anime.id.toLong())
                            .fillMaxWidth()
                            .height(cardHeight)
                            .pressMorph(interactionSource = interaction, restingCorner = restingRadius, pressedScale = 0.96f)
                            .clip(RoundedCornerShape(restingRadius))
                            .background(lerp(palette.surfaceHigh, palette.accent, 0.08f)),
                    ) {
                        if (portraitMode) {
                            val portraitArt = coverUrl ?: bannerUrl
                            if (portraitArt != null) {
                                val req = remember(context, portraitArt, cardWidthPx, cardHeightPx) {
                                    ImageRequest.Builder(context)
                                        .data(portraitArt)
                                        .size(cardWidthPx, cardHeightPx)
                                        .memoryCacheKey(portraitArt)
                                        .diskCacheKey(portraitArt)
                                        .build()
                                }
                                AsyncImage(
                                    model = req,
                                    contentDescription = null,
                                    contentScale = ContentScale.Crop,
                                    alignment = Alignment.TopCenter,
                                    modifier = Modifier.matchParentSize(),
                                )
                            } else {
                                TonalPlateMonogram(anime.title.display(), Modifier.matchParentSize())
                            }
                        } else if (bannerUrl != null) {
                            val req = remember(context, bannerUrl, cardWidthPx, cardHeightPx) {
                                ImageRequest.Builder(context)
                                    .data(bannerUrl)
                                    .size(cardWidthPx, cardHeightPx)
                                    .memoryCacheKey(bannerUrl)
                                    .diskCacheKey(bannerUrl)
                                    .build()
                            }
                            AsyncImage(
                                model = req,
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                alignment = Alignment.Center,
                                modifier = Modifier.matchParentSize(),
                            )
                        } else if (coverUrl != null) {
                            val req = remember(context, coverUrl, cardWidthPx, cardHeightPx) {
                                ImageRequest.Builder(context)
                                    .data(coverUrl)
                                    .size(cardWidthPx, cardHeightPx)
                                    .memoryCacheKey(coverUrl)
                                    .diskCacheKey(coverUrl)
                                    .build()
                            }
                            // Flat tonal plate with subtle gradient + uncropped official cover (no darkened duplicate poster).
                            Box(
                                Modifier
                                    .matchParentSize()
                                    .background(
                                        Brush.linearGradient(
                                            0f to lerp(palette.surfaceHigh, palette.accent, 0.10f),
                                            1f to lerp(palette.surface, palette.tertiary, 0.06f),
                                        ),
                                    ),
                            )
                            AsyncImage(
                                model = req,
                                contentDescription = null,
                                contentScale = ContentScale.Fit,
                                alignment = Alignment.Center,
                                modifier = Modifier.matchParentSize().padding(vertical = 8.dp, horizontal = 10.dp),
                            )
                        } else {
                            TonalPlateMonogram(anime.title.display(), Modifier.matchParentSize())
                        }
                        Box(
                            Modifier
                                .matchParentSize()
                                .background(
                                    Brush.verticalGradient(
                                        0f to Color.Transparent,
                                        0.55f to Color.Transparent,
                                        1f to Color(0x99060C10),
                                    ),
                                ),
                        )
                        val badgePrefs = LocalStillThemeConfig.current.badgePrefs
                        if (badgePrefs.showEpisodeCounts) {
                            StillEpisodeBadge(
                                episodeCount = anime.episodes?.toInt(),
                                compact = true,
                                overArtwork = true,
                                modifier = Modifier
                                    .align(Alignment.TopStart)
                                    .padding(start = 8.dp, top = 8.dp),
                            )
                        }
                        if (badgePrefs.showRatings) {
                            StillRatingBadge(
                                averageScore = anime.averageScore?.toInt(),
                                compact = true,
                                overArtwork = true,
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .padding(end = 8.dp, top = 8.dp),
                            )
                        }
                    }
                    BasicText(
                        text = anime.title.display(),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 6.dp),
                        style = TextStyle(
                            color = palette.ink,
                            fontFamily = StillTitleFont,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = (-0.675).sp,
                        ),
                    )
                    val meta = remember(anime.seasonYear, anime.genres) {
                        listOfNotNull(
                            anime.seasonYear?.toString(),
                            anime.genres.firstOrNull()?.takeIf(String::isNotBlank),
                        ).joinToString(" · ")
                    }
                    if (meta.isNotEmpty()) Label(meta, size = 12, muted = true, maxLines = 1)
                }
            }
        }
    }
}

@Composable
private fun ShelfSkeleton(name: String) {
    val palette = LocalStillPalette.current
    val motion = LocalStillMotionEnabled.current
    val portraitMode = LocalStillThemeConfig.current.posterLayout == PosterLayoutMode.Portrait
    val shimmerState = if (motion) {
        val transition = rememberInfiniteTransition(label = "Shelf skeleton shimmer")
        transition.animateFloat(
            initialValue = -1f,
            targetValue = 2f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1200, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "Shimmer progress",
        )
    } else {
        null
    }
    val baseColor = palette.surfaceHigh
    val highlightColor = palette.surfaceHighest
    val shimmerModifier = if (shimmerState != null) {
        Modifier
            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
            .drawWithCache {
                onDrawWithContent {
                    drawContent()
                    val t = shimmerState.value
                    val startX = size.width * t
                    val band = (size.width * 0.65f).coerceAtLeast(1f)
                    drawRect(
                        brush = Brush.linearGradient(
                            colors = listOf(baseColor, highlightColor, baseColor),
                            start = Offset(startX - band, 0f),
                            end = Offset(startX + band, size.height * 0.35f),
                        ),
                        blendMode = BlendMode.SrcIn,
                    )
                }
            }
    } else {
        Modifier
    }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        StillSectionHeader(name, Modifier.padding(horizontal = 16.dp))
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(11.dp),
            contentPadding = PaddingValues(horizontal = 16.dp),
            userScrollEnabled = false,
            modifier = shimmerModifier,
        ) {
            items(4) { index ->
                val w = if (portraitMode) 116.dp else discoveryRailWidths[index % discoveryRailWidths.size]
                val h = if (portraitMode) 164.dp else 133.dp
                Column(
                    Modifier.width(w),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(h)
                            .clip(RoundedCornerShape(if (portraitMode) 20.dp else 24.dp))
                            .background(baseColor),
                    )
                    Box(
                        Modifier
                            .fillMaxWidth(0.82f)
                            .height(13.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .background(baseColor),
                    )
                    Box(
                        Modifier
                            .fillMaxWidth(0.54f)
                            .height(11.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .background(palette.surface),
                    )
                }
            }
        }
    }
}

private class CatalogSearch {
    var activeKey by mutableStateOf("")
    var genre by mutableStateOf<String?>(null)
    var format by mutableStateOf<String?>(null)
    var status by mutableStateOf<String?>(null)
    var season by mutableStateOf<String?>(null)
    var seasonYear by mutableStateOf<Int?>(null)
    var sort by mutableStateOf<String?>(null)
    var rows by mutableStateOf<List<AnimeSummary>>(emptyList())
    var page by mutableIntStateOf(1)
    var completedPage by mutableIntStateOf(0)
    var retry by mutableIntStateOf(0)
    var hasMore by mutableStateOf(false)
    var loading by mutableStateOf(false)
    var appending by mutableStateOf(false)
    var failed by mutableStateOf(false)
    var appendFailed by mutableStateOf(false)

    val hasFilters: Boolean
        get() = genre != null || format != null || status != null || season != null || seasonYear != null || sort != null

    val activeFilterCount: Int
        get() = listOfNotNull(genre, format, status, season, seasonYear, sort).size

    fun resetFilters() {
        genre = null
        format = null
        status = null
        season = null
        seasonYear = null
        sort = null
    }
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
    val palette = LocalStillPalette.current
    val themeConfig = LocalStillThemeConfig.current
    val context = LocalContext.current
    val density = LocalDensity.current
    val focusManager = LocalFocusManager.current
    var showFilterSheet by remember { mutableStateOf(false) }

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

    val cleanTerm = query.trim()
    val hasActiveRequest = cleanTerm.isNotEmpty() || search.hasFilters
    val filter = SearchFilter(
        query = cleanTerm,
        genre = search.genre,
        format = search.format,
        status = search.status,
        season = search.season,
        seasonYear = search.seasonYear?.toUShort(),
        sort = search.sort,
    )
    val requestKey = "${cleanTerm}|${search.genre}|${search.format}|${search.status}|${search.season}|${search.seasonYear}|${search.sort}"

    // Stably debounced search for page 1; clears cleanly when query and filters are empty.
    LaunchedEffect(requestKey, search.retry) {
        if (!hasActiveRequest) {
            search.activeKey = ""
            search.rows = emptyList()
            search.page = 1
            search.completedPage = 0
            search.hasMore = false
            search.loading = false
            search.appending = false
            search.failed = false
            search.appendFailed = false
            return@LaunchedEffect
        }
        val keyChanged = requestKey != search.activeKey
        if (!keyChanged && search.completedPage >= 1 && !search.failed) {
            return@LaunchedEffect
        }
        if (keyChanged) {
            search.activeKey = requestKey
            search.rows = emptyList()
            search.page = 1
            search.completedPage = 0
            search.hasMore = false
            search.appending = false
            search.appendFailed = false
        }
        search.failed = false
        search.loading = true
        if (cleanTerm.isNotEmpty()) delay(280)
        val result = catalogCall { searchAnimeFiltered(filter, 1u) }
        if (result == null) {
            search.failed = true
        } else {
            search.rows = result.media.distinctBy { it.id }
            search.hasMore = result.pageInfo.hasNextPage
            search.completedPage = 1
        }
        search.loading = false
    }

    // Pagination effect for page > 1 with isolated append error state.
    val requestedPage = search.page
    LaunchedEffect(requestKey, requestedPage, search.retry) {
        if (requestKey != search.activeKey || requestedPage <= 1 || requestedPage != search.page ||
            search.completedPage != requestedPage - 1 || !search.hasMore
        ) {
            return@LaunchedEffect
        }
        search.appendFailed = false
        search.appending = true
        val result = catalogCall { searchAnimeFiltered(filter, requestedPage.toUInt()) }
        if (result == null) {
            search.appendFailed = true
        } else {
            search.rows = (search.rows + result.media).distinctBy { it.id }
            search.hasMore = result.pageInfo.hasNextPage
            search.completedPage = requestedPage
        }
        search.appending = false
    }

    HintDuringScroll(list)
    val thumbPx = with(density) { 60.dp.roundToPx() }
    val exploring = !hasActiveRequest
    val entries = when {
        exploring -> remember(exploration) { exploration.distinctBy { it.id } }
        requestKey == search.activeKey -> search.rows
        else -> emptyList()
    }
    var solidHeaderHeightPx by remember { mutableIntStateOf(0) }
    val headerBottomInset = with(density) { solidHeaderHeightPx.toDp() }

    val horizontalCutoutPadding = WindowInsets.displayCutout
        .only(WindowInsetsSides.Horizontal)
        .asPaddingValues()
    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            state = list,
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontalCutoutPadding),
            contentPadding = PaddingValues(top = headerBottomInset, bottom = LocalCatalogBottomPadding.current),
        ) {
            item("heading") {
                StillSectionHeader(
                    when {
                        exploring -> "Explore anime"
                        cleanTerm.isEmpty() && search.genre != null -> "${search.genre} anime"
                        cleanTerm.isEmpty() -> "Filtered anime"
                        else -> "Search results"
                    },
                    Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 8.dp),
                )
            }
            itemsIndexed(entries, key = { _, it -> it.id.toLong() }, contentType = { _, _ -> "result" }) { index, entry ->
                val interaction = remember { MutableInteractionSource() }
                val pressed by interaction.collectIsPressedAsState()
                val rowShape = stillGroupedItemShape(index, entries.size, pressed)
                val restingOuter = if (index == 0 || index == entries.lastIndex || entries.size <= 1) 20.dp else 6.dp
                Row(
                    Modifier
                        .animateItem()
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 1.5.dp)
                        .pressMorph(interactionSource = interaction, restingCorner = restingOuter, pressedScale = 0.985f)
                        .clip(rowShape)
                        .background(if (pressed) palette.surfaceHigh else palette.surface)
                        .clickable(
                            interactionSource = interaction,
                            indication = null,
                            role = Role.Button,
                        ) {
                            if (!exploring) rememberQuery(cleanTerm)
                            open(entry.id)
                        }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Poster(
                        url = entry.coverImage?.forWidth(thumbPx),
                        modifier = Modifier
                            .stillSharedPoster(entry.id.toLong())
                            .size(56.dp, 80.dp),
                        enhancement = posters.visible(entry),
                    )
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        BasicText(
                            entry.title.display(),
                            style = StillTextStyles.cardTitle.copy(color = palette.ink),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        StillAnimeMetadataBadgeGroup(
                            averageScore = entry.averageScore?.toInt(),
                            format = entry.format,
                            year = entry.seasonYear?.toInt(),
                            episodes = entry.episodes?.toInt(),
                            status = entry.status,
                            compact = true,
                        )
                    }
                    StillIcon(AlphaIcon.Right, palette.muted, Modifier.size(18.dp))
                }
            }
            item("search-status", contentType = "status") {
                when {
                    search.loading -> StillLoadingView("Searching…")
                    search.failed -> Box(Modifier.padding(16.dp)) {
                        StillStatusCard(
                            title = "Search failed",
                            subtitle = "Check your connection and try again.",
                            actionLabel = "Retry",
                            onAction = { search.retry++ },
                            tone = StillStatusTone.Error,
                        )
                    }
                    search.appending -> StillLoadingView("Loading more…")
                    search.appendFailed -> Box(Modifier.padding(16.dp)) {
                        StillStatusCard(
                            title = "Could not load more results",
                            subtitle = "Tap retry to fetch the next page.",
                            actionLabel = "Retry",
                            onAction = { search.retry++ },
                            tone = StillStatusTone.Error,
                        )
                    }
                    search.hasMore -> Box(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                        StillChip(
                            label = "Load more results",
                            selected = false,
                            onClick = { search.page = search.completedPage + 1 },
                        )
                    }
                    !exploring && search.completedPage > 0 && search.rows.isEmpty() -> Box(Modifier.padding(16.dp)) {
                        StillStatusCard(
                            title = "No matches found",
                            subtitle = "Try a shorter title or romaji spelling.",
                            actionLabel = "Clear search",
                            onAction = { onQuery("") },
                            tone = StillStatusTone.Empty,
                            icon = AlphaIcon.Search,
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
                    .background(
                        if (palette.isDark) {
                            MaterialTheme.colorScheme.surfaceContainerHigh
                        } else {
                            MaterialTheme.colorScheme.surfaceContainer
                        },
                    )
                    .onSizeChanged { solidHeaderHeightPx = it.height }
                    .statusBarsPadding()
                    .displayCutoutPadding()
                    .padding(bottom = 8.dp),
            ) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    BasicText(
                        "Search",
                        style = TextStyle(
                            fontFamily = StillTitleFont,
                            color = palette.ink,
                            fontSize = 32.sp,
                            fontWeight = FontWeight.ExtraBold,
                            letterSpacing = (-1.6).sp,
                        ),
                    )
                    val activeCount = search.activeFilterCount
                    StillChip(
                        label = if (activeCount > 0) "Filters ($activeCount)" else "Filters",
                        selected = activeCount > 0,
                        onClick = { showFilterSheet = true },
                    )
                }
                SearchField(
                    value = query,
                    change = onQuery,
                    onSubmit = {
                        rememberQuery(cleanTerm)
                        focusManager.clearFocus()
                    },
                )
                val genres = remember {
                    listOf("All", "Action", "Adventure", "Comedy", "Drama", "Fantasy", "Romance", "Mystery", "Sci-Fi", "Slice of Life", "Supernatural", "Thriller", "Sports")
                }
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(genres, key = { it }) { genre ->
                        val isAll = genre == "All"
                        val selected = if (isAll) search.genre == null else search.genre.equals(genre, ignoreCase = true)
                        StillChip(
                            label = genre,
                            selected = selected,
                            onClick = { search.genre = if (isAll) null else if (selected) null else genre },
                        )
                    }
                }
                if (search.hasFilters) {
                    val summaryParts = listOfNotNull(
                        search.genre,
                        search.format?.replace('_', ' '),
                        search.status?.replace('_', ' ')?.lowercase()?.replaceFirstChar { it.titlecase() },
                        search.season?.lowercase()?.replaceFirstChar { it.titlecase() },
                        search.seasonYear?.toString(),
                        search.sort?.let {
                            when (it) {
                                "POPULARITY_DESC" -> "Popular"
                                "SCORE_DESC" -> "Top Rated"
                                "TRENDING_DESC" -> "Trending"
                                "START_DATE_DESC" -> "Newest"
                                else -> null
                            }
                        },
                    )
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(start = 16.dp, end = 8.dp, top = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        BasicText(
                            summaryParts.joinToString(" · "),
                            modifier = Modifier.weight(1f),
                            style = StillTextStyles.description.copy(color = palette.accent, fontSize = 12.sp, fontWeight = FontWeight.Medium),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Action("Reset") { search.resetFilters() }
                    }
                }
                if (exploring && recentSearches.isNotEmpty()) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(start = 16.dp, end = 8.dp, top = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            StillIcon(AlphaIcon.History, palette.muted, Modifier.size(15.dp))
                            Label("Recent searches", size = 13, muted = true, weight = FontWeight.SemiBold)
                        }
                        Action("Clear all") {
                            recentSearches = emptyList()
                            historyPrefs.edit().remove("queries").apply()
                        }
                    }
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 2.dp),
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
                    .height(10.dp)
                    .background(
                        Brush.verticalGradient(
                            0f to palette.background.copy(alpha = 0.65f),
                            1f to Color.Transparent,
                        ),
                    ),
            )
        }

        if (showFilterSheet) {
            SearchFilterSheet(
                search = search,
                onDismiss = { showFilterSheet = false },
            )
        }
    }
}

@Composable
private fun SearchFilterSheet(
    search: CatalogSearch,
    onDismiss: () -> Unit,
) {
    val formats = remember { listOf("TV" to "TV", "MOVIE" to "Movie", "OVA" to "OVA", "ONA" to "ONA", "SPECIAL" to "Special") }
    val statuses = remember { listOf("RELEASING" to "Airing", "FINISHED" to "Finished", "NOT_YET_RELEASED" to "Upcoming") }
    val seasons = remember { listOf("WINTER" to "Winter", "SPRING" to "Spring", "SUMMER" to "Summer", "FALL" to "Fall") }
    val years = remember {
        val current = LocalDate.now().year + 1
        (current downTo (current - 9)).toList()
    }
    val sorts = remember {
        listOf(
            "POPULARITY_DESC" to "Popular",
            "SCORE_DESC" to "Top Rated",
            "TRENDING_DESC" to "Trending",
            "START_DATE_DESC" to "Newest",
        )
    }

    StillSheet(
        onDismiss = onDismiss,
        eyebrow = "Search",
        title = "Filters",
        scrollableContent = true,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Label("Sort by", size = 13, muted = true, weight = FontWeight.SemiBold)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(sorts, key = { it.first }) { (key, label) ->
                    val selected = search.sort == key
                    StillChip(label = label, selected = selected, onClick = { search.sort = if (selected) null else key })
                }
            }

            Label("Format", size = 13, muted = true, weight = FontWeight.SemiBold)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(formats, key = { it.first }) { (key, label) ->
                    val selected = search.format == key
                    StillChip(label = label, selected = selected, onClick = { search.format = if (selected) null else key })
                }
            }

            Label("Status", size = 13, muted = true, weight = FontWeight.SemiBold)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(statuses, key = { it.first }) { (key, label) ->
                    val selected = search.status == key
                    StillChip(label = label, selected = selected, onClick = { search.status = if (selected) null else key })
                }
            }

            Label("Season", size = 13, muted = true, weight = FontWeight.SemiBold)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(seasons, key = { it.first }) { (key, label) ->
                    val selected = search.season == key
                    StillChip(label = label, selected = selected, onClick = { search.season = if (selected) null else key })
                }
            }

            Label("Year", size = 13, muted = true, weight = FontWeight.SemiBold)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(years, key = { it }) { year ->
                    val selected = search.seasonYear == year
                    StillChip(label = year.toString(), selected = selected, onClick = { search.seasonYear = if (selected) null else year })
                }
            }

            Row(
                Modifier.fillMaxWidth().padding(top = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(Modifier.weight(1f)) {
                    StillChip(
                        label = "Reset all",
                        selected = false,
                        onClick = { search.resetFilters() },
                    )
                }
                StillChip(
                    label = "Apply",
                    selected = true,
                    onClick = onDismiss,
                )
            }
        }
    }
}

@Composable
private fun SearchField(
    value: String,
    change: (String) -> Unit,
    onSubmit: () -> Unit,
) {
    val palette = LocalStillPalette.current
    val motion = LocalStillMotionEnabled.current
    val focus = remember { FocusRequester() }
    var focused by remember { mutableStateOf(false) }
    val effectColorSpec = if (motion) MaterialTheme.motionScheme.fastEffectsSpec<Color>() else tween(0)
    val borderColor by animateColorAsState(
        targetValue = if (focused) palette.accent else palette.border,
        animationSpec = effectColorSpec,
        label = "Search field border",
    )
    val bgColor by animateColorAsState(
        targetValue = if (focused) palette.surfaceHighest else palette.surfaceHigh,
        animationSpec = effectColorSpec,
        label = "Search field bg",
    )
    val shape = CircleShape
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .heightIn(min = 50.dp)
            .clip(shape)
            .background(bgColor)
            .border(if (focused) 1.5.dp else 1.dp, borderColor, shape)
            .padding(start = 16.dp, end = 10.dp, top = 5.dp, bottom = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StillIcon(AlphaIcon.Search, if (focused) palette.accent else palette.muted, Modifier.size(20.dp))
        BasicTextField(
            value = value,
            onValueChange = change,
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 10.dp, vertical = 8.dp)
                .focusRequester(focus)
                .onFocusChanged { focused = it.isFocused },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { onSubmit() }),
            textStyle = TextStyle(color = palette.ink, fontSize = 14.sp, fontFamily = StillTitleFont, fontWeight = FontWeight.Medium),
            cursorBrush = SolidColor(palette.accent),
            decorationBox = { field ->
                Box {
                    if (value.isEmpty()) Label("Search anime", size = 14, muted = true)
                    field()
                }
            },
        )
        if (value.isNotEmpty()) {
            AlphaAction(AlphaIcon.Close, "Clear search") {
                change("")
                focus.requestFocus()
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3ExpressiveApi::class)
private fun AnimeSummary.episodeIdentity(): Details? {
    val releaseDate = startDate ?: uniffi.native_anime_core.ReleaseDate(seasonYear, null, null)
    if (format.isNullOrBlank() || status.isNullOrBlank() || status == "NOT_YET_RELEASED" ||
        (seasonYear == null && releaseDate.year == null) ||
        listOf(title.english, title.romaji, title.native).all { it.isNullOrBlank() }
    ) return null
    return Details(
        id = id, title = title, synonyms = emptyList(), description = null,
        format = format, status = status, duration = duration, season = null, seasonYear = seasonYear,
        genres = genres, studios = emptyList(), episodes = episodes, averageScore = averageScore,
        startDate = releaseDate, coverImage = coverImage, bannerImage = bannerImage,
        trailer = null, nextAiringEpisode = null, related = emptyList(), hasPrequel = false,
    )
}

private fun Details.matchesEpisodeIdentity(seed: Details): Boolean =
    id == seed.id && title == seed.title && format == seed.format &&
        status == seed.status &&
        (seasonYear ?: startDate.year) == (seed.seasonYear ?: seed.startDate.year) &&
        ProviderCatalog.isMovieOrSingleFormat(this) == ProviderCatalog.isMovieOrSingleFormat(seed)

@Composable
private fun DetailsScreen(
    id: UInt,
    summary: AnimeSummary?,
    token: String,
    onArtworkError: (CatalogException) -> Unit,
    startWatching: Boolean,
    initialEpisodeKey: String?,
    back: () -> Unit,
    cacheClearEpoch: Long,
    open: (UInt) -> Unit,
    launchPlayback: (PlaybackSessionRequest) -> Unit,
    rememberArtwork: (Details, Artwork) -> Unit,
) {
    val context = LocalContext.current
    val palette = LocalStillPalette.current
    val playbackPrefs = LocalStillPlaybackPreferences.current
    val hapticsEnabled = LocalStillHapticsEnabled.current
    val haptics = LocalHapticFeedback.current
    val uriHandler = LocalUriHandler.current
    val scope = rememberCoroutineScope()

    val episodeIdentity = remember(id) { summary?.takeIf { it.id == id }?.episodeIdentity() }
    val latency = remember(id) { StartupLatency.begin() }
    var details by remember(id) { mutableStateOf<Details?>(null) }
    var retry by remember(id) { mutableIntStateOf(0) }
    var error by remember(id) { mutableStateOf(false) }
    var artwork by remember(id, token, cacheClearEpoch) { mutableStateOf<Artwork?>(null) }
    var expanded by rememberSaveable(id.toLong()) { mutableStateOf(false) }
    var selectedSegmentName by rememberSaveable(id.toLong()) { mutableStateOf(DetailsSegment.Overview.name) }
    val selectedSegment = DetailsSegment.valueOf(selectedSegmentName)

    var providerRetry by remember(id) { mutableIntStateOf(0) }
    var completedProviderRetry by remember(id) { mutableIntStateOf(0) }
    var showingCachedEpisodes by remember(id) { mutableStateOf(false) }
    var availability by remember(id) {
        mutableStateOf(
            ProviderCatalog.cachedAvailability(id) ?: ProviderAnimeAvailability(
                status = PlaybackAvailabilityStatus.Loading,
                statusMessage = "Checking episode availability…",
            ),
        )
    }

    LaunchedEffect(id, retry) {
        error = false
        val full = catalogCall { loadAnime(id) }?.takeIf { it.id == id }
        if (full != null && episodeIdentity != null && !full.matchesEpisodeIdentity(episodeIdentity)) {
            availability = ProviderAnimeAvailability(
                status = PlaybackAvailabilityStatus.Loading,
                statusMessage = "Checking episode availability…",
            )
            showingCachedEpisodes = false
        }
        details = full
        if (full != null) latency.mark("metadata")
        error = full == null
    }

    LaunchedEffect(details, token, cacheClearEpoch) {
        val anime = details ?: return@LaunchedEffect
        if (token.isBlank()) return@LaunchedEffect
        artwork = try {
            withContext(Dispatchers.IO) { loadArtwork(anime, token) }
        } catch (err: CatalogException) {
            onArtworkError(err)
            null
        }
        artwork?.let { rememberArtwork(anime, it) }
    }

    LaunchedEffect(id) {
        latency.increment("episode-initial-lookups")
        if (availability.episodes.isEmpty()) {
            val cacheStarted = android.os.SystemClock.elapsedRealtime()
            latency.increment("episode-disk-lookups")
            ProviderCatalog.cachedEpisodeCatalog(context, id)?.let { cached ->
                if (availability.status == PlaybackAvailabilityStatus.Loading ||
                    availability.status == PlaybackAvailabilityStatus.RetryableError
                ) {
                    availability = cached
                    showingCachedEpisodes = true
                    latency.increment("episode-disk-hits")
                }
            }
            latency.span("episode-disk-cache", cacheStarted)
        } else {
            latency.increment("episode-memory-hits")
        }
    }

    LaunchedEffect(id, retry, providerRetry, cacheClearEpoch) {
        suspend fun fullMetadata(): Details? =
            snapshotFlow { details to error }.first { (loaded, failed) -> loaded != null || failed }.first

        fun publish(refreshed: ProviderAnimeAvailability) {
            val previous = availability
            availability = ProviderCatalog.preserveStaleEpisodes(previous, refreshed)
            showingCachedEpisodes = availability === previous && previous.episodes.isNotEmpty()
        }

        val seed = episodeIdentity.takeIf { providerRetry == 0 && details == null && retry == 0 }
        if (seed != null) {
            val early = ProviderCatalog.loadAnimeAvailability(context, seed, traceId = latency.id.toULong())
            val ready = details
            if (early.episodes.isNotEmpty() && (ready == null || ready.matchesEpisodeIdentity(seed))) {
                publish(early)
            }
            val full = fullMetadata() ?: return@LaunchedEffect
            if (!full.matchesEpisodeIdentity(seed)) {
                availability = ProviderAnimeAvailability(
                    status = PlaybackAvailabilityStatus.Loading,
                    statusMessage = "Checking episode availability…",
                )
                showingCachedEpisodes = false
            }
            val identityChanged = !full.matchesEpisodeIdentity(seed)
            val additionalHints = early.episodes.isEmpty() && early.hasEnabledExtensions &&
                early.status != PlaybackAvailabilityStatus.RetryableError &&
                ProviderCatalog.buildTitleHints(full) != ProviderCatalog.buildTitleHints(seed)
            if (identityChanged || additionalHints) {
                publish(ProviderCatalog.loadAnimeAvailability(context, full, refresh = true, traceId = latency.id.toULong()))
            } else if (early.episodes.isEmpty()) {
                publish(early)
            }
        } else {
            val full = fullMetadata() ?: return@LaunchedEffect
            publish(ProviderCatalog.loadAnimeAvailability(context, full, refresh = providerRetry > 0, traceId = latency.id.toULong()))
        }
        completedProviderRetry = providerRetry
    }

    val cachedSeriesSeed = remember(id) { SeriesArtCache.get(id.toLong()) }
    val heroSeed = remember(id, summary, cachedSeriesSeed) {
        summary?.takeIf { it.id == id }?.let { s ->
            Details(
                id = s.id,
                title = s.title,
                synonyms = emptyList(),
                description = null,
                format = s.format,
                status = s.status,
                duration = s.duration,
                season = null,
                seasonYear = s.seasonYear,
                genres = s.genres,
                studios = emptyList(),
                episodes = s.episodes,
                averageScore = s.averageScore,
                startDate = s.startDate ?: uniffi.native_anime_core.ReleaseDate(s.seasonYear, null, null),
                coverImage = s.coverImage,
                bannerImage = s.bannerImage,
                trailer = null,
                nextAiringEpisode = null,
                related = emptyList(),
                hasPrequel = false,
            )
        } ?: cachedSeriesSeed?.let { cached ->
            val cover = cached.coverUrl?.let { uniffi.native_anime_core.CoverImage(it, it, it) }
            Details(
                id = id,
                title = uniffi.native_anime_core.Titles(cached.title, cached.title, cached.title),
                synonyms = emptyList(),
                description = null,
                format = cached.format,
                status = null,
                duration = null,
                season = null,
                seasonYear = null,
                genres = emptyList(),
                studios = emptyList(),
                episodes = null,
                averageScore = null,
                startDate = uniffi.native_anime_core.ReleaseDate(null, null, null),
                coverImage = cover,
                bannerImage = cached.bannerUrl,
                trailer = null,
                nextAiringEpisode = null,
                related = emptyList(),
                hasPrequel = false,
            )
        }
    }
    val anime = details ?: episodeIdentity?.takeIf { availability.episodes.isNotEmpty() }
    LaunchedEffect(anime != null, availability.episodes.isNotEmpty()) {
        if (anime != null && availability.episodes.isNotEmpty()) latency.mark("TTFE")
    }
    if (anime == null) {
        val seedForHero = heroSeed
        Column(
            Modifier
                .fillMaxSize()
                .background(palette.background),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (seedForHero != null) {
                // Mount DetailsHeroHeader immediately on frame 1 so Poster -> Details sharedElement always morphs.
                DetailsHeroHeader(
                    anime = seedForHero,
                    artwork = null,
                    inWatchlist = false,
                    onBack = back,
                    onToggleWatchlist = {},
                )
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = StillSpacing.screenHorizontal),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (error) {
                        Loading(error = true) { retry++ }
                    } else {
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .clip(CircleShape)
                                .background(palette.surfaceHigh),
                        )
                        Box(
                            Modifier
                                .fillMaxWidth(0.92f)
                                .height(14.dp)
                                .clip(RoundedCornerShape(6.dp))
                                .background(palette.surfaceHigh),
                        )
                        Box(
                            Modifier
                                .fillMaxWidth(0.76f)
                                .height(14.dp)
                                .clip(RoundedCornerShape(6.dp))
                                .background(palette.surfaceHigh),
                        )
                        Box(
                            Modifier
                                .fillMaxWidth(0.58f)
                                .height(14.dp)
                                .clip(RoundedCornerShape(6.dp))
                                .background(palette.surfaceHigh),
                        )
                        StillLoadingView("Loading details…")
                    }
                }
            } else {
                Column(
                    Modifier
                        .fillMaxSize()
                        .statusBarsPadding()
                        .displayCutoutPadding(),
                ) {
                    Box(Modifier.padding(start = 16.dp, top = 8.dp)) {
                        AlphaAction(AlphaIcon.Back, "Back", back)
                    }
                    Loading(error) { retry++ }
                }
            }
        }
        return
    }

    val progressVersion by StillDatabase.progressVersion.collectAsState()
    val watchlistVersion by StillDatabase.watchlistVersion.collectAsState()
    var savedProgress by remember(id) { mutableStateOf<Map<String, EpisodeProgress>>(emptyMap()) }
    var latestResume by remember(id) { mutableStateOf<EpisodeProgress?>(null) }
    var resumeLoaded by remember(id) { mutableStateOf(false) }
    var inWatchlist by remember(id) { mutableStateOf(false) }
    var aniZipMapping by remember(id) { mutableStateOf(AniZipClient.getMemoryCached(id.toLong())) }

    LaunchedEffect(id) {
        AniZipClient.readCachedMapping(context, id.toLong(), allowStale = true)?.let {
            aniZipMapping = it
        }
        AniZipClient.fetchMapping(context, id.toLong())?.let {
            aniZipMapping = it
        }
    }

    LaunchedEffect(id, progressVersion) {
        val db = StillDatabase.get(context)
        savedProgress = withContext(Dispatchers.IO) { db.progressForAnime(id.toLong()) }
        latestResume = withContext(Dispatchers.IO) { db.latestEpisodeForAnime(id.toLong()) }
        resumeLoaded = true
    }
    LaunchedEffect(id, watchlistVersion) {
        val db = StillDatabase.get(context)
        inWatchlist = withContext(Dispatchers.IO) { db.isInWatchlist(id.toLong()) }
    }

    val resumeEpisodeNumber = remember(latestResume, id) {
        latestResume?.let { parseEpisodeNumber(it.episodeKey, id.toLong()) }
    }
    val episodeImages = remember(artwork) { artwork?.episodes.orEmpty().associate { it.number to it.url } }
    var synopsis by remember(anime.description) {
        val raw = anime.description
        mutableStateOf(
            if (raw != null && '<' !in raw && '&' !in raw) raw.trim() else null,
        )
    }
    LaunchedEffect(anime.description) {
        val raw = anime.description ?: return@LaunchedEffect
        if ('<' !in raw && '&' !in raw) return@LaunchedEffect
        synopsis = withContext(Dispatchers.Default) {
            Html.fromHtml(raw, Html.FROM_HTML_MODE_LEGACY).toString().trim()
        }
    }
    val isMovieAnime = anime.format?.equals("MOVIE", ignoreCase = true) == true
    val seriesBackdropUrl = artwork?.backdrop ?: anime.bannerImage?.takeIf { it.startsWith("https://") }
    val seriesPosterUrl = anime.coverImage?.best() ?: artwork?.poster

    val playableEpisodes = remember(anime, availability, aniZipMapping, episodeImages, isMovieAnime) {
        val animeDisplayTitle = anime.title.display()
        ProviderCatalog.toPlayableEpisodes(anime, availability).map { ep ->
            val parsed = EpisodeDisplayResolver.parseEpisodeKey(ep.key, anime.id.toLong())
            val meta = EpisodeDisplayResolver.findAniZipMeta(aniZipMapping, parsed)
            val resolvedArt = EpisodeDisplayResolver.resolveEpisodeArtwork(
                aniZipImageUrl = meta?.image,
                providerEpisodeThumbUrl = ep.thumbnailUrl,
                tmdbEpisodeStillUrl = if (!parsed.isSpecial && parsed.episodeNumber != null) {
                    episodeImages[parsed.episodeNumber.toUInt()]
                } else null,
                backdropUrl = seriesBackdropUrl,
                posterUrl = seriesPosterUrl,
            )
            val bestTitle = when {
                isMovieAnime -> animeDisplayTitle
                !EpisodeDisplayResolver.isGenericEpisodeTitle(meta?.title, animeTitle = animeDisplayTitle, isMovie = false) ->
                    meta!!.title!!.trim()
                !EpisodeDisplayResolver.isGenericEpisodeTitle(ep.title, animeTitle = animeDisplayTitle, isMovie = false) ->
                    ep.title.trim()
                else -> "Episode ${ep.number}"
            }
            ep.copy(
                title = bestTitle,
                thumbnailUrl = resolvedArt.url?.takeIf { resolvedArt.isEpisodeSpecific } ?: ep.thumbnailUrl,
                durationMs = ep.durationMs ?: meta?.runtimeMinutes?.let { it.toLong() * 60_000L },
            )
        }
    }
    var unavailableEpisode by remember(id) { mutableStateOf(false) }

    fun launchEpisodePlayback(episodeKey: String?, startAtBeginning: Boolean = false) {
        val targetIndex = ProviderCatalog.episodeIndex(playableEpisodes.map { it.key }, episodeKey)
        if (targetIndex == null) {
            unavailableEpisode = episodeKey != null
            selectedSegmentName = DetailsSegment.Episodes.name
            return
        }
        unavailableEpisode = false
        launchPlayback(
            PlaybackSessionRequest(
                animeId = anime.id.toLong(),
                animeTitle = anime.title.display(),
                episodes = playableEpisodes,
                initialIndex = targetIndex,
                enginePreference = playbackPrefs.enginePreference,
                startAtBeginning = startAtBeginning,
                titleHints = ProviderCatalog.buildTitleHints(anime),
                format = anime.format,
                releaseYear = anime.seasonYear ?: anime.startDate.year,
            ),
        )
    }

    val browserItems = remember(availability.episodes, savedProgress, episodeImages, aniZipMapping, latestResume?.episodeKey, anime, showingCachedEpisodes, isMovieAnime) {
        val fallbackDurationMs = anime.duration?.toLong()?.takeIf { it > 0L }?.times(60_000L) ?: 0L
        val animeDisplayTitle = anime.title.display()
        availability.episodes.map { ep ->
            val progress = savedProgress[ep.key]
            val parsed = EpisodeDisplayResolver.parseEpisodeKey(ep.key, anime.id.toLong())
            val meta = EpisodeDisplayResolver.findAniZipMeta(aniZipMapping, parsed)
            val resolvedArt = EpisodeDisplayResolver.resolveEpisodeArtwork(
                aniZipImageUrl = meta?.image,
                providerEpisodeThumbUrl = ep.thumbnailUrl,
                tmdbEpisodeStillUrl = if (!parsed.isSpecial && parsed.episodeNumber != null) {
                    episodeImages[parsed.episodeNumber.toUInt()]
                } else null,
                backdropUrl = seriesBackdropUrl,
                posterUrl = seriesPosterUrl,
            )
            val displayTitle = when {
                isMovieAnime -> animeDisplayTitle
                !EpisodeDisplayResolver.isGenericEpisodeTitle(meta?.title, animeTitle = animeDisplayTitle, isMovie = false) ->
                    meta!!.title!!.trim()
                !EpisodeDisplayResolver.isGenericEpisodeTitle(ep.title, animeTitle = animeDisplayTitle, isMovie = false) ->
                    ep.title.trim()
                else -> "Episode ${ep.number}"
            }
            BrowserEpisodeItem(
                key = ep.key,
                number = ep.number,
                title = displayTitle,
                jpTitle = ep.jpTitle,
                thumbnailUrl = resolvedArt.url?.takeIf { resolvedArt.isEpisodeSpecific },
                positionMs = progress?.positionMs ?: 0L,
                durationMs = (progress?.durationMs ?: 0L).takeIf { it > 0L }
                    ?: ep.durationMs
                    ?: meta?.runtimeMinutes?.let { it.toLong() * 60_000L }
                    ?: fallbackDurationMs,
                completed = progress?.completed == true,
                isCurrent = latestResume?.episodeKey == ep.key,
                releaseLabel = ep.releaseLabel,
                hasSub = ep.hasSub,
                hasDub = ep.hasDub,
                cacheLabel = if (showingCachedEpisodes) "CACHED" else null,
            )
        }
    }

    val ranges = remember(browserItems.size) { buildEpisodeRanges(browserItems.size) }
    var selectedRange by rememberSaveable(id.toLong()) { mutableIntStateOf(0) }
    val episodeSwipeGroup = remember(id, selectedRange) { EpisodeSwipeGroupState() }
    var descending by rememberSaveable(id.toLong()) { mutableStateOf(false) }

    val visibleEpisodes = remember(browserItems, ranges, selectedRange, descending) {
        val ordered = if (descending) browserItems.asReversed() else browserItems
        if (ranges.isNotEmpty()) {
            val safe = selectedRange.coerceIn(0, ranges.lastIndex)
            val range = ranges[safe]
            ordered.filter { it.number in range }
        } else {
            ordered
        }
    }

    val list = rememberLazyListState()
    HintDuringScroll(list)
    var actionTargetEpisode by remember { mutableStateOf<BrowserEpisodeItem?>(null) }

    fun requestEpisodePlayback(episodeKey: String?) {
        val key = episodeKey ?: playableEpisodes.firstOrNull()?.key
        val resume = browserItems.firstOrNull { it.key == key && !it.completed && it.positionMs > 0L }
        if (playbackPrefs.resumeMode == "ask_or_resume" && resume != null &&
            playableEpisodes.any { it.key == key }
        ) {
            actionTargetEpisode = resume
        } else {
            launchEpisodePlayback(episodeKey)
        }
    }

    var autoOpened by rememberSaveable(id.toLong(), startWatching, initialEpisodeKey) { mutableStateOf(false) }
    LaunchedEffect(
        details != null,
        startWatching,
        initialEpisodeKey,
        availability.status,
        playableEpisodes,
        resumeLoaded,
        latestResume?.episodeKey,
    ) {
        if (details != null && startWatching && !autoOpened &&
            availability.status != PlaybackAvailabilityStatus.Loading && resumeLoaded
        ) {
            autoOpened = true
            requestEpisodePlayback(initialEpisodeKey ?: latestResume?.episodeKey)
        }
    }

    val trailerUrl = remember(anime.trailer) { resolveTrailerUrl(anime.trailer) }

    Box(
        Modifier
            .fillMaxSize()
            .background(palette.background),
    ) {
        val detailsShowGenres = LocalStillThemeConfig.current.badgePrefs.showGenres
    LazyColumn(
            state = list,
            contentPadding = PaddingValues(bottom = LocalCatalogBottomPadding.current + 16.dp),
            verticalArrangement = Arrangement.spacedBy(if (selectedSegment == DetailsSegment.Episodes) 3.dp else 16.dp),
        ) {
            // 1. Landscape backdrop header + balanced Poster + Title/Metadata composition.
            item("header", contentType = "details-header") {
                DetailsHeroHeader(
                    anime = anime,
                    artwork = artwork,
                    inWatchlist = inWatchlist,
                    onBack = back,
                    onToggleWatchlist = {
                        if (hapticsEnabled) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        scope.launch(Dispatchers.IO) {
                            StillDatabase.get(context).toggleWatchlist(
                                animeId = anime.id.toLong(),
                                title = anime.title.display(),
                                coverUrl = anime.coverImage?.best(),
                                format = anime.format,
                                year = anime.seasonYear?.toInt() ?: anime.startDate.year?.toInt(),
                            )
                        }
                    },
                )
            }

            // 2. Clearly separated Action Dock (Watch/Status + Watchlist + Trailer).
            item("action-dock", contentType = "action-dock") {
                DetailsActionDock(
                    availability = if (unavailableEpisode) availability.copy(
                        statusMessage = "The requested episode is unavailable.",
                    ) else availability,
                    firstPlayableEpisodeNumber = playableEpisodes.firstOrNull()?.number,
                    resumeEpisodeNumber = resumeEpisodeNumber,
                    inWatchlist = inWatchlist,
                    trailerUrl = trailerUrl,
                    onWatch = { requestEpisodePlayback(latestResume?.episodeKey) },
                    onRetryAvailability = { providerRetry++ },
                    onToggleWatchlist = {
                        if (hapticsEnabled) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        scope.launch(Dispatchers.IO) {
                            StillDatabase.get(context).toggleWatchlist(
                                animeId = anime.id.toLong(),
                                title = anime.title.display(),
                                coverUrl = anime.coverImage?.best(),
                                format = anime.format,
                                year = anime.seasonYear?.toInt() ?: anime.startDate.year?.toInt(),
                            )
                        }
                    },
                    onOpenTrailer = { url ->
                        try {
                            uriHandler.openUri(url)
                        } catch (_: Exception) {
                        }
                    },
                )
            }

            // 3. Coherent segmented navigation (Overview | Episodes | Related).
            item("segments", contentType = "segments") {
                StillSegmentedGroup(
                    options = DetailsSegment.entries,
                    selected = selectedSegment,
                    labelOf = { seg ->
                        when (seg) {
                            DetailsSegment.Overview -> "Overview"
                            DetailsSegment.Episodes -> {
                                val count = browserItems.size.takeIf { it > 0 } ?: anime.episodes?.toInt()
                                if (count != null && count > 0) "Episodes ($count)" else "Episodes"
                            }
                            DetailsSegment.Related -> {
                                if (anime.related.isNotEmpty()) "Related (${anime.related.size})" else "Related"
                            }
                        }
                    },
                    onSelect = { selectedSegmentName = it.name },
                    modifier = Modifier.padding(horizontal = 20.dp),
                )
            }

            // 4. Active Segment Content.
            when (selectedSegment) {
                DetailsSegment.Overview -> {
                    anime.nextAiringEpisode?.let { next ->
                        item("airing-banner", contentType = "airing-banner") {
                            AiringCountdownBanner(
                                episodeNumber = next.episode.toInt(),
                                airingAtSeconds = next.airingAt,
                                modifier = Modifier.padding(horizontal = 20.dp),
                            )
                        }
                    }

                    if (anime.genres.isNotEmpty() && detailsShowGenres) {
                        item("genres", contentType = "genres") {
                            FlowRow(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 20.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                anime.genres.forEachIndexed { idx, genre ->
                                    val tone = when (idx % 3) {
                                        0 -> StillBadgeTone.Format
                                        1 -> StillBadgeTone.Episode
                                        else -> StillBadgeTone.Neutral
                                    }
                                    StillExpressiveBadge(
                                        label = genre,
                                        tone = tone,
                                        shape = StillAsymmetricBadgeShape,
                                    )
                                }
                            }
                        }
                    }

                    val synopsisText = synopsis
                    if (!synopsisText.isNullOrBlank()) {
                        item("synopsis", contentType = "synopsis") {
                            Column(
                                Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 20.dp)
                                    .animateContentSize(),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                                horizontalAlignment = Alignment.Start,
                            ) {
                                BasicText(
                                    text = synopsisText,
                                    style = TextStyle(
                                        color = palette.ink.copy(alpha = 0.90f),
                                        fontSize = 14.5.sp,
                                        lineHeight = 21.sp,
                                    ),
                                    maxLines = if (expanded) Int.MAX_VALUE else 5,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (synopsisText.length > 200 || expanded) {
                                    StillChip(
                                        label = if (expanded) "Show less" else "Read more",
                                        selected = false,
                                        onClick = { expanded = !expanded },
                                    )
                                }
                            }
                        }
                    }

                    item("info-card", contentType = "info-card") {
                        DetailsInfoSummaryCard(
                            anime = anime,
                            modifier = Modifier.padding(horizontal = 20.dp),
                        )
                    }
                }

                DetailsSegment.Episodes -> {
                    if (unavailableEpisode) {
                        item("requested-episode-unavailable") {
                            BasicText(
                                text = "The requested episode is unavailable.",
                                style = TextStyle(color = palette.muted, fontSize = 13.sp),
                                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                            )
                        }
                    }
                    when (availability.status) {
                        PlaybackAvailabilityStatus.Loading -> {
                            item("episodes-loading", contentType = "status") {
                                EpisodeRefreshIndicator(Modifier.padding(horizontal = 20.dp))
                            }
                        }
                        PlaybackAvailabilityStatus.RetryableError -> {
                            item("episodes-error", contentType = "status") {
                                Box(Modifier.padding(horizontal = 20.dp)) {
                                    StillStatusCard(
                                        title = availability.errorTitle ?: "Could not load episodes",
                                        subtitle = availability.statusMessage,
                                        actionLabel = "Retry",
                                        onAction = { providerRetry++ },
                                        isError = true,
                                    )
                                }
                            }
                        }
                        PlaybackAvailabilityStatus.NotYetAired -> {
                            item("episodes-not-aired", contentType = "status") {
                                Box(Modifier.padding(horizontal = 20.dp)) {
                                    StillStatusCard(
                                        title = "Not yet aired",
                                        subtitle = availability.statusMessage,
                                    )
                                }
                            }
                        }
                        PlaybackAvailabilityStatus.Unavailable if browserItems.isEmpty() -> {
                            item("episodes-unavailable", contentType = "status") {
                                Box(Modifier.padding(horizontal = 20.dp)) {
                                    StillStatusCard(
                                        title = availability.errorTitle ?: when {
                                            !availability.hasEnabledExtensions -> "No extensions enabled"
                                            else -> "Episodes unavailable"
                                        },
                                        subtitle = availability.statusMessage,
                                        actionLabel = if (availability.canRetry) "Retry" else null,
                                        onAction = if (availability.canRetry) ({ providerRetry++ }) else null,
                                        isError = availability.errorKind != null,
                                    )
                                }
                            }
                        }
                        else -> {
                            if (availability.status == PlaybackAvailabilityStatus.Unavailable) {
                                item("episodes-notice", contentType = "status") {
                                    Box(Modifier.padding(horizontal = 20.dp)) {
                                        StillStatusCard(
                                            title = when {
                                                !availability.hasEnabledExtensions -> "No extensions enabled"
                                                else -> "Episodes unavailable"
                                            },
                                            subtitle = availability.statusMessage,
                                        )
                                    }
                                }
                            }
                            if (browserItems.isNotEmpty()) {
                                item("episode-toolbar", contentType = "episode-toolbar") {
                                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                        EpisodeBrowserToolbar(
                                            episodeCount = browserItems.size,
                                            descending = descending,
                                            onToggleSort = { descending = !descending },
                                            currentEpisodeNumber = resumeEpisodeNumber,
                                            onJumpToCurrent = {
                                                val target = resumeEpisodeNumber ?: return@EpisodeBrowserToolbar
                                                var rangeChanged = false
                                                var effectiveRangeIdx = selectedRange
                                                if (ranges.isNotEmpty()) {
                                                    val rangeIdx = ranges.indexOfFirst { target in it }
                                                    if (rangeIdx >= 0 && rangeIdx != selectedRange) {
                                                        effectiveRangeIdx = rangeIdx
                                                        selectedRange = rangeIdx
                                                        rangeChanged = true
                                                    }
                                                }
                                                val ordered = if (descending) browserItems.asReversed() else browserItems
                                                val targetIdxInVisible = if (ranges.isNotEmpty()) {
                                                    val range = ranges[effectiveRangeIdx.coerceIn(0, ranges.lastIndex)]
                                                    ordered.filter { it.number in range }.indexOfFirst { it.number == target }
                                                } else {
                                                    ordered.indexOfFirst { it.number == target }
                                                }
                                                if (targetIdxInVisible >= 0) {
                                                    val noticeOffset = if (
                                                        availability.status == PlaybackAvailabilityStatus.Unavailable
                                                    ) {
                                                        1
                                                    } else {
                                                        0
                                                    }
                                                    scope.launch {
                                                        if (rangeChanged) delay(32)
                                                        list.animateScrollToItem(4 + noticeOffset + targetIdxInVisible)
                                                    }
                                                }
                                            },
                                            modifier = Modifier.padding(horizontal = 20.dp),
                                            refreshing = providerRetry != completedProviderRetry,
                                            onRefresh = { providerRetry++ },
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
                                itemsIndexed(visibleEpisodes, key = { _, item -> item.key }, contentType = { _, _ -> "episode" }) { index, item ->
                                    val isPlayable = playableEpisodes.any { it.key == item.key }
                                    Box(Modifier.animateItem().padding(horizontal = 20.dp)) {
                                        EpisodeBrowserRow(
                                            item = item,
                                            onClick = {
                                                if (isPlayable) {
                                                    requestEpisodePlayback(item.key)
                                                } else {
                                                    actionTargetEpisode = item
                                                }
                                            },
                                            onLongPress = { actionTargetEpisode = item },
                                            onToggleWatched = {
                                                scope.launch(Dispatchers.IO) {
                                                    StillDatabase.get(context).markEpisodeCompleted(
                                                        episodeKey = item.key,
                                                        animeId = anime.id.toLong(),
                                                        title = anime.title.display(),
                                                        durationMs = item.durationMs,
                                                        completed = !item.completed,
                                                    )
                                                }
                                            },
                                            swipeGroup = episodeSwipeGroup,
                                            groupIndex = index,
                                            groupSize = visibleEpisodes.size,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                DetailsSegment.Related -> {
                    if (anime.related.isEmpty()) {
                        item("related-empty", contentType = "status") {
                            Box(Modifier.padding(horizontal = 20.dp)) {
                                StillStatusCard(
                                    title = "No related titles",
                                    subtitle = "No sequels, prequels, or side stories listed on AniList.",
                                    tone = StillStatusTone.Empty,
                                    icon = AlphaIcon.Layers,
                                )
                            }
                        }
                    } else {
                        itemsIndexed(anime.related, key = { _, it -> it.id.toLong() }, contentType = { _, _ -> "related-card" }) { index, related ->
                            RelatedAnimeCard(
                                related = related,
                                index = index,
                                count = anime.related.size,
                                onClick = { open(related.id) },
                                modifier = Modifier.padding(horizontal = 20.dp),
                            )
                        }
                    }
                }
            }
        }
    }

    val sheetTarget = actionTargetEpisode
    if (sheetTarget != null) {
        val playableMatch = playableEpisodes.any { it.key == sheetTarget.key }
        EpisodeActionsSheet(
            item = sheetTarget,
            onDismiss = { actionTargetEpisode = null },
            onResume = if (playableMatch && sheetTarget.positionMs > 0L && !sheetTarget.completed) {
                { launchEpisodePlayback(sheetTarget.key) }
            } else null,
            onPlayFromStart = if (playableMatch) {
                { launchEpisodePlayback(sheetTarget.key, startAtBeginning = true) }
            } else null,
            onToggleWatched = {
                scope.launch(Dispatchers.IO) {
                    StillDatabase.get(context).markEpisodeCompleted(
                        episodeKey = sheetTarget.key,
                        animeId = anime.id.toLong(),
                        title = anime.title.display(),
                        durationMs = sheetTarget.durationMs,
                        completed = !sheetTarget.completed,
                    )
                }
            },
        )
    }
}

@Composable
private fun DetailsHeroHeader(
    anime: Details,
    artwork: Artwork?,
    inWatchlist: Boolean,
    onBack: () -> Unit,
    onToggleWatchlist: () -> Unit,
) {
    val palette = LocalStillPalette.current
    val screen = LocalConfiguration.current
    val isLandscape = screen.screenWidthDp > screen.screenHeightDp
    val heroHeight = if (isLandscape) {
        260.dp
    } else {
        (screen.screenHeightDp * 0.48f).dp.coerceIn(320.dp, 440.dp)
    }

    var bannerFailed by remember(anime.bannerImage) { mutableStateOf(false) }
    val safeBanner = anime.bannerImage?.takeIf { !bannerFailed && it.startsWith("https://") }
    val coverUrl = anime.coverImage?.best()
    val backdropUrl = artwork?.backdrop ?: safeBanner ?: coverUrl

    Box(
        Modifier
            .stillSharedPoster(anime.id.toLong())
            .fillMaxWidth()
            .height(heroHeight),
    ) {
        if (backdropUrl != null) {
            LayeredArtwork(
                base = safeBanner ?: coverUrl,
                enhancement = artwork?.backdrop,
                modifier = Modifier.fillMaxSize(),
                baseScale = ContentScale.Crop,
                baseAlignment = Alignment.Center,
                onBaseError = { if (safeBanner != null) bannerFailed = true },
            )
        } else {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            0f to palette.surfaceHighest,
                            1f to palette.background,
                        ),
                    ),
            )
        }

        // Subtle top scrim for icon legibility + smooth bottom dissolve into page background.
        Box(
            Modifier
                .matchParentSize()
                .background(
                    Brush.verticalGradient(
                        0f to Color(0x8A0B1012),
                        0.28f to Color(0x140B1012),
                        0.58f to palette.background.copy(alpha = 0.35f),
                        0.82f to palette.background.copy(alpha = 0.84f),
                        1f to palette.background,
                    ),
                ),
        )

        Row(
            Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .displayCutoutPadding()
                .padding(horizontal = 16.dp, vertical = 10.dp)
                .align(Alignment.TopCenter),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AlphaAction(AlphaIcon.Back, "Back", onBack)
            StillIconButton(
                description = if (inWatchlist) "Remove from watchlist" else "Add to watchlist",
                onClick = onToggleWatchlist,
                containerColor = if (inWatchlist) palette.accent else palette.surfaceHigh.copy(alpha = 0.72f),
                haptic = true,
            ) {
                StillIcon(
                    icon = if (inWatchlist) AlphaIcon.Bookmark else AlphaIcon.BookmarkBorder,
                    tint = if (inWatchlist) palette.onAccent else palette.ink,
                    filled = inWatchlist,
                    modifier = Modifier.size(20.dp),
                )
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.BottomCenter)
                .padding(horizontal = 24.dp, vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val excludedDetailsUrls = remember(artwork, anime.bannerImage, anime.coverImage) {
                listOfNotNull(
                    artwork?.backdrop,
                    artwork?.poster,
                    anime.bannerImage,
                    anime.coverImage?.extraLarge,
                    anime.coverImage?.large,
                    anime.coverImage?.medium,
                )
            }
            HeroTitle(
                title = anime.title.display(),
                animeId = anime.id.toLong(),
                logoModifier = Modifier.fillMaxWidth(0.78f).height(64.dp),
                contentAlignment = Alignment.BottomCenter,
                excludedSeriesUrls = excludedDetailsUrls,
            ) { title ->
                BasicText(
                    text = title,
                    style = TextStyle(
                        fontFamily = StillTitleFont,
                        color = palette.ink,
                        fontSize = if (isLandscape) 25.sp else 29.sp,
                        lineHeight = if (isLandscape) 30.sp else 34.sp,
                        fontWeight = FontWeight.ExtraBold,
                        letterSpacing = (-1.1).sp,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    ),
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            StillAnimeMetadataBadgeGroup(
                averageScore = anime.averageScore?.toInt(),
                format = anime.format,
                year = anime.seasonYear?.toInt() ?: anime.startDate.year?.toInt(),
                episodes = anime.episodes?.toInt(),
                status = anime.status,
            )
        }
    }
}

@Composable
private fun DetailsActionDock(
    availability: ProviderAnimeAvailability,
    firstPlayableEpisodeNumber: Int?,
    resumeEpisodeNumber: Int?,
    inWatchlist: Boolean,
    trailerUrl: String?,
    onWatch: () -> Unit,
    onRetryAvailability: () -> Unit,
    onToggleWatchlist: () -> Unit,
    onOpenTrailer: (String) -> Unit,
) {
    val palette = LocalStillPalette.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val primaryAction = when (availability.status) {
                PlaybackAvailabilityStatus.Loading -> Triple(
                    "Loading episodes…",
                    AlphaIcon.Schedule,
                    null as (() -> Unit)?,
                )
                PlaybackAvailabilityStatus.Available -> {
                    val watchLabel = when {
                        resumeEpisodeNumber != null -> "Resume E$resumeEpisodeNumber"
                        availability.isMovieOrSingle -> "Watch movie"
                        firstPlayableEpisodeNumber != null -> "Watch E$firstPlayableEpisodeNumber"
                        else -> "Watch"
                    }
                    Triple(watchLabel, AlphaIcon.Play, onWatch)
                }
                PlaybackAvailabilityStatus.RetryableError -> Triple(
                    "Retry episodes",
                    AlphaIcon.Refresh,
                    onRetryAvailability,
                )
                PlaybackAvailabilityStatus.NotYetAired -> Triple(
                    "Not yet aired",
                    AlphaIcon.Schedule,
                    null,
                )
                PlaybackAvailabilityStatus.Unavailable -> Triple(
                    if (!availability.hasEnabledExtensions) "No extensions" else "Currently unavailable",
                    AlphaIcon.Info,
                    null,
                )
            }
            val isPrimaryAccent = availability.status == PlaybackAvailabilityStatus.Available
            val isActionable = primaryAction.third != null
            val motionEnabled = LocalStillMotionEnabled.current
            val primaryColorSpec = if (motionEnabled) MaterialTheme.motionScheme.fastEffectsSpec<Color>() else tween(0)
            val primarySpatialFloat = MaterialTheme.motionScheme.fastSpatialSpec<Float>()
            val primaryEffectsFloat = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
            val primaryBg by animateColorAsState(
                targetValue = if (isPrimaryAccent) palette.accent else palette.surfaceHigh,
                animationSpec = primaryColorSpec,
                label = "Details primary action bg",
            )
            val primaryFg by animateColorAsState(
                targetValue = when {
                    isPrimaryAccent -> palette.onAccent
                    isActionable -> palette.ink
                    else -> palette.muted
                },
                animationSpec = primaryColorSpec,
                label = "Details primary action fg",
            )
            val primaryInteraction = remember { MutableInteractionSource() }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .pressMorph(
                        interactionSource = primaryInteraction,
                        restingCorner = 24.dp,
                        pressedScale = if (isActionable) 0.965f else 1f,
                    )
                    .clip(CircleShape)
                    .background(primaryBg)
                    .then(
                        if (isActionable) {
                            Modifier.clickable(
                                interactionSource = primaryInteraction,
                                indication = null,
                                role = Role.Button,
                                onClick = { primaryAction.third?.invoke() },
                            )
                        } else {
                            Modifier
                        },
                    )
                    .padding(horizontal = 16.dp),
                contentAlignment = Alignment.Center,
            ) {
                AnimatedContent(
                    targetState = availability.status to primaryAction,
                    transitionSpec = {
                        if (!motionEnabled) {
                            EnterTransition.None togetherWith ExitTransition.None
                        } else {
                            (fadeIn(primaryEffectsFloat) + scaleIn(primarySpatialFloat, initialScale = 0.94f)) togetherWith
                                fadeOut(primaryEffectsFloat)
                        }
                    },
                    label = "Details primary action content",
                ) { (status, action) ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                    ) {
                        StillIcon(
                            icon = action.second,
                            tint = primaryFg,
                            filled = status == PlaybackAvailabilityStatus.Available,
                            modifier = Modifier.size(18.dp),
                        )
                        BasicText(
                            text = action.first,
                            style = TextStyle(
                                fontFamily = StillTitleFont,
                                color = primaryFg,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold,
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            StillChip(
                label = if (inWatchlist) "Saved" else "Watchlist",
                selected = inWatchlist,
                onClick = onToggleWatchlist,
            )

            if (trailerUrl != null) {
                StillIconButton(
                    description = "Watch trailer",
                    onClick = { onOpenTrailer(trailerUrl) },
                    containerColor = palette.secondaryButton,
                    haptic = true,
                ) {
                    StillIcon(AlphaIcon.Movie, palette.ink, Modifier.size(19.dp))
                }
            }
        }
    }
}

@Composable
private fun DockStatusPill(
    label: String,
    icon: AlphaIcon,
    modifier: Modifier = Modifier,
) {
    val palette = LocalStillPalette.current
    val shape = RoundedCornerShape(percent = 50)
    Row(
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(shape)
            .background(palette.surfaceHigh)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
    ) {
        StillIcon(icon, palette.muted, Modifier.size(17.dp))
        BasicText(
            text = label,
            style = TextStyle(fontFamily = StillTitleFont, color = palette.muted, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun AiringCountdownBanner(
    episodeNumber: Int,
    airingAtSeconds: Long,
    modifier: Modifier = Modifier,
) {
    val palette = LocalStillPalette.current
    val formattedDate = remember(airingAtSeconds) {
        Instant.ofEpochSecond(airingAtSeconds)
            .atZone(ZoneId.systemDefault())
            .format(DateTimeFormatter.ofPattern("EEE, MMM d · HH:mm"))
    }
    val relativeCountdown = remember(airingAtSeconds) {
        val diffSeconds = airingAtSeconds - (System.currentTimeMillis() / 1000L)
        if (diffSeconds <= 0L) {
            null
        } else {
            val days = diffSeconds / 86_400L
            val hours = (diffSeconds % 86_400L) / 3_600L
            val mins = (diffSeconds % 3_600L) / 60L
            when {
                days > 0L -> "in ${days}d ${hours}h"
                hours > 0L -> "in ${hours}h ${mins}m"
                else -> "in ${mins.coerceAtLeast(1)}m"
            }
        }
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .background(palette.accentDim)
            .border(1.dp, palette.accent.copy(alpha = 0.25f), RoundedCornerShape(22.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            Modifier.size(36.dp).background(palette.accent.copy(alpha = 0.16f), RoundedCornerShape(12.dp)),
            contentAlignment = Alignment.Center,
        ) {
            StillIcon(AlphaIcon.Schedule, palette.accent, Modifier.size(18.dp))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            BasicText(
                text = if (relativeCountdown != null) {
                    "Episode $episodeNumber airs $relativeCountdown"
                } else {
                    "Episode $episodeNumber airing"
                },
                style = TextStyle(
                    fontFamily = StillTitleFont,
                    color = palette.ink,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    fontFeatureSettings = "tnum",
                ),
            )
            BasicText(
                text = formattedDate,
                style = TextStyle(
                    fontFamily = StillTitleFont,
                    color = palette.muted,
                    fontSize = 12.sp,
                    fontFeatureSettings = "tnum",
                ),
            )
        }
    }
}

@Composable
private fun DetailsInfoSummaryCard(
    anime: Details,
    modifier: Modifier = Modifier,
) {
    val palette = LocalStillPalette.current
    val rows = buildList {
        formatDisplayFormat(anime.format)?.let { add("Format" to it) }
        formatDisplayStatus(anime.status)?.let { add("Status" to it) }
        val seasonLabel = listOfNotNull(
            anime.season?.name?.lowercase(Locale.US)?.replaceFirstChar { it.uppercase() },
            anime.seasonYear?.toString(),
        ).joinToString(" ")
        if (seasonLabel.isNotBlank()) add("Season" to seasonLabel)
        anime.episodes?.let { add("Episodes" to it.toString()) }
        anime.duration?.let { add("Episode length" to "$it min") }
        val studios = anime.studios.filter { it.isNotBlank() }.joinToString(", ")
        if (studios.isNotEmpty()) add("Studios" to studios)
    }
    if (rows.isEmpty()) return
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .background(palette.surfaceHigh)
            .padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
        rows.forEachIndexed { idx, (key, value) ->
            Row(
                Modifier.fillMaxWidth().padding(vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top,
            ) {
                BasicText(
                    text = key,
                    style = TextStyle(fontFamily = StillTitleFont, color = palette.muted, fontSize = 13.sp, fontWeight = FontWeight.Medium),
                )
                Spacer(Modifier.width(16.dp))
                BasicText(
                    text = value,
                    style = TextStyle(
                        fontFamily = StillTitleFont,
                        color = palette.ink,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        fontFeatureSettings = "tnum",
                        textAlign = TextAlign.End,
                    ),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (idx < rows.lastIndex) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(1.dp)
                        .background(palette.border.copy(alpha = 0.55f)),
                )
            }
        }
    }
}

@Composable
private fun RelatedAnimeCard(
    related: RelatedAnime,
    index: Int = 0,
    count: Int = 1,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalStillPalette.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val relationLabel = formatRelationLabel(related.relationType, related.format)
    val isCoreRelation = related.relationType == "SEQUEL" || related.relationType == "PREQUEL"
    val rowShape = stillGroupedItemShape(index, count, pressed)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 1.5.dp)
            .stillSpringPress(interaction, pressedScale = 0.98f)
            .clip(rowShape)
            .background(if (pressed) palette.surfaceHighest else palette.surfaceHigh)
            .clickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(10.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Poster(
            url = related.coverImage?.forWidth(140),
            modifier = Modifier
                .size(54.dp, 78.dp),
        )
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            if (relationLabel != null) {
                Box(
                    Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (isCoreRelation) palette.accentDim else palette.surfaceHighest)
                        .padding(horizontal = 7.dp, vertical = 2.dp),
                ) {
                    BasicText(
                        text = relationLabel,
                        style = TextStyle(
                            fontFamily = StillTitleFont,
                            color = if (isCoreRelation) palette.accent else palette.muted,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Bold,
                        ),
                    )
                }
            }
            Label(related.title.display(), maxLines = 2, size = 14, weight = FontWeight.Bold)
            val meta = listOfNotNull(
                formatDisplayFormat(related.format),
                related.startDate.year?.toString(),
            ).joinToString(" · ")
            if (meta.isNotEmpty()) Label(meta, size = 12, muted = true, maxLines = 1)
        }
        StillIcon(AlphaIcon.Right, palette.muted, Modifier.size(18.dp))
    }
}

private fun resolveTrailerUrl(trailer: TrailerInfo?): String? {
    if (trailer == null) return null
    val id = trailer.id.trim().takeIf { it.isNotEmpty() } ?: return null
    return when (trailer.site.trim().lowercase(Locale.US)) {
        "youtube" -> "https://www.youtube.com/watch?v=$id"
        "dailymotion" -> "https://www.dailymotion.com/video/$id"
        else -> null
    }
}

private fun formatDisplayFormat(raw: String?): String? = when (raw?.trim()?.uppercase(Locale.US)) {
    null, "" -> null
    "TV" -> "TV"
    "TV_SHORT" -> "TV Short"
    "MOVIE" -> "Movie"
    "SPECIAL" -> "Special"
    "OVA" -> "OVA"
    "ONA" -> "ONA"
    "MUSIC" -> "Music"
    else -> raw.replace('_', ' ')
}

private fun formatDisplayStatus(raw: String?): String? = when (raw?.trim()?.uppercase(Locale.US)) {
    null, "" -> null
    "FINISHED" -> "Finished"
    "RELEASING" -> "Airing"
    "NOT_YET_RELEASED" -> "Upcoming"
    "CANCELLED" -> "Cancelled"
    "HIATUS" -> "Hiatus"
    else -> raw.replace('_', ' ')
}

private fun formatRelationLabel(relationType: String?, format: String?): String? {
    if (format?.equals("MOVIE", ignoreCase = true) == true && relationType != "PREQUEL" && relationType != "SEQUEL") {
        return "Movie"
    }
    if (format?.equals("SPECIAL", ignoreCase = true) == true && relationType != "PREQUEL" && relationType != "SEQUEL") {
        return "Special"
    }
    return when (relationType?.trim()?.uppercase(Locale.US)) {
        "SEQUEL" -> "Sequel"
        "PREQUEL" -> "Prequel"
        "SIDE_STORY" -> "Side Story"
        "SPIN_OFF" -> "Spin-off"
        "ALTERNATIVE" -> "Alternative"
        "SUMMARY" -> "Summary"
        "PARENT" -> "Parent Story"
        else -> formatDisplayFormat(format)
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
private fun AlphaAction(glyph: AlphaIcon, description: String, onClick: () -> Unit) {
    val palette = LocalStillPalette.current
    StillIconButton(description = description, onClick = onClick) {
        StillIcon(glyph, palette.ink, Modifier.size(20.dp))
    }
}

private fun CoverImage.best(): String? =
    listOf(extraLarge, large, medium).firstOrNull { it?.startsWith("https://") == true }

private fun CoverImage.forWidth(pixels: Int): String? = when {
    pixels <= 120 -> listOf(medium, large, extraLarge).firstOrNull { it?.startsWith("https://") == true }
    pixels <= 230 -> listOf(large, extraLarge, medium).firstOrNull { it?.startsWith("https://") == true }
    else -> best()
}?.takeIf(String::isNotBlank)

@Composable
private fun Poster(url: String?, modifier: Modifier, enhancement: String? = null) {
    val palette = LocalStillPalette.current
    LayeredArtwork(
        base = url,
        enhancement = enhancement,
        modifier = modifier
            .clip(RoundedCornerShape(StillSpacing.posterRadius))
            .background(palette.surfaceHigh),
    )
}

@Composable
internal fun HeroTitle(
    title: String,
    animeId: Long?,
    logoModifier: Modifier,
    surface: TitleArtworkSurface = TitleArtworkSurface.Hero,
    contentAlignment: Alignment = Alignment.BottomStart,
    excludedSeriesUrls: Collection<String> = emptyList(),
    textTitle: @Composable (String) -> Unit,
) {
    val mode = LocalStillThemeConfig.current.titleArtworkMode
    val repository = LocalTitleLogos.current
    // Component-level restriction: title logos are only rendered in Home and Details heroes.
    val eligible = surface == TitleArtworkSurface.Hero && mode.usesLogo(surface) && animeId != null
    val rawLogoUrl = if (eligible && animeId != null) repository?.visible(animeId) else null
    val logoUrl = remember(rawLogoUrl, excludedSeriesUrls) {
        rawLogoUrl?.takeIf { isLikelyTitleLogoUrl(it, excludedSeriesUrls) }
    }
    var loaded by remember(logoUrl) { mutableStateOf(false) }
    var attempt by remember(logoUrl) { mutableIntStateOf(0) }
    var failed by remember(logoUrl) { mutableStateOf(false) }
    LaunchedEffect(logoUrl, failed, attempt) {
        if (failed && attempt == 0) {
            delay(2_000)
            attempt++
        }
    }
    Box(
        Modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = title },
        contentAlignment = contentAlignment,
    ) {
        Box(Modifier.graphicsLayer { alpha = if (loaded) 0f else 1f }) { textTitle(title) }
        if (eligible) {
            Box(logoModifier.clipToBounds(), contentAlignment = contentAlignment) {
                if (logoUrl != null) {
                    val context = LocalContext.current
                    key(logoUrl, attempt) {
                        AsyncImage(
                            model = remember(context, logoUrl) { ImageRequest.Builder(context).data(logoUrl).build() },
                            contentDescription = null,
                            modifier = Modifier.matchParentSize().graphicsLayer { alpha = if (loaded) 1f else 0f },
                            contentScale = ContentScale.Fit,
                            alignment = contentAlignment,
                            onSuccess = { loaded = true },
                            onError = { error ->
                                loaded = false
                                failed = error.result.throwable is java.io.IOException
                                val problem = if (failed) "transport" else "decode"
                                android.util.Log.d("StillTitleLogo", "image failed: $problem")
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun HomeHeroArtwork(candidates: List<HeroArtworkCandidate>, repository: VisiblePosters) {
    val palette = LocalStillPalette.current
    val context = LocalContext.current
    val failed = remember(repository) { mutableStateMapOf<String, Boolean>() }
    val current = candidates.firstOrNull { failed[it.url] != true }
    var loaded by remember(repository, current) { mutableStateOf(false) }
    Box(
        Modifier.fillMaxSize().background(
            Brush.verticalGradient(0f to palette.surfaceHighest, 1f to palette.background),
        ),
    ) {
        if (current != null) {
            val model = remember(context, current.url) {
                // AsyncImage supplies the measured stage bounds to Coil.
                ImageRequest.Builder(context).data(current.url).crossfade(160).build()
            }
            val anilist = current.kind == HeroArtworkKind.AniListBanner || current.kind == HeroArtworkKind.AniListCover
            AsyncImage(
                model = model,
                contentDescription = null,
                modifier = Modifier.matchParentSize().then(
                    if (loaded && anilist) Modifier.testTag("anilist_artwork_loaded") else Modifier,
                ),
                contentScale = ContentScale.Crop,
                alignment = Alignment.TopCenter,
                onSuccess = { loaded = true },
                onError = {
                    failed[current.url] = true
                    android.util.Log.d("StillArtwork", "hero image load failed: ${current.kind.name}")
                },
            )
        }
    }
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
            modifier = Modifier
                .matchParentSize()
                .graphicsLayer { alpha = if (enhancedLoaded) 1f else 0f },
            contentScale = ContentScale.Crop,
            alignment = baseAlignment,
            onSuccess = { enhancedLoaded = true },
            onError = { enhancedLoaded = false },
        )
    }
}

@Composable
private fun Action(text: String, action: () -> Unit) {
    val palette = LocalStillPalette.current
    BasicText(
        text = text,
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .clickable(role = Role.Button, onClick = action)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        style = TextStyle(color = palette.accent, fontSize = 13.sp, fontWeight = FontWeight.Medium),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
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
    val palette = LocalStillPalette.current
    BasicText(
        text,
        modifier,
        style = TextStyle(
            color = if (muted) palette.muted else palette.ink,
            fontSize = size.sp,
            lineHeight = (size * 1.35f).sp,
            fontFamily = StillTitleFont,
            fontWeight = weight,
        ),
        maxLines = maxLines,
        softWrap = maxLines > 1,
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

internal fun allowsSpeculativeProviderNetwork(context: Context): Boolean {
    val connectivity = context.getSystemService(android.net.ConnectivityManager::class.java) ?: return false
    val network = connectivity.activeNetwork ?: return false
    val capabilities = connectivity.getNetworkCapabilities(network) ?: return false
    val power = context.getSystemService(android.os.PowerManager::class.java) ?: return false
    val activity = context.getSystemService(android.app.ActivityManager::class.java) ?: return false
    val memory = android.app.ActivityManager.MemoryInfo().also(activity::getMemoryInfo)
    return capabilities.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED) &&
        !connectivity.isActiveNetworkMetered && !power.isPowerSaveMode &&
        !activity.isLowRamDevice && !memory.lowMemory &&
        (android.os.Build.VERSION.SDK_INT < 29 ||
            power.currentThermalStatus < android.os.PowerManager.THERMAL_STATUS_MODERATE)
}
