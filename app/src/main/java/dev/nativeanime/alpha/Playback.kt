package dev.nativeanime.alpha

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.media.AudioAttributes as AndroidAudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.util.Log
import android.view.WindowManager
import android.view.accessibility.AccessibilityManager
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableLongState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackGroup
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import okhttp3.OkHttpClient
import okhttp3.HttpUrl.Companion.toHttpUrl
import uniffi.native_anime_core.CatalogException
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy.LoadErrorInfo
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

internal data class AniKotoEpisodeRef(val seriesId: UInt, val episodeId: UInt)

internal data class ExternalPlaybackSubtitle(
    val uri: Uri,
    val language: String,
    val label: String,
    val isDefault: Boolean,
)

internal data class PlayableEpisode(
    val key: String,
    val title: String,
    val uri: Uri,
    val subtitle: Uri? = null,
    val animeId: Long? = null,
    val number: Int = 1,
    val jpTitle: String? = null,
    val thumbnailUrl: String? = null,
    val durationMs: Long? = null,
    val releaseLabel: String? = null,
    val hasSub: Boolean = true,
    val hasDub: Boolean = false,
    val headers: Map<String, String> = emptyMap(),
    val providerEpisode: AniKotoEpisodeRef? = null,
    val providerAudio: String? = null,
    val mimeType: String? = null,
    val externalSubtitles: List<ExternalPlaybackSubtitle> = emptyList(),
    val extensionProviderId: String? = null,
    val availableSources: List<ExtensionSourceOption> = emptyList(),
)

private val playbackHttpClient by lazy {
    OkHttpClient.Builder().followSslRedirects(false).build()
}

@OptIn(UnstableApi::class)
private fun resolvedMediaDataSource(context: Context, episode: PlayableEpisode): DefaultDataSource.Factory {
    if (episode.providerEpisode == null && episode.extensionProviderId == null) {
        return DefaultDataSource.Factory(context)
    }
    val media = episode.uri.toString().toHttpUrl()
    val client = playbackHttpClient.newBuilder().addInterceptor { chain ->
        if (!chain.request().url.isHttps) throw java.io.IOException("Playback requires HTTPS")
        chain.proceed(chain.request())
    }.addNetworkInterceptor { chain ->
        val request = chain.request()
        val url = request.url
        val builder = request.newBuilder()
        if (url.scheme == media.scheme && url.host == media.host && url.port == media.port) {
            episode.headers.forEach { (name, value) -> builder.header(name, value) }
        }
        chain.proceed(builder.build())
    }.build()
    return DefaultDataSource.Factory(context, OkHttpDataSource.Factory(client))
}

private fun subtitleMimeType(uri: Uri): String? = when (uri.lastPathSegment?.substringAfterLast('.')?.lowercase()) {
    "vtt" -> MimeTypes.TEXT_VTT
    "srt" -> MimeTypes.APPLICATION_SUBRIP
    "ass", "ssa" -> MimeTypes.TEXT_SSA
    "ttml" -> MimeTypes.APPLICATION_TTML
    else -> null
}

internal val TEST_EPISODES = (1..2).map { index ->
    PlayableEpisode(
        key = "fixture-$index",
        title = "Synthetic episode $index",
        uri = Uri.parse("asset:///playback/episode-$index.mp4"),
        subtitle = Uri.parse("asset:///playback/episode-$index.vtt"),
        number = index,
    )
}

@OptIn(UnstableApi::class)
private class PlaybackSurface {
    var view: PlayerView? = null
}

private class Media3TrackHandle(
    val trackType: Int,
    val trackGroup: TrackGroup,
    val trackIndex: Int,
    val language: String?,
)

private class Media3QualityHandle(
    val trackGroup: TrackGroup,
    val trackIndex: Int,
    val label: String,
)

@OptIn(UnstableApi::class)
private class Media3PlayerTransport(
    initialSpeed: Float,
    initialTextDisabled: Boolean,
) : PlayerTransport {
    override var snapshot by mutableStateOf(
        PlayerPlaybackSnapshot(
            speed = initialSpeed,
            textDisabled = initialTextDisabled,
            engine = PlayerEngineKind.Media3,
        ),
    )
        private set

    override val positionMs: MutableLongState = mutableLongStateOf(0L)
    override val bufferedPositionMs: MutableLongState = mutableLongStateOf(0L)

    var onResolveRetry: (() -> Unit)? = null
    var onSpeedChanged: (Float) -> Unit = {}
    var onTrackPreferencesChanged: (preferAudio: String?, preferText: String?, textDisabled: Boolean) -> Unit =
        { _, _, _ -> }
    var onQualityPreferenceChanged: (String) -> Unit = {}

    private var engine: ExoPlayer? = null
    private var rawTracks: Tracks = Tracks.EMPTY
    private var trackHandles: Map<String, Media3TrackHandle> = emptyMap()
    private var qualityHandles: Map<String, Media3QualityHandle> = emptyMap()
    private var preferAudio: String? = null
    private var preferText: String? = null
    private var textDisabled: Boolean = initialTextDisabled
    private var selectedQualityId: String? = null

    fun attach(
        player: ExoPlayer?,
        speed: Float,
        preferAudio: String?,
        preferText: String?,
        textDisabled: Boolean,
    ) {
        this.engine = player
        this.preferAudio = preferAudio
        this.preferText = preferText
        this.textDisabled = textDisabled
        if (player == null) {
            rawTracks = Tracks.EMPTY
            trackHandles = emptyMap()
            qualityHandles = emptyMap()
        }
        snapshot = snapshot.copy(
            speed = speed,
            textDisabled = textDisabled,
            engine = PlayerEngineKind.Media3,
        )
    }

    fun resetForEpisode(
        initialPositionMs: Long,
        speed: Float,
        preferAudio: String?,
        preferText: String?,
        textDisabled: Boolean,
    ) {
        this.preferAudio = preferAudio
        this.preferText = preferText
        this.textDisabled = textDisabled
        this.selectedQualityId = null
        positionMs.longValue = initialPositionMs
        bufferedPositionMs.longValue = initialPositionMs
        rawTracks = Tracks.EMPTY
        trackHandles = emptyMap()
        qualityHandles = emptyMap()
        snapshot = PlayerPlaybackSnapshot(
            speed = speed,
            textDisabled = textDisabled,
            engine = PlayerEngineKind.Media3,
            loadingStage = "Opening stream",
        )
    }

    fun updateState(state: PlayerPlaybackState, loadingStage: String? = snapshot.loadingStage) {
        val stage = when (state) {
            PlayerPlaybackState.Ready, PlayerPlaybackState.Ended -> null
            PlayerPlaybackState.Buffering -> loadingStage ?: "Buffering"
            PlayerPlaybackState.Idle -> null
        }
        snapshot = snapshot.copy(state = state, loadingStage = stage)
    }

    fun updatePlaying(isPlaying: Boolean) {
        snapshot = snapshot.copy(isPlaying = isPlaying)
    }

    fun updateTimeline(durationMs: Long, seekable: Boolean) {
        snapshot = snapshot.copy(durationMs = durationMs.coerceAtLeast(0L), seekable = seekable)
    }

    fun updateFirstFrame() {
        snapshot = snapshot.copy(firstFrameRendered = true, loadingStage = null)
    }

    fun updateCaptionReceived() {
        if (!snapshot.captionReceived) {
            snapshot = snapshot.copy(captionReceived = true)
        }
    }

    fun updateDecoder(decoderName: String) {
        snapshot = snapshot.copy(decoderName = decoderName)
    }

    fun updateError(
        message: String?,
        errorKind: PlayerErrorKind = PlayerErrorKind.None,
        fallbackAvailable: Boolean = false,
        fallbackEligible: Boolean = fallbackAvailable,
    ) {
        snapshot = snapshot.copy(
            errorMessage = message,
            errorKind = errorKind,
            fallbackAvailable = fallbackAvailable,
            isFallbackEligible = fallbackEligible,
            loadingStage = null,
        )
    }

    fun updateTracks(tracks: Tracks) {
        rawTracks = tracks
        rebuildTracks()
    }

    private fun rebuildTracks() {
        val handles = LinkedHashMap<String, Media3TrackHandle>()
        val options = ArrayList<PlayerTrackOption>()
        val qHandles = LinkedHashMap<String, Media3QualityHandle>()
        val qCandidates = ArrayList<Triple<String, PlayerQualityOption, Media3QualityHandle>>()

        rawTracks.groups.forEachIndexed { groupIndex, group ->
            when (group.type) {
                C.TRACK_TYPE_AUDIO, C.TRACK_TYPE_TEXT -> {
                    val kind = if (group.type == C.TRACK_TYPE_AUDIO) {
                        PlayerTrackKind.Audio
                    } else {
                        PlayerTrackKind.Text
                    }
                    repeat(group.length) { trackIndex ->
                        if (!group.isTrackSupported(trackIndex)) return@repeat
                        val format = group.getTrackFormat(trackIndex)
                        val id = "${kind.name}:$groupIndex:$trackIndex"
                        val label = format.label?.takeIf { it.isNotBlank() }
                            ?: format.language?.takeIf { it.isNotBlank() }
                            ?: "Track ${trackIndex + 1}"
                        val selected = when (kind) {
                            PlayerTrackKind.Audio -> group.isTrackSelected(trackIndex)
                            PlayerTrackKind.Text -> !textDisabled && group.isTrackSelected(trackIndex)
                        }
                        handles[id] = Media3TrackHandle(
                            trackType = group.type,
                            trackGroup = group.mediaTrackGroup,
                            trackIndex = trackIndex,
                            language = format.language,
                        )
                        options += PlayerTrackOption(
                            id = id,
                            kind = kind,
                            label = label,
                            language = format.language,
                            selected = selected,
                        )
                    }
                }
                C.TRACK_TYPE_VIDEO -> {
                    repeat(group.length) { trackIndex ->
                        if (!group.isTrackSupported(trackIndex)) return@repeat
                        val format = group.getTrackFormat(trackIndex)
                        val height = format.height.coerceAtLeast(0)
                        val bitrate = format.bitrate.coerceAtLeast(0)
                        if (height <= 0 && bitrate <= 0) return@repeat
                        val id = "video:$groupIndex:$trackIndex"
                        val label = if (height > 0) {
                            "${height}p"
                        } else {
                            "${(bitrate / 1000).coerceAtLeast(1)} kbps"
                        }
                        val opt = PlayerQualityOption(
                            id = id,
                            label = label,
                            heightPx = height,
                            bitrateBps = bitrate,
                            selected = selectedQualityId == id,
                        )
                        val handle = Media3QualityHandle(
                            trackGroup = group.mediaTrackGroup,
                            trackIndex = trackIndex,
                            label = label,
                        )
                        qCandidates += Triple(id, opt, handle)
                    }
                }
            }
        }

        val sortedQualities = qCandidates
            .sortedWith(
                compareByDescending<Triple<String, PlayerQualityOption, Media3QualityHandle>> { it.second.heightPx }
                    .thenByDescending { it.second.bitrateBps },
            )
            .distinctBy { it.second.label to it.second.bitrateBps }

        val qualityOptions = sortedQualities.map { it.second }
        sortedQualities.forEach { (id, _, handle) -> qHandles[id] = handle }

        val activeQualityLabel = qualityOptions.firstOrNull { it.selected }?.label

        trackHandles = handles
        qualityHandles = qHandles
        snapshot = snapshot.copy(
            tracks = options,
            textDisabled = textDisabled,
            qualityOptions = qualityOptions,
            activeQualityLabel = activeQualityLabel,
        )
    }

    override fun play() {
        val active = engine ?: return
        if (active.playbackState == Player.STATE_ENDED) active.seekTo(0L)
        active.play()
    }

    override fun pause() {
        engine?.pause()
    }

    override fun togglePlayPause() {
        val active = engine ?: return
        if (active.isPlaying) {
            active.pause()
        } else {
            if (active.playbackState == Player.STATE_ENDED) active.seekTo(0L)
            active.play()
        }
    }

    override fun seekTo(positionMs: Long) {
        val active = engine ?: return
        if (!snapshot.seekable) return
        val target = clampSeekPosition(positionMs, snapshot.durationMs)
        active.seekTo(target)
        this.positionMs.longValue = target
    }

    override fun seekBy(deltaMs: Long) {
        val active = engine ?: return
        if (!snapshot.seekable) return
        val target = clampSeekPosition(active.currentPosition.coerceAtLeast(0L) + deltaMs, snapshot.durationMs)
        active.seekTo(target)
        this.positionMs.longValue = target
    }

    override fun setSpeed(speed: Float) {
        val safeSpeed = sanitizePlaybackSpeed(speed)
        snapshot = snapshot.copy(speed = safeSpeed)
        onSpeedChanged(safeSpeed)
        engine?.setPlaybackSpeed(safeSpeed)
    }

    override fun selectTrack(option: PlayerTrackOption) {
        val handle = trackHandles[option.id] ?: return
        when (option.kind) {
            PlayerTrackKind.Audio -> preferAudio = handle.language
            PlayerTrackKind.Text -> {
                preferText = handle.language
                textDisabled = false
            }
        }
        onTrackPreferencesChanged(preferAudio, preferText, textDisabled)
        engine?.let { active ->
            active.trackSelectionParameters = active.trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(handle.trackType, false)
                .setOverrideForType(TrackSelectionOverride(handle.trackGroup, handle.trackIndex))
                .build()
        }
        snapshot = snapshot.copy(
            textDisabled = textDisabled,
            tracks = snapshot.tracks.map { existing ->
                if (existing.kind == option.kind) existing.copy(selected = existing.id == option.id)
                else existing
            },
        )
    }

    override fun disableTextTracks() {
        textDisabled = true
        onTrackPreferencesChanged(preferAudio, preferText, true)
        engine?.let { active ->
            active.trackSelectionParameters = active.trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                .build()
        }
        snapshot = snapshot.copy(
            textDisabled = true,
            tracks = snapshot.tracks.map { existing ->
                if (existing.kind == PlayerTrackKind.Text) existing.copy(selected = false)
                else existing
            },
        )
    }

    override fun selectQuality(option: PlayerQualityOption) {
        val handle = qualityHandles[option.id] ?: return
        selectedQualityId = option.id
        engine?.let { active ->
            active.trackSelectionParameters = active.trackSelectionParameters.buildUpon()
                .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
                .setOverrideForType(TrackSelectionOverride(handle.trackGroup, handle.trackIndex))
                .build()
        }
        onQualityPreferenceChanged(option.label)
        snapshot = snapshot.copy(
            activeQualityLabel = handle.label,
            qualityOptions = snapshot.qualityOptions.map { it.copy(selected = it.id == option.id) },
        )
    }

    override fun selectAutoQuality() {
        selectedQualityId = null
        engine?.let { active ->
            active.trackSelectionParameters = active.trackSelectionParameters.buildUpon()
                .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
                .setMaxVideoSize(Int.MAX_VALUE, Int.MAX_VALUE)
                .build()
        }
        onQualityPreferenceChanged("auto")
        snapshot = snapshot.copy(
            activeQualityLabel = null,
            qualityOptions = snapshot.qualityOptions.map { it.copy(selected = false) },
        )
    }

    override fun retry() {
        onResolveRetry?.let { it(); return }
        snapshot = snapshot.copy(
            state = PlayerPlaybackState.Buffering,
            errorMessage = null,
            errorKind = PlayerErrorKind.None,
            firstFrameRendered = false,
            loadingStage = "Retrying stream",
        )
        engine?.prepare()
    }
}

internal object PlaybackErrorPolicy {
    fun isPermanentHttpStatus(responseCode: Int): Boolean =
        responseCode == 401 || responseCode == 403 || responseCode == 404 || responseCode == 410

    fun classifyErrorKind(
        errorCode: Int,
        httpStatus: Int? = null,
    ): PlayerErrorKind = when {
        httpStatus == 401 || httpStatus == 403 -> PlayerErrorKind.Unauthorized
        httpStatus == 404 || httpStatus == 410 -> PlayerErrorKind.Expired
        httpStatus == 429 -> PlayerErrorKind.Network
        errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
            errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ||
            errorCode == PlaybackException.ERROR_CODE_IO_UNSPECIFIED ||
            errorCode == PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE ||
            errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS -> PlayerErrorKind.Network
        errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED -> PlayerErrorKind.DecoderInit
        errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED ||
            errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES ||
            errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED ||
            errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED -> PlayerErrorKind.UnsupportedFormat
        else -> PlayerErrorKind.Unknown
    }

    fun classifyErrorMessage(
        errorCode: Int,
        httpStatus: Int? = null,
        fallbackAvailable: Boolean = false,
    ): String = when {
        httpStatus == 401 || httpStatus == 403 -> "Playback authorization failed."
        httpStatus == 404 || httpStatus == 410 -> "This stream is no longer available."
        httpStatus == 429 -> "Too many requests. Please try again shortly."
        errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
            errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ||
            errorCode == PlaybackException.ERROR_CODE_IO_UNSPECIFIED ||
            errorCode == PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE ->
            "Connection interrupted. Retry playback."
        errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS ->
            "Stream request failed. Retry playback."
        errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ||
            errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED ||
            errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES ||
            errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED ||
            errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED ->
            if (fallbackAvailable) "Decoder error. Compatibility player available."
            else "This video cannot be played on this device."
        errorCode == PlaybackException.ERROR_CODE_DRM_SCHEME_UNSUPPORTED ||
            errorCode == PlaybackException.ERROR_CODE_DRM_PROVISIONING_FAILED ||
            errorCode == PlaybackException.ERROR_CODE_DRM_CONTENT_ERROR ||
            errorCode == PlaybackException.ERROR_CODE_DRM_LICENSE_ACQUISITION_FAILED ||
            errorCode == PlaybackException.ERROR_CODE_DRM_DISALLOWED_OPERATION ||
            errorCode == PlaybackException.ERROR_CODE_DRM_SYSTEM_ERROR ||
            errorCode == PlaybackException.ERROR_CODE_DRM_DEVICE_REVOKED ||
            errorCode == PlaybackException.ERROR_CODE_DRM_LICENSE_EXPIRED ->
            "Protected media is not supported."
        else -> "Playback is currently unavailable. Please try again later."
    }
}

internal object PlaybackEngineSelector {
    fun resolveInitialEngine(
        preference: PlayerEnginePreference,
        mpvAvailable: Boolean,
    ): PlayerEngineKind = when (preference) {
        PlayerEnginePreference.Auto, PlayerEnginePreference.Media3 -> PlayerEngineKind.Media3
        PlayerEnginePreference.LibMpv -> if (mpvAvailable) PlayerEngineKind.LibMpv else PlayerEngineKind.Media3
    }
}

@OptIn(UnstableApi::class)
private fun PlayerFitMode.toResizeMode(): Int = when (this) {
    PlayerFitMode.Fit -> AspectRatioFrameLayout.RESIZE_MODE_FIT
    PlayerFitMode.Crop -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
    PlayerFitMode.Stretch -> AspectRatioFrameLayout.RESIZE_MODE_FILL
}

@OptIn(UnstableApi::class)
private fun SubtitleStyleConfig.toCaptionStyleCompat(): CaptionStyleCompat {
    val edgeType = when (edge) {
        SubtitleEdgePreset.DropShadow -> CaptionStyleCompat.EDGE_TYPE_DROP_SHADOW
        SubtitleEdgePreset.Outline -> CaptionStyleCompat.EDGE_TYPE_OUTLINE
        SubtitleEdgePreset.BackgroundBox, SubtitleEdgePreset.None -> CaptionStyleCompat.EDGE_TYPE_NONE
    }
    val bgColor = if (edge == SubtitleEdgePreset.BackgroundBox) {
        0x99000000.toInt()
    } else {
        android.graphics.Color.TRANSPARENT
    }
    val edgeColor = when (edge) {
        SubtitleEdgePreset.DropShadow, SubtitleEdgePreset.Outline -> android.graphics.Color.BLACK
        else -> android.graphics.Color.TRANSPARENT
    }
    return CaptionStyleCompat(
        color.argb,
        bgColor,
        android.graphics.Color.TRANSPARENT,
        edgeType,
        edgeColor,
        null,
    )
}

private fun Int.toPlayerPlaybackState(): PlayerPlaybackState = when (this) {
    Player.STATE_BUFFERING -> PlayerPlaybackState.Buffering
    Player.STATE_READY -> PlayerPlaybackState.Ready
    Player.STATE_ENDED -> PlayerPlaybackState.Ended
    else -> PlayerPlaybackState.Idle
}

@Composable
internal fun PlaybackScreen(episodes: List<PlayableEpisode>, close: () -> Unit) {
    val prefs = LocalStillPlaybackPreferences.current
    val request = remember(episodes, prefs.enginePreference) {
        PlaybackSessionRequest(
            animeId = episodes.firstOrNull()?.animeId ?: 0L,
            animeTitle = episodes.firstOrNull()?.title ?: "Playback",
            episodes = episodes,
            initialIndex = 0,
            enginePreference = prefs.enginePreference,
        )
    }
    PlaybackScreen(request = request, close = close)
}

@OptIn(UnstableApi::class)
@Composable
internal fun PlaybackScreen(request: PlaybackSessionRequest, titleLogo: String? = null, close: () -> Unit) {
    val episodes = request.episodes
    if (episodes.isEmpty()) {
        LaunchedEffect(Unit) { close() }
        return
    }

    val context = LocalContext.current
    val activity = context as? Activity
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val playbackPrefs = LocalStillPlaybackPreferences.current
    val themeConfig = LocalStillThemeConfig.current
    val database = remember(context.applicationContext) {
        StillDatabase.get(context.applicationContext)
    }
    val audioManager = remember(context) { context.getSystemService(AudioManager::class.java) }
    val accessibilityManager = remember(context) { context.getSystemService(AccessibilityManager::class.java) }
    val initialBrightness = remember(activity) {
        activity?.window?.attributes?.screenBrightness ?: WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
    }
    var currentBrightness by remember {
        mutableStateOf(
            if (initialBrightness in 0.05f..1f) initialBrightness else 0.5f,
        )
    }

    val progressVersion by StillDatabase.progressVersion.collectAsState()
    var savedProgress by remember(request.animeId) { mutableStateOf<Map<String, EpisodeProgress>>(emptyMap()) }
    LaunchedEffect(request.animeId, progressVersion) {
        if (request.animeId > 0L) {
            savedProgress = withContext(Dispatchers.IO) { database.progressForAnime(request.animeId) }
        }
    }

    var index by rememberSaveable(request.animeId, request.initialIndex) {
        mutableIntStateOf(request.initialIndex.coerceIn(0, episodes.lastIndex))
    }
    val safeIndex = index.coerceIn(0, episodes.lastIndex)
    val episode = episodes[safeIndex]

    val mpvAvailable = remember { MpvEngineBridge.isAvailable }
    var activeEngineKindName by rememberSaveable(request.animeId, request.enginePreference) {
        mutableStateOf(
            PlaybackEngineSelector.resolveInitialEngine(request.enginePreference, mpvAvailable).name,
        )
    }
    val activeEngineKind = runCatching { PlayerEngineKind.valueOf(activeEngineKindName) }
        .getOrDefault(PlayerEngineKind.Media3)

    var resolveAttempt by remember(episode.key) { mutableIntStateOf(0) }
    var fallbackAttemptedForEpisode by remember(episode.key) { mutableStateOf(false) }
    var pendingResumePositionMs by remember(episode.key) { mutableStateOf<Long?>(null) }
    var availableSources by remember(episode.key) { mutableStateOf<List<ExtensionSourceOption>>(emptyList()) }
    var selectedSourceId by remember(episode.key) { mutableStateOf<String?>(null) }
    var failedSourceIds by remember(episode.key) { mutableStateOf<Set<String>>(emptySet()) }
    var sourceSheetOpen by remember { mutableStateOf(false) }

    var media3Player by remember { mutableStateOf<ExoPlayer?>(null) }
    val surface = remember { PlaybackSurface() }
    var playIntent by rememberSaveable { mutableStateOf(true) }
    var controlsVisible by rememberSaveable { mutableStateOf(true) }
    var locked by rememberSaveable { mutableStateOf(false) }
    var speed by rememberSaveable { mutableStateOf(1f) }
    var fitModeName by rememberSaveable(playbackPrefs.defaultFitMode) {
        mutableStateOf(playbackPrefs.defaultFitMode.name)
    }
    val fitMode = runCatching { PlayerFitMode.valueOf(fitModeName) }.getOrDefault(playbackPrefs.defaultFitMode)
    val resizeMode = fitMode.toResizeMode()

    var preferAudio by rememberSaveable {
        mutableStateOf(
            playbackPrefs.preferredAudio.takeIf(String::isNotBlank),
        )
    }
    var preferText by rememberSaveable {
        val raw = playbackPrefs.preferredSubtitle
        mutableStateOf(raw.takeIf { it.isNotBlank() && it != "off" })
    }
    var textDisabled by rememberSaveable {
        val raw = playbackPrefs.preferredSubtitle
        mutableStateOf(raw == "off")
    }

    var feedbackMessage by remember { mutableStateOf<String?>(null) }
    var feedbackNonce by remember { mutableIntStateOf(0) }
    var interactionNonce by remember { mutableIntStateOf(0) }
    var scrubbing by remember { mutableStateOf(false) }

    val initialOrientation = rememberSaveable {
        activity?.requestedOrientation ?: ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    }
    val isLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE

    val playbackScope = rememberCoroutineScope()
    val media3Transport = remember {
        Media3PlayerTransport(
            initialSpeed = sanitizePlaybackSpeed(speed),
            initialTextDisabled = textDisabled,
        )
    }
    val mpvTransport = remember {
        MpvPlayerTransport(
            initialSpeed = sanitizePlaybackSpeed(speed),
            initialTextDisabled = textDisabled,
        )
    }
    DisposableEffect(mpvTransport) {
        onDispose { mpvTransport.destroy() }
    }
    val activeTransport: PlayerTransport =
        if (activeEngineKind == PlayerEngineKind.LibMpv) mpvTransport else media3Transport

    val showFeedback: (String) -> Unit = { message ->
        feedbackMessage = message
        feedbackNonce++
    }
    val bumpInteraction: () -> Unit = { interactionNonce++ }

    SideEffect {
        val retryResolution: (() -> Unit)? = if (episode.extensionProviderId != null || episode.providerEpisode != null) {
            {
                pendingResumePositionMs = activeTransport.positionMs.longValue.takeIf { it > 0L }
                failedSourceIds = emptySet()
                selectedSourceId = null
                resolveAttempt++
            }
        } else {
            null
        }
        media3Transport.onResolveRetry = retryResolution
        mpvTransport.onResolveRetry = retryResolution
        media3Transport.onSpeedChanged = { speed = it }
        media3Transport.onTrackPreferencesChanged = { audio, text, disabled ->
            preferAudio = audio
            preferText = text
            textDisabled = disabled
        }
        mpvTransport.onSpeedChanged = { speed = it }
        mpvTransport.onTrackPreferencesChanged = { audio, text, disabled ->
            preferAudio = audio
            preferText = text
            textDisabled = disabled
        }
        mpvTransport.onEpisodeCompleted = { durMs ->
            database.markCompletedAsync(
                episode.key,
                durationMs = durMs,
                animeId = episode.animeId,
                title = episode.title,
            )
        }
    }

    val episodeItems = remember(episodes, savedProgress, safeIndex) {
        episodes.mapIndexed { idx, ep ->
            val progress = savedProgress[ep.key]
            BrowserEpisodeItem(
                key = ep.key,
                number = ep.number,
                title = ep.title,
                jpTitle = ep.jpTitle,
                thumbnailUrl = ep.thumbnailUrl,
                positionMs = progress?.positionMs ?: 0L,
                durationMs = progress?.durationMs ?: ep.durationMs ?: 0L,
                completed = progress?.completed == true,
                isCurrent = idx == safeIndex,
                releaseLabel = ep.releaseLabel,
                hasSub = ep.hasSub,
                hasDub = ep.hasDub,
                isFixture = ep.key.startsWith("fixture-"),
            )
        }
    }

    val switchEngine: (PlayerEngineKind, Boolean) -> Unit = { target, isAutoFallback ->
        if (target == PlayerEngineKind.LibMpv && !mpvAvailable) {
            showFeedback("Native libmpv is not available on this build")
        } else if (target != activeEngineKind) {
            val currentPos = activeTransport.positionMs.longValue.coerceAtLeast(0L)
            pendingResumePositionMs = currentPos
            playIntent = activeTransport.snapshot.isPlaying || playIntent
            if (isAutoFallback) {
                fallbackAttemptedForEpisode = true
                showFeedback("Switched to libmpv compatibility engine")
            } else {
                showFeedback("Switched to ${target.label}")
            }
            activeEngineKindName = target.name
        }
    }

    BackHandler {
        if (locked) {
            locked = false
            showFeedback("Unlocked")
        } else {
            close()
        }
    }

    // Apply live subtitle styling and fit mode updates to active engine.
    LaunchedEffect(playbackPrefs.subtitleStyle, fitMode, activeEngineKind) {
        if (activeEngineKind == PlayerEngineKind.LibMpv) {
            mpvTransport.applySubtitleStyle(playbackPrefs.subtitleStyle)
            mpvTransport.setFitMode(fitMode)
        }
    }

    // Audio focus & headphone disconnect handling for libmpv (Media3 handles its own via setAudioAttributes + setHandleAudioBecomingNoisy).
    DisposableEffect(context, activeEngineKind, audioManager) {
        if (activeEngineKind != PlayerEngineKind.LibMpv || audioManager == null) {
            return@DisposableEffect onDispose {}
        }
        val focusListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
            when (focusChange) {
                AudioManager.AUDIOFOCUS_LOSS, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> mpvTransport.pause()
                AudioManager.AUDIOFOCUS_GAIN -> if (playIntent) mpvTransport.play()
            }
        }
        val focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(
                AndroidAudioAttributes.Builder()
                    .setUsage(AndroidAudioAttributes.USAGE_MEDIA)
                    .setContentType(AndroidAudioAttributes.CONTENT_TYPE_MOVIE)
                    .build(),
            )
            .setOnAudioFocusChangeListener(focusListener)
            .build()
        audioManager.requestAudioFocus(focusRequest)

        val noisyReceiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
                    mpvTransport.pause()
                }
            }
        }
        ContextCompat.registerReceiver(
            context,
            noisyReceiver,
            IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )

        onDispose {
            runCatching { context.unregisterReceiver(noisyReceiver) }
            audioManager.abandonAudioFocusRequest(focusRequest)
        }
    }

    // Throttle nonessential extension workers while video playback is active.
    DisposableEffect(Unit) {
        StillExtensionController.setActivePlaybackIfInitialized(true)
        onDispose {
            StillExtensionController.setActivePlaybackIfInitialized(false)
        }
    }

    // Single active engine lifecycle tied to (lifecycle, episode, activeEngineKind, selectedSourceId, resolveAttempt).
    DisposableEffect(lifecycle, episode, activeEngineKind, selectedSourceId, resolveAttempt) {
        val safeInitialSpeed = sanitizePlaybackSpeed(speed)
        if (activeEngineKind == PlayerEngineKind.Media3) {
            media3Transport.resetForEpisode(
                initialPositionMs = pendingResumePositionMs ?: 0L,
                speed = safeInitialSpeed,
                preferAudio = preferAudio,
                preferText = preferText,
                textDisabled = textDisabled,
            )
        }

        var disposed = false
        var started = false
        var openJob: Job? = null

        fun open() {
            if (disposed || started || openJob != null) return
            started = true
            openJob = playbackScope.launch {
                val resumePositionMs = pendingResumePositionMs ?: try {
                    if (playbackPrefs.resumeMode == "start_over" ||
                        (request.startAtBeginning && safeIndex == request.initialIndex)
                    ) 0L
                    else withContext(Dispatchers.IO) { database.getPositionMs(episode.key) }
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    0L
                }
                pendingResumePositionMs = null
                if (disposed || !started) return@launch

                val resolvedEpisode = when {
                    episode.extensionProviderId != null -> {
                        val preselected = availableSources.firstOrNull { it.id == selectedSourceId }
                        if (preselected != null) {
                            ProviderCatalog.applySourceOption(episode, preselected, availableSources)
                        } else {
                            if (activeEngineKind == PlayerEngineKind.LibMpv) mpvTransport.showResolving()
                            else media3Transport.updateState(PlayerPlaybackState.Buffering, "Resolving playback source")
                            try {
                                val resolved = ProviderCatalog.resolveExtensionEpisode(
                                    context = context,
                                    animeTitle = request.animeTitle,
                                    episode = episode,
                                    audioPreference = playbackPrefs.preferredAudio,
                                    preferredQuality = playbackPrefs.qualityPreference,
                                    preferredProviderId = episode.extensionProviderId,
                                )
                                availableSources = resolved.availableSources
                                val activeOpt = resolved.availableSources.firstOrNull { it.url == resolved.uri.toString() }
                                if (activeOpt != null && selectedSourceId == null) {
                                    selectedSourceId = activeOpt.id
                                }
                                resolved
                            } catch (error: ExtensionPlaybackException) {
                                if (activeEngineKind == PlayerEngineKind.LibMpv) mpvTransport.showSourceError(error.message, error.errorKind)
                                else media3Transport.updateError(error.message, error.errorKind)
                                openJob = null
                                return@launch
                            }
                        }
                    }
                    episode.providerEpisode != null -> {
                        if (activeEngineKind == PlayerEngineKind.LibMpv) mpvTransport.showResolving()
                        else media3Transport.updateState(PlayerPlaybackState.Buffering, "Resolving playback source")
                        try {
                            ProviderCatalog.resolveEpisode(episode, playbackPrefs.preferredAudio)
                        } catch (error: CatalogException) {
                            val (message, kind) = when (error) {
                                is CatalogException.Unavailable -> "No native source available for this episode and audio preference." to PlayerErrorKind.UnsupportedFormat
                                is CatalogException.Unauthorized -> "Playback source rejected access." to PlayerErrorKind.Unauthorized
                                is CatalogException.Offline -> "Could not reach playback source. Retry playback." to PlayerErrorKind.Network
                                is CatalogException.RateLimited -> "Playback source rate limited this request. Retry shortly." to PlayerErrorKind.Network
                                is CatalogException.InvalidResponse -> "Playback source returned invalid stream data." to PlayerErrorKind.UnsupportedFormat
                            }
                            if (activeEngineKind == PlayerEngineKind.LibMpv) mpvTransport.showSourceError(message, kind)
                            else media3Transport.updateError(message, kind)
                            openJob = null
                            return@launch
                        }
                    }
                    else -> episode
                }
                if (disposed || !started) return@launch

                if (activeEngineKind == PlayerEngineKind.LibMpv) {
                    if ((resolvedEpisode.providerEpisode != null || resolvedEpisode.extensionProviderId != null) &&
                        !isValidStreamUri(resolvedEpisode.uri.toString())
                    ) {
                        mpvTransport.showSourceError(
                            "Invalid native stream URL.",
                            PlayerErrorKind.UnsupportedFormat,
                        )
                        openJob = null
                        return@launch
                    }
                    val resolvedUri = withContext(Dispatchers.IO) { resolveMpvReadableUri(context, resolvedEpisode.uri) }
                    val subtitles = withContext(Dispatchers.IO) {
                        resolvedEpisode.externalSubtitles.map {
                            it.copy(uri = resolveMpvReadableUri(context, it.uri))
                        } + listOfNotNull(resolvedEpisode.subtitle?.let {
                            ExternalPlaybackSubtitle(resolveMpvReadableUri(context, it), "en", "English", true)
                        })
                    }
                    if (disposed || !started) return@launch
                    mpvTransport.loadMedia(
                        uri = resolvedUri,
                        headers = resolvedEpisode.headers,
                        subtitles = subtitles,
                        startPositionMs = resumePositionMs,
                        playWhenReady = playIntent,
                        speed = sanitizePlaybackSpeed(speed),
                        preferAudio = preferAudio,
                        preferText = preferText,
                        textDisabled = textDisabled,
                        subtitleStyle = playbackPrefs.subtitleStyle,
                        fitMode = fitMode,
                    )
                    openJob = null
                    return@launch
                }

                // Media3 path
                if (media3Player != null) {
                    openJob = null
                    return@launch
                }
                media3Transport.updateState(PlayerPlaybackState.Buffering, "Preparing video")
                media3Transport.positionMs.longValue = resumePositionMs
                media3Transport.bufferedPositionMs.longValue = resumePositionMs

                val renderers = DefaultRenderersFactory(context.applicationContext)
                    .setEnableDecoderFallback(true)
                if (Build.HARDWARE == "ranchu" && Build.SUPPORTED_ABIS.firstOrNull() == "x86_64") {
                    renderers.setMediaCodecSelector { mime, secure, tunneling ->
                        val decoders = MediaCodecSelector.DEFAULT.getDecoderInfos(mime, secure, tunneling)
                        decoders.filter { it.softwareOnly }.ifEmpty { decoders }
                    }
                }
                val dataSourceFactory = resolvedMediaDataSource(context.applicationContext, resolvedEpisode)
                val sourceFactory = DefaultMediaSourceFactory(dataSourceFactory)
                    .setLoadErrorHandlingPolicy(object : DefaultLoadErrorHandlingPolicy(1) {
                        override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorInfo): Long {
                            val exception = loadErrorInfo.exception
                            if (exception is HttpDataSource.InvalidResponseCodeException &&
                                PlaybackErrorPolicy.isPermanentHttpStatus(exception.responseCode)
                            ) {
                                return C.TIME_UNSET
                            }
                            return if (loadErrorInfo.errorCount > 1) C.TIME_UNSET
                            else super.getRetryDelayMsFor(loadErrorInfo)
                        }
                    })
                val engine = ExoPlayer.Builder(context.applicationContext, renderers)
                    .setMediaSourceFactory(sourceFactory)
                    .build()
                if (disposed || !started) {
                    engine.release()
                    return@launch
                }
                media3Player = engine
                val activeSpeed = sanitizePlaybackSpeed(speed)
                media3Transport.attach(engine, activeSpeed, preferAudio, preferText, textDisabled)
                media3Transport.updateState(PlayerPlaybackState.Buffering, "Connecting")
                val audioAttributes = AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                    .build()
                engine.setAudioAttributes(audioAttributes, true)
                engine.setHandleAudioBecomingNoisy(true)
                engine.setPlaybackSpeed(activeSpeed)

                val trackParamsBuilder = engine.trackSelectionParameters.buildUpon()
                    .setPreferredAudioLanguage(preferAudio)
                    .setPreferredTextLanguage(preferText)
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, textDisabled)
                val targetHeight = playbackPrefs.qualityPreference.removeSuffix("p").toIntOrNull()
                if (targetHeight != null && targetHeight > 0) {
                    trackParamsBuilder.setMaxVideoSize(Int.MAX_VALUE, targetHeight)
                }
                engine.trackSelectionParameters = trackParamsBuilder.build()

                engine.addAnalyticsListener(object : AnalyticsListener {
                    override fun onVideoDecoderInitialized(
                        eventTime: AnalyticsListener.EventTime,
                        decoderName: String,
                        initializedTimestampMs: Long,
                        initializationDurationMs: Long,
                    ) {
                        if (media3Player === engine) media3Transport.updateDecoder(decoderName)
                    }
                })
                engine.addListener(object : Player.Listener {
                    override fun onEvents(active: Player, events: Player.Events) {
                        if (media3Player !== active) return
                        if (events.containsAny(
                                Player.EVENT_TIMELINE_CHANGED,
                                Player.EVENT_AVAILABLE_COMMANDS_CHANGED,
                                Player.EVENT_PLAYBACK_STATE_CHANGED,
                            )
                        ) {
                            media3Transport.updateTimeline(
                                durationMs = active.duration.coerceAtLeast(0L),
                                seekable = active.isCurrentMediaItemSeekable,
                            )
                        }
                        if (events.containsAny(
                                Player.EVENT_POSITION_DISCONTINUITY,
                                Player.EVENT_IS_PLAYING_CHANGED,
                                Player.EVENT_PLAYBACK_STATE_CHANGED,
                            )
                        ) {
                            media3Transport.positionMs.longValue = active.currentPosition.coerceAtLeast(0L)
                            media3Transport.bufferedPositionMs.longValue = active.bufferedPosition.coerceAtLeast(0L)
                        }
                    }

                    override fun onCues(cueGroup: CueGroup) {
                        if (media3Player === engine && cueGroup.cues.isNotEmpty()) {
                            media3Transport.updateCaptionReceived()
                        }
                    }

                    override fun onPlaybackStateChanged(playbackState: Int) {
                        if (media3Player !== engine) return
                        media3Transport.updateState(playbackState.toPlayerPlaybackState())
                        if (playbackState == Player.STATE_ENDED) {
                            database.markCompletedAsync(
                                episode.key,
                                durationMs = engine.duration.coerceAtLeast(0L),
                                animeId = episode.animeId,
                                title = episode.title,
                            )
                        }
                    }

                    override fun onIsPlayingChanged(isPlaying: Boolean) {
                        if (media3Player === engine) media3Transport.updatePlaying(isPlaying)
                    }

                    override fun onRenderedFirstFrame() {
                        if (media3Player === engine) media3Transport.updateFirstFrame()
                    }

                    override fun onTracksChanged(currentTracks: Tracks) {
                        if (media3Player === engine) media3Transport.updateTracks(currentTracks)
                    }

                    override fun onPlayerError(failure: PlaybackException) {
                        if (media3Player !== engine) return
                        val httpStatus = (failure.cause as? HttpDataSource.InvalidResponseCodeException)?.responseCode
                        Log.w("StillPlayback", "${failure.errorCodeName} status=${httpStatus ?: -1}")
                        if (resolvedEpisode.extensionProviderId != null && availableSources.size > 1) {
                            val currentId = selectedSourceId
                                ?: availableSources.firstOrNull { it.url == resolvedEpisode.uri.toString() }?.id
                            val updatedFailed = if (currentId != null) failedSourceIds + currentId else failedSourceIds
                            val nextSource = availableSources.firstOrNull { it.id !in updatedFailed }
                            if (nextSource != null) {
                                failedSourceIds = updatedFailed
                                pendingResumePositionMs = activeTransport.positionMs.longValue.takeIf { it > 0L }
                                showFeedback("Switched source to ${nextSource.providerName}")
                                selectedSourceId = nextSource.id
                                return
                            }
                        }
                        val fallbackEligible = resolvedEpisode.providerEpisode == null &&
                            MpvFallbackPolicy.shouldOfferFallback(
                                currentEngine = PlayerEngineKind.Media3,
                                alreadyAttempted = fallbackAttemptedForEpisode,
                                errorCode = failure.errorCode,
                                uri = resolvedEpisode.uri,
                            )
                        if (fallbackEligible && request.enginePreference == PlayerEnginePreference.Auto) {
                            switchEngine(PlayerEngineKind.LibMpv, true)
                            return
                        }
                        media3Transport.updateError(
                            message = PlaybackErrorPolicy.classifyErrorMessage(
                                errorCode = failure.errorCode,
                                httpStatus = httpStatus,
                                fallbackAvailable = fallbackEligible,
                            ),
                            errorKind = PlaybackErrorPolicy.classifyErrorKind(failure.errorCode, httpStatus),
                            fallbackAvailable = fallbackEligible,
                            fallbackEligible = fallbackEligible,
                        )
                    }
                })
                val subtitles = resolvedEpisode.externalSubtitles + listOfNotNull(resolvedEpisode.subtitle?.let {
                    ExternalPlaybackSubtitle(it, "en", "English", true)
                })
                val item = MediaItem.Builder()
                    .setMediaId(episode.key)
                    .setUri(resolvedEpisode.uri)
                    .setMimeType(resolvedEpisode.mimeType)
                    .setSubtitleConfigurations(subtitles.mapNotNull { track ->
                        val mime = subtitleMimeType(track.uri) ?: return@mapNotNull null
                        MediaItem.SubtitleConfiguration.Builder(track.uri)
                            .setMimeType(mime)
                            .setLanguage(track.language)
                            .setLabel(track.label)
                            .setSelectionFlags(if (track.isDefault) C.SELECTION_FLAG_DEFAULT else 0)
                            .build()
                    })
                engine.setMediaItem(item.build(), resumePositionMs)
                engine.playWhenReady = playIntent
                engine.prepare()
                openJob = null
            }
        }

        fun release(isDisposing: Boolean = false) {
            if (isDisposing) disposed = true
            started = false
            openJob?.cancel()
            openJob = null

            if (activeEngineKind == PlayerEngineKind.LibMpv) {
                val pos = mpvTransport.positionMs.longValue.coerceAtLeast(0L)
                val dur = mpvTransport.snapshot.durationMs.coerceAtLeast(0L)
                if (mpvTransport.snapshot.state != PlayerPlaybackState.Ended && pos > 0L) {
                    pendingResumePositionMs = pos
                    database.saveProgressAsync(
                        episode.key,
                        positionMs = pos,
                        durationMs = dur,
                        animeId = episode.animeId,
                        title = episode.title,
                    )
                }
                playIntent = mpvTransport.snapshot.isPlaying || playIntent
                mpvTransport.stopForSwitch()
                return
            }

            val engine = media3Player ?: return
            val pos = engine.currentPosition.coerceAtLeast(0L)
            media3Transport.positionMs.longValue = pos
            if (engine.playbackState != Player.STATE_ENDED && engine.isCurrentMediaItemSeekable) {
                pendingResumePositionMs = pos
                database.saveProgressAsync(
                    episode.key,
                    positionMs = pos,
                    durationMs = engine.duration.coerceAtLeast(0L),
                    animeId = episode.animeId,
                    title = episode.title,
                )
            }
            playIntent = engine.playWhenReady
            media3Player = null
            media3Transport.attach(null, sanitizePlaybackSpeed(speed), preferAudio, preferText, textDisabled)
            surface.view?.let { if (it.player === engine) it.player = null }
            engine.release()
        }

        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> open()
                Lifecycle.Event.ON_STOP -> release(isDisposing = false)
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            open()
        }
        onDispose {
            lifecycle.removeObserver(observer)
            release(isDisposing = true)
        }
    }

    DisposableEffect(context) {
        val window = activity?.window
        val controller = window?.let { WindowCompat.getInsetsController(it, it.decorView) }
        val previous = controller?.systemBarsBehavior
        controller?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller?.hide(WindowInsetsCompat.Type.systemBars())
        onDispose {
            controller?.show(WindowInsetsCompat.Type.systemBars())
            if (previous != null) controller.systemBarsBehavior = previous
        }
    }

    DisposableEffect(activity, initialOrientation) {
        onDispose {
            if (activity != null && !activity.isChangingConfigurations) {
                activity.requestedOrientation = initialOrientation
            }
        }
    }

    DisposableEffect(activity, initialBrightness) {
        onDispose {
            val window = activity?.window ?: return@onDispose
            val attrs = window.attributes
            attrs.screenBrightness = initialBrightness
            window.attributes = attrs
        }
    }

    val isPlaying = activeTransport.snapshot.isPlaying
    DisposableEffect(context, isPlaying) {
        val window = activity?.window
        if (isPlaying) window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose { window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }

    val playbackState = activeTransport.snapshot.state
    val hasError = activeTransport.snapshot.errorMessage != null
    val firstFrameRendered = activeTransport.snapshot.firstFrameRendered
    val autoHideMs = playbackPrefs.autoHideSeconds.coerceIn(1, 15) * 1000L
    LaunchedEffect(
        controlsVisible,
        isPlaying,
        playbackState,
        hasError,
        firstFrameRendered,
        locked,
        scrubbing,
        interactionNonce,
        autoHideMs,
    ) {
        val touchExploration = accessibilityManager?.isTouchExplorationEnabled == true
        if (!controlsVisible || locked || scrubbing || hasError ||
            !isPlaying || playbackState != PlayerPlaybackState.Ready || (!firstFrameRendered && activeEngineKind == PlayerEngineKind.Media3) || touchExploration
        ) {
            return@LaunchedEffect
        }
        delay(autoHideMs)
        controlsVisible = false
    }

    val nextEpisode = episodes.getOrNull(safeIndex + 1)
    LaunchedEffect(playbackState, safeIndex, playbackPrefs.autoNext) {
        if (playbackPrefs.autoNext && playbackState == PlayerPlaybackState.Ended &&
            nextEpisode?.number == episode.number + 1
        ) {
            index = safeIndex + 1
        }
    }

    // 4 Hz position & buffer poll for Media3 (libmpv pushes property updates via its dedicated event thread).
    LaunchedEffect(media3Player, activeEngineKind, isPlaying) {
        if (activeEngineKind != PlayerEngineKind.Media3) return@LaunchedEffect
        val engine = media3Player ?: return@LaunchedEffect
        if (!isPlaying) return@LaunchedEffect
        var ticks = 0
        while (isActive) {
            delay(250)
            media3Transport.positionMs.longValue = engine.currentPosition.coerceAtLeast(0L)
            media3Transport.bufferedPositionMs.longValue = engine.bufferedPosition.coerceAtLeast(0L)
            if (++ticks % 60 == 0 && media3Transport.snapshot.seekable) {
                database.saveProgressAsync(
                    episode.key,
                    positionMs = media3Transport.positionMs.longValue,
                    durationMs = media3Transport.snapshot.durationMs,
                    animeId = episode.animeId,
                    title = episode.title,
                )
            }
        }
    }

    // Periodic progress persistence for libmpv while playing.
    LaunchedEffect(activeEngineKind, isPlaying) {
        if (activeEngineKind != PlayerEngineKind.LibMpv || !isPlaying) return@LaunchedEffect
        while (isActive) {
            delay(15_000L)
            if (mpvTransport.snapshot.seekable) {
                database.saveProgressAsync(
                    episode.key,
                    positionMs = mpvTransport.positionMs.longValue,
                    durationMs = mpvTransport.snapshot.durationMs,
                    animeId = episode.animeId,
                    title = episode.title,
                )
            }
        }
    }

    val captionStyle = remember(playbackPrefs.subtitleStyle) {
        playbackPrefs.subtitleStyle.toCaptionStyleCompat()
    }
    val fractionalTextSize = playbackPrefs.subtitleStyle.size.fractionalSize

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        if (activeEngineKind == PlayerEngineKind.LibMpv) {
            MpvVideoSurface(
                transport = mpvTransport,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            AndroidView(
                factory = { viewContext ->
                    PlayerView(viewContext).apply {
                        setBackgroundColor(android.graphics.Color.BLACK)
                        useController = false
                        this.player = media3Player
                        this.resizeMode = resizeMode
                        subtitleView?.apply {
                            setFractionalTextSize(fractionalTextSize)
                            setStyle(captionStyle)
                            setBottomPaddingFraction(if (controlsVisible && !locked) 0.16f else 0.06f)
                        }
                        surface.view = this
                    }
                },
                modifier = Modifier.fillMaxSize(),
                update = {
                    if (it.player !== media3Player) it.player = media3Player
                    if (it.resizeMode != resizeMode) it.resizeMode = resizeMode
                    it.subtitleView?.setFractionalTextSize(fractionalTextSize)
                    it.subtitleView?.setStyle(captionStyle)
                    it.subtitleView?.setBottomPaddingFraction(if (controlsVisible && !locked) 0.16f else 0.06f)
                },
                onRelease = {
                    it.player = null
                    if (surface.view === it) surface.view = null
                },
            )
        }

        PlayerControlsOverlay(
            transport = activeTransport,
            titleLogo = titleLogo,
            animeTitle = request.animeTitle,
            episodes = episodeItems,
            currentIndex = safeIndex,
            timelineKey = Triple(episode.key, activeEngineKind, media3Player),
            controlsVisible = controlsVisible,
            locked = locked,
            isFullscreen = isLandscape,
            fitMode = fitMode,
            seekIntervalSeconds = playbackPrefs.seekIntervalSeconds,
            doubleTapSeekEnabled = playbackPrefs.doubleTapSeekEnabled,
            brightnessGestureEnabled = playbackPrefs.brightnessGestureEnabled,
            volumeGestureEnabled = playbackPrefs.volumeGestureEnabled,
            enginePreference = request.enginePreference,
            mpvAvailable = mpvAvailable,
            blur = themeConfig.blurEnabled,
            feedbackMessage = feedbackMessage,
            feedbackNonce = feedbackNonce,
            onToggleControls = {
                controlsVisible = !controlsVisible
                if (controlsVisible) bumpInteraction()
            },
            onUserInteraction = bumpInteraction,
            onScrubbingChanged = { scrubbing = it },
            onAdjustBrightness = { deltaFraction ->
                val window = activity?.window
                val base = currentBrightness.coerceIn(0.05f, 1f)
                val next = (base + deltaFraction).coerceIn(0.05f, 1f)
                currentBrightness = next
                if (window != null) {
                    val attrs = window.attributes
                    attrs.screenBrightness = next
                    window.attributes = attrs
                }
                showFeedback("Brightness ${(next * 100).toInt()}%")
                next
            },
            onAdjustVolume = { deltaFraction ->
                val manager = audioManager
                if (manager != null) {
                    val max = manager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                    val current = manager.getStreamVolume(AudioManager.STREAM_MUSIC)
                    val step = if (deltaFraction > 0f) {
                        kotlin.math.max(1, (deltaFraction * max).toInt())
                    } else {
                        kotlin.math.min(-1, (deltaFraction * max).toInt())
                    }
                    val next = (current + step).coerceIn(0, max)
                    if (next != current) {
                        manager.setStreamVolume(AudioManager.STREAM_MUSIC, next, 0)
                    }
                    val fraction = next.toFloat() / max.toFloat()
                    showFeedback("Volume ${(fraction * 100).toInt()}%")
                    fraction
                } else {
                    0.5f
                }
            },
            onFeedback = showFeedback,
            onBack = close,
            onSetFitMode = { mode ->
                fitModeName = mode.name
                if (activeEngineKind == PlayerEngineKind.LibMpv) {
                    mpvTransport.setFitMode(mode)
                }
            },
            onSwitchEngine = { target ->
                bumpInteraction()
                switchEngine(target, false)
            },
            onToggleLock = {
                locked = !locked
                if (!locked) {
                    controlsVisible = true
                    bumpInteraction()
                }
            },
            onToggleFullscreen = {
                bumpInteraction()
                if (activity != null) {
                    activity.requestedOrientation = if (isLandscape) {
                        ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                    } else {
                        ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                    }
                } else {
                    showFeedback("Rotate device for landscape")
                }
            },
            onSelectEpisode = { nextIndex ->
                bumpInteraction()
                pendingResumePositionMs = null
                index = nextIndex.coerceIn(0, episodes.lastIndex)
            },
            onSwitchToFallbackEngine = {
                bumpInteraction()
                switchEngine(PlayerEngineKind.LibMpv, true)
            },
            sourceCount = availableSources.size,
            onOpenSources = {
                bumpInteraction()
                sourceSheetOpen = true
            },
        )

        if (sourceSheetOpen) {
            SourceSelectorSheet(
                sources = availableSources,
                selectedId = selectedSourceId,
                blurEnabled = themeConfig.blurEnabled,
                onSelect = { chosen ->
                    sourceSheetOpen = false
                    if (chosen.id != selectedSourceId) {
                        pendingResumePositionMs = activeTransport.positionMs.longValue.takeIf { it > 0L }
                        playIntent = activeTransport.snapshot.isPlaying || playIntent
                        showFeedback("Switched to ${chosen.providerName}")
                        selectedSourceId = chosen.id
                    }
                },
                onRetry = {
                    sourceSheetOpen = false
                    pendingResumePositionMs = activeTransport.positionMs.longValue.takeIf { it > 0L }
                    failedSourceIds = emptySet()
                    selectedSourceId = null
                    resolveAttempt++
                },
                onDismiss = { sourceSheetOpen = false },
            )
        }
    }
}

private fun resolveMpvReadableUri(context: Context, uri: Uri): Uri {
    if (!uri.scheme.equals("asset", ignoreCase = true)) return uri
    val rawPath = uri.path?.trimStart('/')?.takeIf { it.isNotBlank() } ?: return uri
    val cacheRoot = File(context.cacheDir, "mpv_assets")
    val outFile = File(cacheRoot, rawPath)
    if (!outFile.exists() || outFile.length() == 0L) {
        outFile.parentFile?.mkdirs()
        try {
            context.assets.open(rawPath).use { input ->
                outFile.outputStream().use { output -> input.copyTo(output) }
            }
        } catch (_: Exception) {
            return uri
        }
    }
    return if (outFile.exists()) Uri.fromFile(outFile) else uri
}
