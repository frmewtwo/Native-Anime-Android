package dev.nativeanime.alpha

import android.app.Activity
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.res.Configuration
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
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
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class PlayableEpisode(
    val key: String,
    val title: String,
    val uri: Uri,
    val subtitle: Uri? = null,
    val animeId: Long? = null,
)

internal val TEST_EPISODES = (1..2).map { index ->
    PlayableEpisode(
        key = "fixture-$index",
        title = "Synthetic episode $index",
        uri = Uri.parse("asset:///playback/episode-$index.mp4"),
        subtitle = Uri.parse("asset:///playback/episode-$index.vtt"),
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

@OptIn(UnstableApi::class)
private class Media3PlayerTransport(
    initialSpeed: Float,
    initialTextDisabled: Boolean,
) : PlayerTransport {
    override var snapshot by mutableStateOf(
        PlayerPlaybackSnapshot(speed = initialSpeed, textDisabled = initialTextDisabled),
    )
        private set

    override val positionMs: MutableLongState = mutableLongStateOf(0L)
    override val bufferedPositionMs: MutableLongState = mutableLongStateOf(0L)

    var onSpeedChanged: (Float) -> Unit = {}
    var onTrackPreferencesChanged: (preferAudio: String?, preferText: String?, textDisabled: Boolean) -> Unit =
        { _, _, _ -> }

    private var engine: ExoPlayer? = null
    private var rawTracks: Tracks = Tracks.EMPTY
    private var trackHandles: Map<String, Media3TrackHandle> = emptyMap()
    private var preferAudio: String? = null
    private var preferText: String? = null
    private var textDisabled: Boolean = initialTextDisabled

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
        }
        snapshot = snapshot.copy(speed = speed, textDisabled = textDisabled)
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
        positionMs.longValue = initialPositionMs
        bufferedPositionMs.longValue = initialPositionMs
        rawTracks = Tracks.EMPTY
        trackHandles = emptyMap()
        snapshot = PlayerPlaybackSnapshot(speed = speed, textDisabled = textDisabled)
    }

    fun updateState(state: PlayerPlaybackState) {
        snapshot = snapshot.copy(state = state)
    }

    fun updatePlaying(isPlaying: Boolean) {
        snapshot = snapshot.copy(isPlaying = isPlaying)
    }

    fun updateTimeline(durationMs: Long, seekable: Boolean) {
        snapshot = snapshot.copy(durationMs = durationMs.coerceAtLeast(0L), seekable = seekable)
    }

    fun updateFirstFrame() {
        snapshot = snapshot.copy(firstFrameRendered = true)
    }

    fun updateCaptionReceived() {
        if (!snapshot.captionReceived) {
            snapshot = snapshot.copy(captionReceived = true)
        }
    }

    fun updateDecoder(decoderName: String) {
        snapshot = snapshot.copy(decoderName = decoderName)
    }

    fun updateError(message: String?, fallbackAvailable: Boolean = false) {
        snapshot = snapshot.copy(errorMessage = message, fallbackAvailable = fallbackAvailable)
    }

    fun updateTracks(tracks: Tracks) {
        rawTracks = tracks
        rebuildTracks()
    }

    private fun rebuildTracks() {
        val handles = LinkedHashMap<String, Media3TrackHandle>()
        val options = ArrayList<PlayerTrackOption>()
        rawTracks.groups.forEachIndexed { groupIndex, group ->
            val kind = when (group.type) {
                C.TRACK_TYPE_AUDIO -> PlayerTrackKind.Audio
                C.TRACK_TYPE_TEXT -> PlayerTrackKind.Text
                else -> return@forEachIndexed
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
        trackHandles = handles
        snapshot = snapshot.copy(tracks = options, textDisabled = textDisabled)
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
        val target = if (snapshot.durationMs > 0L) {
            positionMs.coerceIn(0L, snapshot.durationMs)
        } else {
            positionMs.coerceAtLeast(0L)
        }
        active.seekTo(target)
        this.positionMs.longValue = target
    }

    override fun seekBy(deltaMs: Long) {
        val active = engine ?: return
        if (!snapshot.seekable) return
        val upper = if (snapshot.durationMs > 0L) snapshot.durationMs else Long.MAX_VALUE
        val target = (active.currentPosition.coerceAtLeast(0L) + deltaMs).coerceIn(0L, upper)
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

    override fun retry() {
        snapshot = snapshot.copy(
            state = PlayerPlaybackState.Buffering,
            errorMessage = null,
            firstFrameRendered = false,
        )
        engine?.prepare()
    }
}

internal object PlaybackErrorPolicy {
    fun isPermanentHttpStatus(responseCode: Int): Boolean =
        responseCode == 401 || responseCode == 403 || responseCode == 404 || responseCode == 410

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

@OptIn(UnstableApi::class)
private fun PlayerFitMode.toResizeMode(): Int = when (this) {
    PlayerFitMode.Fit -> AspectRatioFrameLayout.RESIZE_MODE_FIT
    PlayerFitMode.Crop -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
    PlayerFitMode.Stretch -> AspectRatioFrameLayout.RESIZE_MODE_FILL
}

private fun Int.toPlayerPlaybackState(): PlayerPlaybackState = when (this) {
    Player.STATE_BUFFERING -> PlayerPlaybackState.Buffering
    Player.STATE_READY -> PlayerPlaybackState.Ready
    Player.STATE_ENDED -> PlayerPlaybackState.Ended
    else -> PlayerPlaybackState.Idle
}

@OptIn(UnstableApi::class)
@Composable
internal fun PlaybackScreen(episodes: List<PlayableEpisode>, close: () -> Unit) {
    if (episodes.isEmpty()) {
        LaunchedEffect(Unit) { close() }
        return
    }

    val context = LocalContext.current
    val activity = context as? Activity
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val database = remember(context.applicationContext) {
        StillDatabase.get(context.applicationContext)
    }
    val settings = remember(context.applicationContext) {
        context.applicationContext.getSharedPreferences("playback_settings", Context.MODE_PRIVATE)
    }
    val autoplay = remember(settings) { settings.getBoolean("auto_next", false) }
    val sideGestures = remember(settings) { settings.getBoolean("side_gestures", true) }
    val audioManager = remember(context) { context.getSystemService(AudioManager::class.java) }
    val accessibilityManager = remember(context) { context.getSystemService(AccessibilityManager::class.java) }
    val initialBrightness = remember(activity) {
        activity?.window?.attributes?.screenBrightness ?: WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
    }
    var currentBrightness by remember { mutableStateOf(initialBrightness) }
    val subtitleScale = remember(settings) {
        when (settings.getString("subtitle_size", "Medium")) {
            "Small" -> .045f
            "Large" -> .073f
            else -> .0533f
        }
    }
    val episodeItems = remember(episodes) {
        episodes.map { PlayerEpisodeItem(it.key, it.title, it.key.startsWith("fixture-")) }
    }

    var index by rememberSaveable { mutableIntStateOf(0) }
    val safeIndex = index.coerceIn(0, episodes.lastIndex)
    val episode = episodes[safeIndex]
    var player by remember { mutableStateOf<ExoPlayer?>(null) }
    val surface = remember { PlaybackSurface() }
    var playIntent by rememberSaveable { mutableStateOf(true) }
    var optionsOpen by rememberSaveable { mutableStateOf(false) }
    var episodesOpen by rememberSaveable { mutableStateOf(false) }
    var tracksKindName by rememberSaveable { mutableStateOf<String?>(null) }
    val tracksKind = tracksKindName?.let { runCatching { PlayerTrackKind.valueOf(it) }.getOrNull() }
    var controlsVisible by rememberSaveable { mutableStateOf(true) }
    var locked by rememberSaveable { mutableStateOf(false) }
    var speed by rememberSaveable { mutableStateOf(1f) }
    var fitModeName by rememberSaveable {
        mutableStateOf(settings.getString("fit", null) ?: PlayerFitMode.Fit.name)
    }
    val fitMode = runCatching { PlayerFitMode.valueOf(fitModeName) }.getOrDefault(PlayerFitMode.Fit)
    val resizeMode = fitMode.toResizeMode()
    var preferAudio by rememberSaveable { mutableStateOf(settings.getString("audio", null)?.takeIf(String::isNotBlank)) }
    var preferText by rememberSaveable { mutableStateOf(settings.getString("subtitles", null)?.takeIf { it.isNotBlank() && it != "off" }) }
    var textDisabled by rememberSaveable { mutableStateOf(settings.getString("subtitles", null) == "off") }
    var feedbackMessage by remember { mutableStateOf<String?>(null) }
    var feedbackNonce by remember { mutableIntStateOf(0) }
    var interactionNonce by remember { mutableIntStateOf(0) }
    var scrubbing by remember { mutableStateOf(false) }
    val initialOrientation = rememberSaveable {
        activity?.requestedOrientation ?: ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    }
    val isLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE

    val playbackScope = rememberCoroutineScope()
    val transport = remember {
        Media3PlayerTransport(initialSpeed = sanitizePlaybackSpeed(speed), initialTextDisabled = textDisabled)
    }
    SideEffect {
        transport.onSpeedChanged = { speed = it }
        transport.onTrackPreferencesChanged = { audio, text, disabled ->
            preferAudio = audio
            preferText = text
            textDisabled = disabled
        }
    }

    val showFeedback: (String) -> Unit = { message ->
        feedbackMessage = message
        feedbackNonce++
    }
    val bumpInteraction: () -> Unit = { interactionNonce++ }

    BackHandler {
        when {
            optionsOpen -> optionsOpen = false
            tracksKind != null -> tracksKindName = null
            episodesOpen -> episodesOpen = false
            locked -> {
                locked = false
                showFeedback("Unlocked")
            }
            else -> close()
        }
    }

    DisposableEffect(lifecycle, episode) {
        val safeInitialSpeed = sanitizePlaybackSpeed(speed)
        transport.resetForEpisode(
            initialPositionMs = 0L,
            speed = safeInitialSpeed,
            preferAudio = preferAudio,
            preferText = preferText,
            textDisabled = textDisabled,
        )

        var disposed = false
        var started = false
        var openJob: Job? = null

        fun open() {
            if (disposed || started || player != null || openJob != null) return
            started = true
            transport.updateState(PlayerPlaybackState.Buffering)
            openJob = playbackScope.launch {
                val resumePositionMs = try {
                    withContext(Dispatchers.IO) { database.getPositionMs(episode.key) }
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    0L
                }
                if (disposed || !started || player != null) return@launch
                transport.positionMs.longValue = resumePositionMs
                transport.bufferedPositionMs.longValue = resumePositionMs

                val renderers = DefaultRenderersFactory(context.applicationContext)
                    .setEnableDecoderFallback(true)
                if (Build.HARDWARE == "ranchu" && Build.SUPPORTED_ABIS.firstOrNull() == "x86_64") {
                    renderers.setMediaCodecSelector { mime, secure, tunneling ->
                        val decoders = MediaCodecSelector.DEFAULT.getDecoderInfos(mime, secure, tunneling)
                        decoders.filter { it.softwareOnly }.ifEmpty { decoders }
                    }
                }
                val sourceFactory = DefaultMediaSourceFactory(context.applicationContext)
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
                player = engine
                val activeSpeed = sanitizePlaybackSpeed(speed)
                transport.attach(engine, activeSpeed, preferAudio, preferText, textDisabled)
                transport.updateState(PlayerPlaybackState.Buffering)
                val audioAttributes = AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                    .build()
                engine.setAudioAttributes(audioAttributes, true)
                engine.setHandleAudioBecomingNoisy(true)
                engine.setPlaybackSpeed(activeSpeed)
                engine.trackSelectionParameters = engine.trackSelectionParameters.buildUpon()
                    .setPreferredAudioLanguage(preferAudio)
                    .setPreferredTextLanguage(preferText)
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, textDisabled)
                    .build()
                engine.addAnalyticsListener(object : AnalyticsListener {
                    override fun onVideoDecoderInitialized(
                        eventTime: AnalyticsListener.EventTime,
                        decoderName: String,
                        initializedTimestampMs: Long,
                        initializationDurationMs: Long,
                    ) {
                        if (player === engine) transport.updateDecoder(decoderName)
                    }
                })
                engine.addListener(object : Player.Listener {
                    override fun onEvents(active: Player, events: Player.Events) {
                        if (player !== active) return
                        if (events.containsAny(
                                Player.EVENT_TIMELINE_CHANGED,
                                Player.EVENT_AVAILABLE_COMMANDS_CHANGED,
                                Player.EVENT_PLAYBACK_STATE_CHANGED,
                            )
                        ) {
                            transport.updateTimeline(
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
                            transport.positionMs.longValue = active.currentPosition.coerceAtLeast(0L)
                            transport.bufferedPositionMs.longValue = active.bufferedPosition.coerceAtLeast(0L)
                        }
                    }

                    override fun onCues(cueGroup: CueGroup) {
                        if (player === engine && cueGroup.cues.isNotEmpty()) {
                            transport.updateCaptionReceived()
                        }
                    }

                    override fun onPlaybackStateChanged(playbackState: Int) {
                        if (player !== engine) return
                        transport.updateState(playbackState.toPlayerPlaybackState())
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
                        if (player === engine) transport.updatePlaying(isPlaying)
                    }

                    override fun onRenderedFirstFrame() {
                        if (player === engine) transport.updateFirstFrame()
                    }

                    override fun onTracksChanged(currentTracks: Tracks) {
                        if (player === engine) transport.updateTracks(currentTracks)
                    }

                    override fun onPlayerError(failure: PlaybackException) {
                        if (player !== engine) return
                        val httpStatus = (failure.cause as? HttpDataSource.InvalidResponseCodeException)?.responseCode
                        Log.w("StillPlayback", "${failure.errorCodeName} status=${httpStatus ?: -1}")
                        val fallback = MpvFallbackPolicy.shouldOfferFallback(
                            currentEngine = PlayerEngineKind.Media3,
                            alreadyAttempted = false,
                            errorCode = failure.errorCode,
                            uri = episode.uri,
                        )
                        transport.updateError(
                            message = PlaybackErrorPolicy.classifyErrorMessage(
                                errorCode = failure.errorCode,
                                httpStatus = httpStatus,
                                fallbackAvailable = fallback,
                            ),
                            fallbackAvailable = fallback,
                        )
                    }
                })
                val item = MediaItem.Builder().setMediaId(episode.key).setUri(episode.uri)
                episode.subtitle?.let {
                    item.setSubtitleConfigurations(
                        listOf(
                            MediaItem.SubtitleConfiguration.Builder(it)
                                .setMimeType(MimeTypes.TEXT_VTT)
                                .setLanguage("en")
                                .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                                .build(),
                        ),
                    )
                }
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
            val engine = player ?: return
            transport.positionMs.longValue = engine.currentPosition.coerceAtLeast(0L)
            if (engine.playbackState != Player.STATE_ENDED && engine.isCurrentMediaItemSeekable) {
                database.saveProgressAsync(
                    episode.key,
                    positionMs = transport.positionMs.longValue,
                    durationMs = engine.duration.coerceAtLeast(0L),
                    animeId = episode.animeId,
                    title = episode.title,
                )
            }
            playIntent = engine.playWhenReady
            player = null
            transport.attach(null, sanitizePlaybackSpeed(speed), preferAudio, preferText, textDisabled)
            surface.view?.let { if (it.player === engine) it.player = null }
            engine.release()
        }

        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> open()
                Lifecycle.Event.ON_STOP -> release()
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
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

    val isPlaying = transport.snapshot.isPlaying
    DisposableEffect(context, isPlaying) {
        val window = activity?.window
        if (isPlaying) window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose { window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }

    val playbackState = transport.snapshot.state
    val hasError = transport.snapshot.errorMessage != null
    val firstFrameRendered = transport.snapshot.firstFrameRendered
    val anySheetOpen = optionsOpen || episodesOpen || tracksKind != null
    LaunchedEffect(
        controlsVisible,
        isPlaying,
        playbackState,
        hasError,
        firstFrameRendered,
        locked,
        anySheetOpen,
        scrubbing,
        interactionNonce,
    ) {
        val touchExploration = accessibilityManager?.isTouchExplorationEnabled == true
        if (!controlsVisible || locked || anySheetOpen || scrubbing || hasError ||
            !isPlaying || playbackState != PlayerPlaybackState.Ready || !firstFrameRendered || touchExploration
        ) {
            return@LaunchedEffect
        }
        delay(3_000L)
        controlsVisible = false
    }
    LaunchedEffect(playbackState, safeIndex, autoplay) {
        if (autoplay && playbackState == PlayerPlaybackState.Ended && safeIndex < episodes.lastIndex) {
            index = safeIndex + 1
        }
    }

    // 4 Hz position & buffer poll isolated to transport MutableLongStates (only PlayerTimeline reads them).
    LaunchedEffect(player, isPlaying) {
        val engine = player ?: return@LaunchedEffect
        if (!isPlaying) return@LaunchedEffect
        var ticks = 0
        while (isActive) {
            delay(250)
            transport.positionMs.longValue = engine.currentPosition.coerceAtLeast(0L)
            transport.bufferedPositionMs.longValue = engine.bufferedPosition.coerceAtLeast(0L)
            if (++ticks % 60 == 0 && transport.snapshot.seekable) {
                database.saveProgressAsync(
                    episode.key,
                    positionMs = transport.positionMs.longValue,
                    durationMs = transport.snapshot.durationMs,
                    animeId = episode.animeId,
                    title = episode.title,
                )
            }
        }
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView(
            factory = { viewContext ->
                PlayerView(viewContext).apply {
                    setBackgroundColor(android.graphics.Color.BLACK)
                    useController = false
                    this.player = player
                    this.resizeMode = resizeMode
                    subtitleView?.apply {
                        setFractionalTextSize(subtitleScale)
                        setStyle(
                            CaptionStyleCompat(
                                android.graphics.Color.WHITE,
                                android.graphics.Color.TRANSPARENT,
                                android.graphics.Color.TRANSPARENT,
                                CaptionStyleCompat.EDGE_TYPE_DROP_SHADOW,
                                android.graphics.Color.BLACK,
                                null,
                            ),
                        )
                        setBottomPaddingFraction(if (controlsVisible && !locked) 0.16f else 0.06f)
                    }
                    surface.view = this
                }
            },
            modifier = Modifier.fillMaxSize(),
            update = {
                if (it.player !== player) it.player = player
                if (it.resizeMode != resizeMode) it.resizeMode = resizeMode
                it.subtitleView?.setFractionalTextSize(subtitleScale)
                it.subtitleView?.setBottomPaddingFraction(if (controlsVisible && !locked) 0.16f else 0.06f)
            },
            onRelease = {
                it.player = null
                if (surface.view === it) surface.view = null
            },
        )

        PlayerControlsOverlay(
            transport = transport,
            episodes = episodeItems,
            currentIndex = safeIndex,
            timelineKey = episode.key to player,
            controlsVisible = controlsVisible,
            locked = locked,
            isFullscreen = isLandscape,
            sideGesturesEnabled = sideGestures,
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
                if (window != null) {
                    val base = if (currentBrightness in 0f..1f) currentBrightness else 0.5f
                    val next = (base + deltaFraction).coerceIn(0.05f, 1f)
                    currentBrightness = next
                    val attrs = window.attributes
                    attrs.screenBrightness = next
                    window.attributes = attrs
                    showFeedback("Brightness ${(next * 100).toInt()}%")
                }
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
                    val pct = (next * 100f / max).toInt()
                    showFeedback("Volume $pct%")
                }
            },
            onFeedback = showFeedback,
            onBack = close,
            onOpenTracks = { kind ->
                bumpInteraction()
                tracksKindName = kind.name
            },
            onOpenOptions = {
                bumpInteraction()
                optionsOpen = true
            },
            onOpenEpisodes = {
                bumpInteraction()
                episodesOpen = true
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
                index = nextIndex.coerceIn(0, episodes.lastIndex)
                episodesOpen = false
                tracksKindName = null
            },
        )
    }

    if (optionsOpen) {
        PlayerOptionsSheet(
            speed = transport.snapshot.speed,
            fitMode = fitMode,
            onSelectSpeed = { rate -> transport.setSpeed(rate) },
            onSelectFit = { mode ->
                fitModeName = mode.name
                settings.edit().putString("fit", mode.name).apply()
            },
            onDismiss = { optionsOpen = false },
        )
    }

    if (tracksKind != null) {
        PlayerTracksSheet(
            activeKind = tracksKind,
            snapshot = transport.snapshot,
            onSelectKind = { kind -> tracksKindName = kind.name },
            onSelectTrack = { option ->
                transport.selectTrack(option)
                tracksKindName = null
            },
            onDisableText = {
                transport.disableTextTracks()
                tracksKindName = null
            },
            onDismiss = { tracksKindName = null },
        )
    }

    if (episodesOpen) {
        PlayerEpisodesSheet(
            episodes = episodeItems,
            currentIndex = safeIndex,
            onSelectEpisode = { nextIndex ->
                index = nextIndex.coerceIn(0, episodes.lastIndex)
                episodesOpen = false
            },
            onDismiss = { episodesOpen = false },
        )
    }
}
