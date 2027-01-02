package dev.nativeanime.alpha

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
import android.view.WindowManager
import android.view.accessibility.AccessibilityManager
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableLongState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.zIndex
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackGroup
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.text.Cue
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import okhttp3.OkHttpClient
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.PlayerView
import androidx.media3.ui.SubtitleView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt


internal data class ExternalPlaybackSubtitle(
    val uri: Uri,
    val language: String,
    val label: String,
    val isDefault: Boolean,
    val format: String? = null,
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
    val providerAudio: String? = null,
    val mimeType: String? = null,
    val externalSubtitles: List<ExternalPlaybackSubtitle> = emptyList(),
    val extensionProviderId: String? = null,
    val requiredExtensionEpisodeId: String? = null,
    val episodeLookupHint: uniffi.native_anime_core.EpisodeLookupHint? = null,
    val availableSources: List<ExtensionSourceOption> = emptyList(),
    val expiresAtMs: ULong? = null,
    val canRefresh: Boolean = false,
    val refreshToken: String? = null,
)

internal val PlayableEpisode.requiresExtensionResolution: Boolean
    get() = extensionProviderId != null || (animeId != null && uri == Uri.EMPTY)

internal val playbackHttpClient by lazy {
    OkHttpClient.Builder().followSslRedirects(false).build()
}

@OptIn(UnstableApi::class)
internal fun resolvedMediaDataSource(
    context: Context,
    episode: PlayableEpisode,
    diagnostics: PlaybackDiagnosticBuffer? = null,
): DefaultDataSource.Factory {
    if (episode.extensionProviderId == null) {
        return DefaultDataSource.Factory(context)
    }
    val media = episode.uri.toString().toHttpUrlOrNull()
        ?: return DefaultDataSource.Factory(context)
    val subtitleOrigins = buildSet {
        episode.subtitle?.toString()?.toHttpUrlOrNull()?.let { add(Triple(it.scheme, it.host.lowercase(), it.port)) }
        episode.externalSubtitles.forEach { track ->
            track.uri.toString().toHttpUrlOrNull()?.let { add(Triple(it.scheme, it.host.lowercase(), it.port)) }
        }
    }
    val sanitizedHeaders = PlaybackHeaderPolicy.sanitizeHeaders(episode.headers)
    val client = playbackHttpClient.newBuilder().addInterceptor { chain ->
        val req = chain.request()
        if (!req.url.isHttps) {
            diagnostics?.record(
                PlaybackDiagnosticEvent(
                    timestampMs = System.currentTimeMillis(),
                    stage = "blocked-insecure-request",
                    resourceType = "request",
                    redactedUrl = PlaybackDiagnosticBuffer.redactUrl(req.url.toString()),
                    crossOrigin = !PlaybackHeaderPolicy.isSameOrigin(
                        req.url.scheme, req.url.host, req.url.port,
                        media.scheme, media.host, media.port,
                    ),
                    detail = "non-https blocked",
                ),
            )
            throw java.io.IOException("Playback requires HTTPS")
        }
        val response = chain.proceed(req)
        if (response.isRedirect) {
            val location = response.header("Location")
            diagnostics?.record(
                PlaybackDiagnosticEvent(
                    timestampMs = System.currentTimeMillis(),
                    stage = "redirect",
                    resourceType = "redirect",
                    httpStatus = response.code,
                    redactedUrl = PlaybackDiagnosticBuffer.redactUrl(location ?: req.url.toString()),
                    crossOrigin = location?.toHttpUrlOrNull()?.let { target ->
                        !PlaybackHeaderPolicy.isSameOrigin(
                            target.scheme, target.host, target.port,
                            media.scheme, media.host, media.port,
                        )
                    } ?: false,
                ),
            )
        }
        response
    }.addNetworkInterceptor { chain ->
        val request = chain.request()
        val url = request.url
        val builder = request.newBuilder()
        val sameOrigin = PlaybackHeaderPolicy.isSameOrigin(
            url.scheme, url.host, url.port,
            media.scheme, media.host, media.port,
        )
        val isExternalSubtitle = !sameOrigin && Triple(url.scheme, url.host.lowercase(), url.port) in subtitleOrigins
        sanitizedHeaders.forEach { (name, value) ->
            if (PlaybackHeaderPolicy.shouldAttachHeader(
                    headerName = name,
                    headerValue = value,
                    requestScheme = url.scheme,
                    requestHost = url.host,
                    requestPort = url.port,
                    mediaScheme = media.scheme,
                    mediaHost = media.host,
                    mediaPort = media.port,
                    isExternalSubtitle = isExternalSubtitle,
                    isAuthorizedSubtitleHeader = isExternalSubtitle,
                )
            ) {
                builder.header(name, value)
            }
        }
        chain.proceed(builder.build())
    }.build()
    return DefaultDataSource.Factory(context, OkHttpDataSource.Factory(client))
}

internal fun subtitleMimeType(uri: Uri, declaredFormat: String? = null): String? =
    SubtitlePolicy.resolveMimeType(
        declaredFormat = declaredFormat,
        uriPath = uri.lastPathSegment ?: uri.path,
    ).mimeType

internal val TEST_EPISODES = (1..2).map { index ->
    PlayableEpisode(
        key = "fixture-$index",
        title = "Synthetic episode $index",
        uri = Uri.parse("asset:///playback/episode-$index.mp4"),
        subtitle = Uri.parse("asset:///playback/episode-$index.vtt"),
        number = index,
    )
}

internal fun smokePlaybackRequest(transport: String?): PlaybackSessionRequest {
    val fixture = when (transport) {
        "hls" -> "hls/stream.m3u8" to MimeTypes.APPLICATION_M3U8
        "dash" -> "dash/stream.mpd" to MimeTypes.APPLICATION_MPD
        else -> null
    }
    val episodes = if (fixture == null) TEST_EPISODES else listOf(
        TEST_EPISODES.first().copy(
            key = "fixture-$transport-1",
            uri = Uri.parse("asset:///playback/${fixture.first}"),
            mimeType = fixture.second,
        ),
    )
    return PlaybackSessionRequest(0L, "Smoke Test", episodes)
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
internal class Media3PlayerTransport(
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
    private var autoSelectAssSubtitles: Boolean = false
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

    fun updatePlayRequest(value: Boolean) {
        snapshot = snapshot.copy(playRequested = value)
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

    fun updateSubtitleEngineState(state: SubtitleEngineAppliedState) {
        if (snapshot.subtitleEngineState != state) {
            snapshot = snapshot.copy(subtitleEngineState = state)
        }
    }

    fun updateError(
        message: String?,
        errorKind: PlayerErrorKind = PlayerErrorKind.None,
        fallbackAvailable: Boolean = false,
        fallbackEligible: Boolean = fallbackAvailable,
        diagnosticReport: String? = null,
    ) {
        snapshot = snapshot.copy(
            errorMessage = message,
            errorKind = errorKind,
            fallbackAvailable = fallbackAvailable,
            isFallbackEligible = fallbackEligible,
            loadingStage = null,
            diagnosticReport = diagnosticReport,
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
                        val sourceMime = if (format.sampleMimeType == MimeTypes.APPLICATION_MEDIA3_CUES) {
                            format.codecs
                        } else {
                            format.sampleMimeType
                        }
                        val isAss = kind == PlayerTrackKind.Text && SubtitlePolicy.isAssOrSsaFormat(
                            mimeType = format.sampleMimeType,
                            codecs = format.codecs,
                            declaredFormat = sourceMime,
                        )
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
                            subtitleRole = if (kind == PlayerTrackKind.Text) {
                                SubtitlePolicy.classifyRole(
                                    label, format.language, format.selectionFlags and C.SELECTION_FLAG_FORCED != 0,
                                )
                            } else SubtitleTrackRole.Standard,
                            isDefault = format.selectionFlags and C.SELECTION_FLAG_DEFAULT != 0,
                            mimeType = sourceMime,
                            isAss = isAss,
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
        val activeVideoFormat = rawTracks.groups.firstOrNull { it.type == C.TRACK_TYPE_VIDEO }?.let { group ->
            (0 until group.length).firstOrNull { group.isTrackSelected(it) }?.let { group.getTrackFormat(it) }
        }
        val confirmedHeight = activeVideoFormat?.height?.takeIf { it > 0 } ?: 0
        val confirmedCodec = activeVideoFormat?.let {
            normalizeVideoCodecLabel(it.codecs) ?: normalizeVideoCodecLabel(it.sampleMimeType)
        }

        trackHandles = handles
        qualityHandles = qHandles
        snapshot = snapshot.copy(
            tracks = options,
            textDisabled = textDisabled,
            qualityOptions = qualityOptions,
            activeQualityLabel = activeQualityLabel,
            videoCodec = confirmedCodec,
            videoHeightPx = confirmedHeight,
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
        if (active.playWhenReady && active.playbackState != Player.STATE_ENDED) pause() else play()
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
                if (uniffi.native_anime_core.shouldPersistSubtitleSelection(option.isAss, autoSelectAssSubtitles)) {
                    preferText = SubtitlePolicy.encodePreference(handle.language, option.label, role = option.subtitleRole)
                }
                textDisabled = false
            }
        }
        onTrackPreferencesChanged(preferAudio, preferText, textDisabled)
        engine?.let { active ->
            val builder = active.trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(handle.trackType, false)
            if (handle.trackType == C.TRACK_TYPE_TEXT) {
                builder.clearOverridesOfType(C.TRACK_TYPE_TEXT)
            }
            active.trackSelectionParameters = builder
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

    fun applyPreferredSubtitleRole(autoSelectAss: Boolean = false) {
        this.autoSelectAssSubtitles = autoSelectAss
        val active = engine ?: return
        if (textDisabled) return

        val hasManualOverride = active.trackSelectionParameters.overrides.values.any {
            it.type == C.TRACK_TYPE_TEXT
        }
        if (hasManualOverride) return

        val textTracks = snapshot.textTracks
        if (textTracks.isEmpty()) return

        // Always keep C.TRACK_TYPE_TEXT enabled when textDisabled is false.
        // Rust prefers non-ASS when an equivalent language/role exists and selects ASS as fallback
        // on ASS-only streams so subtitles never disappear unexpectedly.
        val preferred = SubtitlePolicy.selectPreferredTrackOption(
            tracks = textTracks,
            preferredLanguage = preferText,
            textDisabled = false,
            autoSelectAss = autoSelectAss,
        ) ?: return
        if (textTracks.any { it.selected && it.id == preferred.id }) return
        val handle = trackHandles[preferred.id] ?: return
        active.trackSelectionParameters = active.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
            .clearOverridesOfType(C.TRACK_TYPE_TEXT)
            .setOverrideForType(TrackSelectionOverride(handle.trackGroup, handle.trackIndex))
            .build()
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
    fun httpStatus(error: Throwable): Int? =
        generateSequence(error) { it.cause }.take(8)
            .filterIsInstance<HttpDataSource.InvalidResponseCodeException>()
            .firstOrNull()?.responseCode

    fun isPermanentHttpStatus(responseCode: Int): Boolean =
        responseCode == 401 || responseCode == 403 || responseCode == 404 || responseCode == 410 || responseCode == 429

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
        errorCode == PlaybackException.ERROR_CODE_DRM_SCHEME_UNSUPPORTED ||
            errorCode in PlaybackException.ERROR_CODE_DRM_UNSPECIFIED..PlaybackException.ERROR_CODE_DRM_LICENSE_EXPIRED ->
            PlayerErrorKind.ProtectedMedia
        errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ||
            errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED -> PlayerErrorKind.DecoderInit
        errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED ||
            errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES ||
            errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED ||
            errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED ||
            errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED ||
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
        errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED ||
            errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED -> "The server returned invalid media data."
        errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED ||
            errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED -> "The video format is unsupported."
        errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ||
            errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED ||
            errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED ||
            errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES ->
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
    ): PlayerEngineKind = resolveEngine(
        requested = preference == PlayerEnginePreference.LibMpv,
        available = mpvAvailable,
        originScoped = false,
    )

    fun resolveCompatibleEngine(
        requestedEngine: PlayerEngineKind,
        mpvAvailable: Boolean,
        headers: Map<String, String>,
    ): PlayerEngineKind = resolveEngine(
        requested = requestedEngine == PlayerEngineKind.LibMpv,
        available = mpvAvailable,
        originScoped = PlaybackHeaderPolicy.requiresOriginScopedClient(headers),
    )

    private fun resolveEngine(requested: Boolean, available: Boolean, originScoped: Boolean): PlayerEngineKind =
        if (uniffi.native_anime_core.playbackUsesMpv(requested, available, originScoped)) {
            PlayerEngineKind.LibMpv
        } else PlayerEngineKind.Media3
}

@OptIn(UnstableApi::class)
private fun PlayerFitMode.toResizeMode(): Int = when (this) {
    PlayerFitMode.Fit -> AspectRatioFrameLayout.RESIZE_MODE_FIT
    PlayerFitMode.Crop -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
    PlayerFitMode.Stretch -> AspectRatioFrameLayout.RESIZE_MODE_FILL
}

@OptIn(UnstableApi::class)
private fun SubtitleStyleConfig.toCaptionStyleCompat(
    shadowLayer: Boolean = false,
    typeface: android.graphics.Typeface? = null,
): CaptionStyleCompat {
    val edgeType = when {
        shadowLayer || edge == SubtitleEdgePreset.DropShadow -> CaptionStyleCompat.EDGE_TYPE_DROP_SHADOW
        edge == SubtitleEdgePreset.Outline || edge == SubtitleEdgePreset.Both -> CaptionStyleCompat.EDGE_TYPE_OUTLINE
        else -> CaptionStyleCompat.EDGE_TYPE_NONE
    }
    val bgColor = if (edge == SubtitleEdgePreset.Both && !shadowLayer) android.graphics.Color.TRANSPARENT else backgroundArgb
    return CaptionStyleCompat(
        color.argb,
        bgColor,
        android.graphics.Color.TRANSPARENT,
        edgeType,
        android.graphics.Color.BLACK,
        typeface,
    )
}

internal fun Int.toPlayerPlaybackState(): PlayerPlaybackState = when (this) {
    Player.STATE_BUFFERING -> PlayerPlaybackState.Buffering
    Player.STATE_READY -> PlayerPlaybackState.Ready
    Player.STATE_ENDED -> PlayerPlaybackState.Ended
    else -> PlayerPlaybackState.Idle
}

@OptIn(UnstableApi::class)
@Composable
internal fun PlaybackScreen(
    session: PlaybackSession,
    miniPlayer: MiniPlayerController? = null,
    onMinimize: (() -> Unit)? = null,
    onExpand: (() -> Unit)? = null,
    close: () -> Unit,
) = with(session) {
    val request = session.request
    val episodes = request.episodes
    if (episodes.isEmpty()) {
        LaunchedEffect(Unit) { close() }
        return@with
    }

    val context = LocalContext.current
    val activity = LocalActivity.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val playbackPrefs = LocalStillPlaybackPreferences.current
    val motionEnabled = LocalStillMotionEnabled.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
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

    val safeIndex = index
    val episode = episodes[safeIndex]
    val resizeMode = fitMode.toResizeMode()
    var sourceSheetOpen by rememberSaveable { mutableStateOf(false) }
    var playerModalOpen by remember { mutableStateOf(false) }
    var controlsVisible by rememberSaveable { mutableStateOf(true) }
    var locked by rememberSaveable { mutableStateOf(false) }
    var interactionNonce by remember { mutableIntStateOf(0) }
    var scrubbing by remember { mutableStateOf(false) }
    val isLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val ownsFullScreen = miniPlayer == null || miniPlayer.ownsFullScreen
    val expandFraction = miniPlayer?.effectiveExpandProgress ?: 1f
    val isMinimized = miniPlayer != null && !ownsFullScreen
    val isExpanded = ownsFullScreen && expandFraction > 0.96f
    LaunchedEffect(isLandscape, miniPlayer) {
        miniPlayer?.setOrientationDestination(isLandscape)
    }
    val bumpInteraction: () -> Unit = { interactionNonce++ }
    SideEffect { configure(playbackPrefs) }

    DisposableEffect(lifecycle, session) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> setForeground(true)
                Lifecycle.Event.ON_STOP -> setForeground(false)
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    val episodeItems = remember(episodes, savedProgress, safeIndex, prefetchedEpisodeKey) {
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
                cacheLabel = if (ep.key == prefetchedEpisodeKey) "PREFETCHED" else null,
                providerName = ep.availableSources.firstOrNull { it.id == selectedSourceId }?.providerName
                    ?: ep.extensionProviderId?.substringAfterLast('.'),
            )
        }
    }

    androidx.activity.compose.PredictiveBackHandler(enabled = !isMinimized) { progressFlow ->
        try {
            progressFlow.collect { /* 1:1 gesture tracking handled by activeVideoRect controller; never scale SurfaceView */ }
            if (locked) {
                locked = false
                showFeedback("Unlocked")
            } else if (onMinimize != null) {
                onMinimize()
            } else {
                close()
            }
        } catch (_: kotlinx.coroutines.CancellationException) {
            // Cancelled back gesture leaves activeVideoRect untouched.
        }
    }

    // Apply live subtitle styling and fit mode updates to active engine (keyed on mpvTransport and media3Player so episode/source/engine switches never leave stale options).
    LaunchedEffect(playbackPrefs.subtitleStyle, fitMode, activeEngineKind, mpvTransport, media3Player) {
        if (activeEngineKind == PlayerEngineKind.LibMpv) {
            mpvTransport.applySubtitleStyle(playbackPrefs.subtitleStyle)
            mpvTransport.setFitMode(fitMode)
        } else if (media3Player != null) {
            media3Transport.applyPreferredSubtitleRole(
                autoSelectAss = playbackPrefs.subtitleStyle.autoSelectAssSubtitles,
            )
            renderSubtitleCues?.invoke(latestCueGroup.cues)
        }
    }

    // Audio focus & headphone disconnect handling for libmpv (Media3 handles its own via setAudioAttributes + setHandleAudioBecomingNoisy).
    DisposableEffect(context, activeEngineKind, mpvTransport, audioManager) {
        if (activeEngineKind != PlayerEngineKind.LibMpv || audioManager == null) {
            return@DisposableEffect onDispose {}
        }
        var resumeOnFocus = false
        val focusListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
            when (focusChange) {
                AudioManager.AUDIOFOCUS_LOSS -> {
                    resumeOnFocus = false
                    mpvTransport.pause()
                }
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                    resumeOnFocus = mpvTransport.wantsToPlay
                    mpvTransport.pause()
                }
                AudioManager.AUDIOFOCUS_GAIN -> {
                    if (resumeOnFocus && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                        mpvTransport.play()
                    }
                    resumeOnFocus = false
                }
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
        val focusObserver = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> audioManager.requestAudioFocus(focusRequest)
                Lifecycle.Event.ON_STOP -> audioManager.abandonAudioFocusRequest(focusRequest)
                else -> Unit
            }
        }
        lifecycle.addObserver(focusObserver)

        val noisyReceiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
                    resumeOnFocus = false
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
            lifecycle.removeObserver(focusObserver)
            runCatching { context.unregisterReceiver(noisyReceiver) }
            audioManager.abandonAudioFocusRequest(focusRequest)
        }
    }

    // Only hide system bars during expanded landscape playback.
    // Portrait playback and mini-player states keep transparent edge-to-edge system bars.
    val hideSystemBars = ownsFullScreen && isLandscape
    DisposableEffect(context, hideSystemBars) {
        val window = activity?.window
        val controller = window?.let { WindowCompat.getInsetsController(it, it.decorView) }
        val previous = controller?.systemBarsBehavior
        if (hideSystemBars) {
            controller?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller?.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            controller?.show(WindowInsetsCompat.Type.systemBars())
        }
        onDispose {
            controller?.show(WindowInsetsCompat.Type.systemBars())
            if (previous != null) controller.systemBarsBehavior = previous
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
        isLandscape,
        isPlaying,
        playbackState,
        hasError,
        firstFrameRendered,
        locked,
        scrubbing,
        playerModalOpen,
        interactionNonce,
        autoHideMs,
    ) {
        val touchExploration = accessibilityManager?.isTouchExplorationEnabled == true
        if (!isLandscape || !controlsVisible || locked || scrubbing || playerModalOpen || hasError ||
            !isPlaying || playbackState != PlayerPlaybackState.Ready || (!firstFrameRendered && activeEngineKind == PlayerEngineKind.Media3) || touchExploration
        ) {
            return@LaunchedEffect
        }
        delay(autoHideMs)
        controlsVisible = false
    }

    val style = playbackPrefs.subtitleStyle
    val resolvedTypeface = remember(context, style.font) {
        when (style.font) {
            SubtitleFontPreset.Default -> null
            SubtitleFontPreset.PlusJakarta -> runCatching {
                androidx.core.content.res.ResourcesCompat.getFont(context, R.font.plus_jakarta_sans_semibold)
            }.getOrNull()
            SubtitleFontPreset.SansSerif -> android.graphics.Typeface.SANS_SERIF
            SubtitleFontPreset.Serif -> android.graphics.Typeface.SERIF
            SubtitleFontPreset.Monospace -> android.graphics.Typeface.MONOSPACE
        }
    }
    val captionStyle = remember(style, resolvedTypeface) {
        style.toCaptionStyleCompat(typeface = resolvedTypeface)
    }
    val fractionalTextSize = SubtitleSizePreset.Medium.fractionalSize * style.fontScale
    var videoHeightPx by remember { mutableIntStateOf(0) }
    var hudClearancePx by remember { mutableIntStateOf(0) }
    val clearanceFraction = if (videoHeightPx > 0 && !sourceSheetOpen) {
        hudClearancePx.toFloat() / videoHeightPx
    } else {
        0f
    }
    val hudClearanceFraction = animateFloatAsState(
        targetValue = clearanceFraction.coerceIn(0f, 0.55f),
        animationSpec = if (LocalStillMotionEnabled.current) StillMotion.effectsFast else snap(),
        label = "Subtitle HUD clearance",
    )
    LaunchedEffect(activeEngineKind, mpvTransport, style.bottomMargin) {
        if (activeEngineKind == PlayerEngineKind.LibMpv) {
            snapshotFlow { (hudClearanceFraction.value * 100f).roundToInt() }
                .collect(mpvTransport::setSubtitleHudLift)
        }
    }
    val mpvPlainSubtitleView = remember { arrayOfNulls<SubtitleView>(2) }
    val subtitleViews = remember { arrayOfNulls<SubtitleView>(2) }
    fun applyCueStyleToViews(
        targets: Array<SubtitleView?>,
        cues: List<Cue>,
        preserveAss: Boolean,
        effectiveBottomMargin: Float,
    ) {
        // Use view.setBottomPaddingFraction(effectiveBottomMargin) as the single positioning knob
        // for bottom dialogue so cues are never double-shifted; only normalize negative line numbers.
        val visibleCues = if (preserveAss) cues else cues.map { cue ->
            when {
                cue.bitmap != null || cue.text == null || cue.line == Cue.DIMEN_UNSET -> cue
                cue.lineType == Cue.LINE_TYPE_NUMBER && cue.line < 0f ->
                    cue.buildUpon().setLine(Cue.DIMEN_UNSET, Cue.TYPE_UNSET).build()
                else -> cue
            }
        }
        val showSubtitles = expandFraction >= 0.85f
        val both = style.edge == SubtitleEdgePreset.Both
        targets.forEachIndexed { index, view ->
            if (view == null) return@forEachIndexed
            val shadow = index == 1
            val visible = showSubtitles && (!shadow || both)
            view.visibility = if (visible) android.view.View.VISIBLE else android.view.View.INVISIBLE
            view.setApplyEmbeddedStyles(preserveAss)
            view.setApplyEmbeddedFontSizes(preserveAss)
            view.setFractionalTextSize(fractionalTextSize)
            view.setStyle(
                if (shadow) style.toCaptionStyleCompat(shadowLayer = true, typeface = resolvedTypeface)
                else captionStyle,
            )
            view.setBottomPaddingFraction(effectiveBottomMargin)
            view.setCues(if (visible) visibleCues else emptyList())
        }
    }
    fun renderCues(cues: List<Cue>) {
        val primary = subtitleViews[0] ?: videoView?.subtitleView ?: return
        val hasSelectedAss = media3Player?.currentTracks?.groups?.any { group ->
            group.type == C.TRACK_TYPE_TEXT && (0 until group.length).any { index ->
                val format = group.getTrackFormat(index)
                val sourceMime = if (format.sampleMimeType == MimeTypes.APPLICATION_MEDIA3_CUES) {
                    format.codecs
                } else {
                    format.sampleMimeType
                }
                group.isTrackSelected(index) && SubtitlePolicy.isAssOrSsaFormat(
                    mimeType = sourceMime,
                    codecs = format.codecs,
                    declaredFormat = format.sampleMimeType,
                    uriPath = null,
                )
            }
        } == true
        val preserveAss = !style.overrideAssStyles && hasSelectedAss
        val viewportHeight = primary.height.takeIf { it > 0 } ?: videoHeightPx
        val viewportHudClearance = if (viewportHeight > 0 && videoHeightPx > 0) {
            (hudClearanceFraction.value * videoHeightPx / viewportHeight).coerceIn(0f, 0.55f)
        } else {
            hudClearanceFraction.value
        }
        val effectiveBottomMargin = resolveEffectiveSubtitleBottomMargin(
            userBottomMargin = style.bottomMargin,
            hudClearanceFraction = viewportHudClearance,
        )
        applyCueStyleToViews(subtitleViews, cues, preserveAss, effectiveBottomMargin)
        val outline = style.edge == SubtitleEdgePreset.Outline || style.edge == SubtitleEdgePreset.Both
        val shadow = style.edge == SubtitleEdgePreset.DropShadow || style.edge == SubtitleEdgePreset.Both
        media3Transport.updateSubtitleEngineState(
            SubtitleEngineAppliedState(
                engine = PlayerEngineKind.Media3,
                overrideMode = if (preserveAss) "no" else "strip",
                fontFamily = style.font.label,
                fontScale = style.fontScale,
                colorHex = style.color.mpvColorHex,
                outlineSize = if (outline) 1.5 else 0.0,
                shadowOffset = if (shadow) 1.5 else 0.0,
                borderStyle = if (style.boxOpacity > 0f) "background-box" else "outline-and-shadow",
                backColorHex = "#%08X".format(java.util.Locale.US, style.backgroundArgb),
                subPos = resolveMpvSubPos(effectiveBottomMargin),
                delayMs = style.delayMs,
                verified = true,
            ),
        )
    }

    var videoZoom by remember { androidx.compose.runtime.mutableFloatStateOf(1f) }
    var videoPanX by remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
    var videoPanY by remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
    var activeVideoCornerPx by remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
    LaunchedEffect(isLandscape, fitMode, isMinimized) {
        videoZoom = 1f
        videoPanX = 0f
        videoPanY = 0f
    }

    val currentVideoContent by rememberUpdatedState<@Composable () -> Unit> {
        val pinchModifier = if (isExpanded && !locked) {
            Modifier.pointerInput(isExpanded, locked) {
                awaitEachGesture {
                    while (true) {
                        val event = awaitPointerEvent()
                        if (event.changes.count { it.pressed } >= 2) {
                            val zoomChange = event.calculateZoom()
                            val panChange = event.calculatePan()
                            val nextZoom = (videoZoom * zoomChange).coerceIn(1f, 2.5f)
                            videoZoom = nextZoom
                            if (nextZoom > 1.01f) {
                                val maxPanX = size.width * (nextZoom - 1f) * 0.5f
                                val maxPanY = size.height * (nextZoom - 1f) * 0.5f
                                videoPanX = (videoPanX + panChange.x).coerceIn(-maxPanX, maxPanX)
                                videoPanY = (videoPanY + panChange.y).coerceIn(-maxPanY, maxPanY)
                            } else {
                                videoPanX = 0f
                                videoPanY = 0f
                            }
                            event.changes.forEach { it.consume() }
                        }
                        if (event.changes.none { it.pressed }) break
                    }
                }
            }
        } else {
            Modifier
        }
        Box(Modifier.fillMaxSize().onSizeChanged { videoHeightPx = it.height }.then(pinchModifier)) {
            val videoTransformModifier = if (videoZoom > 1.001f && isExpanded) {
                Modifier.fillMaxSize().graphicsLayer {
                    scaleX = videoZoom
                    scaleY = videoZoom
                    translationX = videoPanX
                    translationY = videoPanY
                }
            } else {
                Modifier.fillMaxSize()
            }
            if (activeEngineKind == PlayerEngineKind.LibMpv) {
                val mpvPlainCues = mpvTransport.plainSubtitleCues
                val mpvViewportMargin = resolveEffectiveSubtitleBottomMargin(
                    userBottomMargin = style.bottomMargin,
                    hudClearanceFraction = hudClearanceFraction.value,
                )
                Box(Modifier.fillMaxSize()) {
                    androidx.compose.runtime.key(mpvTransport) {
                        MpvVideoSurface(
                            transport = mpvTransport,
                            modifier = videoTransformModifier,
                            cornerRadiusPx = activeVideoCornerPx,
                        )
                    }
                    // Zangetsu plain-mode overlay: renders Spyou-MPV sub-text with Android SubtitleView
                    // when overrideAssStyles is enabled and the active track is text (not bitmap).
                    AndroidView(
                        factory = { viewContext ->
                            android.widget.FrameLayout(viewContext).apply {
                                isClickable = false
                                isFocusable = false
                                importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO
                                for (layer in 1 downTo 0) {
                                    mpvPlainSubtitleView[layer] = SubtitleView(viewContext).also { view ->
                                        addView(view, android.widget.FrameLayout.LayoutParams(-1, -1))
                                    }
                                }
                            }
                        },
                        modifier = Modifier.fillMaxSize(),
                        update = {
                            applyCueStyleToViews(
                                targets = mpvPlainSubtitleView,
                                cues = mpvPlainCues,
                                preserveAss = false,
                                effectiveBottomMargin = mpvViewportMargin,
                            )
                        },
                        onRelease = {
                            mpvPlainSubtitleView.fill(null)
                        },
                    )
                }
            } else {
                Box(Modifier.fillMaxSize()) {
                    AndroidView(
                        factory = { viewContext ->
                            PlayerView(viewContext).apply {
                                setBackgroundColor(android.graphics.Color.BLACK)
                                useController = false
                                videoView?.player = null
                                videoView = this
                                this.player = media3Player
                                this.resizeMode = resizeMode
                                if (android.os.Build.VERSION.SDK_INT >= 31) {
                                    tag = activeVideoCornerPx
                                    outlineProvider = object : android.view.ViewOutlineProvider() {
                                        override fun getOutline(view: android.view.View, outline: android.graphics.Outline) {
                                            val r = (view.tag as? Float ?: 0f).coerceAtLeast(0f)
                                            outline.setRoundRect(0, 0, view.width, view.height, r)
                                        }
                                    }
                                    clipToOutline = activeVideoCornerPx > 0.5f
                                }
                                // Reparent stock SubtitleView out of AspectRatioFrameLayout into the root
                                // PlayerView viewport (Zangetsu pattern) so cues never detach or distort.
                                keepSubtitlesInViewport()
                                subtitleViews[0] = subtitleView
                                renderSubtitleCues = ::renderCues
                                subtitleOverlayDiagnostics = {
                                    subtitleViews[0]?.let { v ->
                                        "reparented=${v.parent === this} vis=${v.visibility == android.view.View.VISIBLE} size=${v.width}x${v.height} shadowVis=${subtitleViews[1]?.visibility == android.view.View.VISIBLE}"
                                    } ?: "attached=false"
                                }
                            }
                        },
                        modifier = Modifier.fillMaxSize(),
                        update = {
                            if (it.player !== media3Player) it.player = media3Player
                            if (it.resizeMode != resizeMode) it.resizeMode = resizeMode
                            it.keepSubtitlesInViewport()
                            // Apply pinch-zoom/pan strictly to exo_content_frame so reparented subtitles stay screen-aligned.
                            val contentFrame = it.findViewById<android.view.View>(androidx.media3.ui.R.id.exo_content_frame)
                            if (contentFrame != null) {
                                val applyZoom = videoZoom > 1.001f && isExpanded
                                contentFrame.scaleX = if (applyZoom) videoZoom else 1f
                                contentFrame.scaleY = if (applyZoom) videoZoom else 1f
                                contentFrame.translationX = if (applyZoom) videoPanX else 0f
                                contentFrame.translationY = if (applyZoom) videoPanY else 0f
                            }
                            if (android.os.Build.VERSION.SDK_INT >= 31) {
                                val prev = it.tag as? Float ?: -1f
                                if (kotlin.math.abs(prev - activeVideoCornerPx) > 0.5f) {
                                    it.tag = activeVideoCornerPx
                                    it.clipToOutline = activeVideoCornerPx > 0.5f
                                    it.invalidateOutline()
                                }
                            }
                            subtitleViews[0] = it.subtitleView
                            renderSubtitleCues = ::renderCues
                            subtitleOverlayDiagnostics = {
                                subtitleViews[0]?.let { v ->
                                    "reparented=${v.parent === it} vis=${v.visibility == android.view.View.VISIBLE} size=${v.width}x${v.height} shadowVis=${subtitleViews[1]?.visibility == android.view.View.VISIBLE}"
                                } ?: "attached=false"
                            }
                            renderCues(latestCueGroup.cues)
                        },
                        onRelease = {
                            renderSubtitleCues = null
                            subtitleOverlayDiagnostics = null
                            subtitleViews[0] = null
                            it.player = null
                            if (videoView === it) {
                                videoView = null
                            }
                        },
                    )
                    // Persistent shadow layer for the "Both" edge preset (never unmounted so cues stay smooth).
                    AndroidView(
                        factory = { viewContext ->
                            SubtitleView(viewContext).apply {
                                isClickable = false
                                isFocusable = false
                                importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO
                                subtitleViews[1] = this
                            }
                        },
                        modifier = Modifier.fillMaxSize(),
                        update = {
                            subtitleViews[1] = it
                            renderCues(latestCueGroup.cues)
                        },
                        onRelease = {
                            subtitleViews[1] = null
                        },
                    )
                }
            }
        }
    }
    val video = remember { movableContentOf { currentVideoContent() } }

    val isMoviePlayback = request.format.equals("MOVIE", ignoreCase = true)
    val displayEpNum = episode.number.takeIf { it > 0 } ?: (safeIndex + 1)
    val miniHeaderLabels = remember(request.animeTitle, displayEpNum, episode.title, episodes.size, isMoviePlayback) {
        EpisodeDisplayResolver.resolvePlayerHeaderLabels(
            animeTitle = request.animeTitle,
            episodeNumber = displayEpNum,
            episodeTitle = episode.title,
            totalEpisodes = episodes.size,
            isMovie = isMoviePlayback,
        )
    }
    val miniEpisodeLabel = miniHeaderLabels.secondaryTitle

    val expandedChromeAlpha = if (miniPlayer == null) 1f else ((expandFraction - 0.25f) / 0.75f).coerceIn(0f, 1f)
    val miniChromeAlpha = if (miniPlayer == null) 0f else (1f - (expandFraction / 0.55f)).coerceIn(0f, 1f)
    val palette = LocalStillPalette.current

    val expandedVideoCornerDp = if (isLandscape) 0.dp else 22.dp
    val videoCornerDp = if (miniPlayer == null) {
        expandedVideoCornerDp
    } else {
        MiniPlayerPhysics.interpolateRadius(
            mini = MiniPlayerVideoCornerRadius,
            expanded = expandedVideoCornerDp,
            fraction = expandFraction,
        )
    }

    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize()) {
        val density = androidx.compose.ui.platform.LocalDensity.current
        val layoutDirection = androidx.compose.ui.platform.LocalLayoutDirection.current
        val rootWidthPx = with(density) { maxWidth.toPx() }.coerceAtLeast(1f)
        val rootHeightPx = with(density) { maxHeight.toPx() }.coerceAtLeast(1f)

        val safeInsets = WindowInsets.safeDrawing.asPaddingValues()
        val bottomInsetPx = with(density) { safeInsets.calculateBottomPadding().toPx() }
        val leftInsetPx = with(density) { safeInsets.calculateLeftPadding(layoutDirection).toPx() }
        val rightInsetPx = with(density) { safeInsets.calculateRightPadding(layoutDirection).toPx() }
        val topInsetPx = with(density) { safeInsets.calculateTopPadding().toPx() }

        val miniCardHeightPx = with(density) { MiniPlayerCardHeight.toPx() }
        val miniMarginPx = with(density) { MiniPlayerHorizontalMargin.toPx() }
        val miniBottomClearancePx = bottomInsetPx + with(density) { 82.dp.toPx() }
        val miniCardRect = MiniPlayerPhysics.resolveMiniCardBounds(
            measured = miniPlayer?.measuredMiniCardBounds,
            rootWidthPx = rootWidthPx,
            rootHeightPx = rootHeightPx,
            horizontalMarginPx = miniMarginPx,
            cardHeightPx = miniCardHeightPx,
            bottomClearancePx = miniBottomClearancePx,
        )
        val miniVideoRect = MiniPlayerPhysics.resolveMiniVideoBounds(
            cardBounds = miniCardRect,
            measuredVideo = miniPlayer?.measuredMiniVideoBounds,
            insetPx = with(density) { MiniPlayerVideoInset.toPx() },
            videoWidthPx = with(density) { MiniPlayerVideoWidth.toPx() },
            videoHeightPx = with(density) { MiniPlayerVideoHeight.toPx() },
        )

        val measuredExpanded = miniPlayer?.measuredExpandedVideoBounds
        val validExpanded = measuredExpanded != null &&
            measuredExpanded.width >= 160f &&
            measuredExpanded.height >= 90f &&
            measuredExpanded.right <= rootWidthPx + 4f &&
            measuredExpanded.bottom <= rootHeightPx + 4f &&
            if (isLandscape) {
                measuredExpanded.height >= rootHeightPx * 0.7f
            } else {
                measuredExpanded.height < rootHeightPx * 0.75f
            }
        val expandedVideoRect = if (validExpanded) {
            measuredExpanded
        } else if (isLandscape) {
            androidx.compose.ui.geometry.Rect(0f, 0f, rootWidthPx, rootHeightPx)
        } else {
            MiniPlayerPhysics.computeDefaultPortraitVideoRect(
                rootWidthPx = rootWidthPx,
                leftInsetPx = leftInsetPx,
                rightInsetPx = rightInsetPx,
                topInsetPx = topInsetPx,
                horizontalPaddingPx = with(density) { 12.dp.toPx() },
                verticalPaddingPx = with(density) { 10.dp.toPx() },
                headerHeightPx = with(density) { 52.dp.toPx() },
                sectionSpacingPx = with(density) { 10.dp.toPx() },
            )
        }

        val activeVideoRect = if (miniPlayer == null || expandFraction >= 0.999f) {
            expandedVideoRect
        } else {
            MiniPlayerPhysics.interpolateRect(miniVideoRect, expandedVideoRect, expandFraction)
        }
        val dragTravelPx = (miniVideoRect.top - expandedVideoRect.top).let { kotlin.math.abs(it) }.coerceAtLeast(with(density) { 180.dp.toPx() })
        val dismissFactor = if (miniPlayer == null) 0f else (1f - (expandFraction / 0.15f)).coerceIn(0f, 1f)
        val dismissX = (miniPlayer?.effectiveDismissX ?: 0f) * dismissFactor
        val dismissY = (miniPlayer?.effectiveDismissY ?: 0f) * dismissFactor
        val dismissAlpha = if (miniPlayer == null) 1f else if (expandFraction < 0.25f) miniPlayer.effectiveDismissAlpha else 1f
        val cornerPx = with(density) { videoCornerDp.toPx() }
        SideEffect { activeVideoCornerPx = cornerPx }

        val dragDownToMinimizeModifier = if (miniPlayer != null && onMinimize != null && !locked && !playerModalOpen && ownsFullScreen) {
            Modifier.pointerInput(motionEnabled, locked, playerModalOpen, ownsFullScreen, dragTravelPx) {
                val touchSlop = viewConfiguration.touchSlop
                val tracker = androidx.compose.ui.input.pointer.util.VelocityTracker()
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val inTopZone = down.position.y < (if (isLandscape) size.height * 0.22f else expandedVideoRect.bottom)
                    if (!inTopZone) return@awaitEachGesture
                    var dragging = false
                    var totalDx = 0f
                    var totalDy = 0f
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id }
                        if (change == null) {
                            if (dragging) miniPlayer.cancelDrag(scope, motionEnabled)
                            break
                        }
                        if (!change.pressed) {
                            if (dragging) {
                                val velY = tracker.calculateVelocity().y
                                miniPlayer.endExpandDrag(
                                    scope = scope,
                                    motionEnabled = motionEnabled,
                                    velocityY = velY,
                                    travelPx = dragTravelPx,
                                    onMinimizeStart = {
                                        activity?.let { act ->
                                            if (isLandscape) act.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                                        }
                                    },
                                    onExpandStart = { onExpand?.invoke() },
                                )
                            }
                            break
                        }
                        totalDx = change.position.x - down.position.x
                        totalDy = change.position.y - down.position.y
                        if (!dragging) {
                            if (kotlin.math.abs(totalDx) > touchSlop && kotlin.math.abs(totalDx) > kotlin.math.abs(totalDy)) break
                            if (totalDy > touchSlop * 1.4f && totalDy > kotlin.math.abs(totalDx) * 1.4f) {
                                dragging = true
                                miniPlayer.beginDrag()
                                tracker.resetTracking()
                                tracker.addPosition(change.uptimeMillis, change.position)
                            }
                        }
                        if (dragging) {
                            change.consume()
                            tracker.addPosition(change.uptimeMillis, change.position)
                            val progress = MiniPlayerPhysics.computeExpandProgressAfterDrag(
                                startProgress = 1f,
                                deltaY = totalDy.coerceAtLeast(0f),
                                dragRangePx = dragTravelPx,
                            )
                            miniPlayer.dragExpandProgressTo(progress)
                        }
                    }
                }
            }
        } else {
            Modifier
        }

        // Layer 0: Fullscreen backdrop scrim; consumes touches immediately while expanding/expanded so Home never leaks input.
        if (miniPlayer == null || expandFraction > 0.01f || ownsFullScreen) {
            val blockHome = miniPlayer == null || ownsFullScreen || expandFraction > 0.12f
            Box(
                Modifier
                    .fillMaxSize()
                    .zIndex(0f)
                    .graphicsLayer { alpha = if (miniPlayer == null) 1f else expandFraction.coerceIn(0f, 1f) }
                    .background(if (isLandscape) Color.Black else palette.background)
                    .then(
                        if (blockHome) {
                            Modifier.pointerInput(Unit) {
                                awaitEachGesture {
                                    awaitFirstDown(requireUnconsumed = false)
                                }
                            }
                        } else {
                            Modifier
                        },
                    ),
            )
        }

        // Layer 1: Floating mini-player card chrome (background, text, controls, progress bar) without duplicating video.
        if (miniPlayer != null && miniChromeAlpha > 0.01f) {
            MiniPlayerCardChrome(
                title = request.animeTitle,
                episodeLabel = miniEpisodeLabel,
                isPlaying = activeTransport.snapshot.isPlaying,
                isBuffering = activeTransport.snapshot.state == PlayerPlaybackState.Buffering,
                positionMs = activeTransport.positionMs,
                bufferedPositionMs = activeTransport.bufferedPositionMs,
                durationMs = activeTransport.snapshot.durationMs,
                controller = miniPlayer,
                onExpand = { onExpand?.invoke() },
                onTogglePlayback = ::togglePlayback,
                onClose = close,
                onVideoSlotPositioned = { bounds -> miniPlayer.measuredMiniVideoBounds = bounds },
                dragTravelPx = dragTravelPx,
                modifier = Modifier
                    .zIndex(1f)
                    .graphicsLayer {
                        translationX = miniCardRect.left
                        translationY = miniCardRect.top
                    }
                    .then(
                        with(density) {
                            Modifier.size(miniCardRect.width.toDp(), miniCardRect.height.toDp())
                        },
                    ),
                alpha = miniChromeAlpha,
            )
        }

        // Layer 2: SINGLE live video viewport placed directly at activeVideoRect (no whole-screen scaleX/scaleY, no duplicate SurfaceView).
        val miniVideoTapModifier = if (miniPlayer != null && !ownsFullScreen && !miniPlayer.isDismissing && expandFraction < 0.2f) {
            Modifier.pointerInput(onExpand) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val startPos = down.position
                    val touchSlop = viewConfiguration.touchSlop
                    var moved = false
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed) {
                            if (!moved) onExpand?.invoke()
                            break
                        }
                        if ((change.position - startPos).getDistance() > touchSlop) moved = true
                    }
                }
            }
        } else {
            Modifier
        }
        Box(
            modifier = Modifier
                .zIndex(2f)
                .graphicsLayer {
                    translationX = activeVideoRect.left + dismissX
                    translationY = activeVideoRect.top + dismissY
                    alpha = dismissAlpha
                    if (cornerPx > 0.5f) {
                        clip = true
                        shape = androidx.compose.foundation.shape.RoundedCornerShape(videoCornerDp)
                    }
                }
                .then(
                    with(density) {
                        Modifier.size(
                            activeVideoRect.width.coerceAtLeast(1f).toDp(),
                            activeVideoRect.height.coerceAtLeast(1f).toDp(),
                        )
                    },
                )
                .background(Color.Black)
                .then(miniVideoTapModifier),
        ) {
            video()
        }

        // Layer 3: Expanded player chrome & portrait episode browser (transparent video slot so Layer 2 stays visible).
        if (miniPlayer == null || expandFraction > 0.04f) {
            Box(
                Modifier
                    .fillMaxSize()
                    .zIndex(3f)
                    .graphicsLayer { alpha = expandedChromeAlpha }
                    .then(dragDownToMinimizeModifier),
            ) {
                PlayerControlsOverlay(
                    transport = activeTransport,
                    animeTitle = request.animeTitle,
                    animeId = request.animeId,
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
                    blur = false,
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
                    onFeedback = ::showFeedback,
                    onBack = onMinimize ?: close,
                    onSetFitMode = { mode ->
                        fitMode = mode
                        persist()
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
                        controlsVisible = true
                        bumpInteraction()
                        if (activity != null) {
                            val target = if (isLandscape) {
                                ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                            } else {
                                ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                            }
                            activity.requestedOrientation = target
                            orientationOverride = target
                            miniPlayer?.setOrientationDestination(!isLandscape)
                            persist()
                        } else {
                            showFeedback("Rotate device for landscape")
                        }
                    },
                    onSelectEpisode = { nextIndex ->
                        bumpInteraction()
                        selectEpisode(nextIndex)
                    },
                    onSwitchToFallbackEngine = {
                        bumpInteraction()
                        switchEngine(PlayerEngineKind.LibMpv, true)
                    },
                    onTogglePlayback = ::togglePlayback,
                    pendingPlayRequested = pendingPlayRequested,
                    hasSources = episode.extensionProviderId != null,
                    currentSource = availableSources.firstOrNull { it.id == selectedSourceId },
                    sourceSheetOpen = sourceSheetOpen,
                    onModalChanged = { playerModalOpen = it },
                    onSubtitleClearanceChanged = { hudClearancePx = it },
                    onOpenSources = {
                        bumpInteraction()
                        sourceSheetOpen = true
                    },
                    onBuildDiagnostics = { buildDiagnosticsReport() },
                    onMinimize = onMinimize,
                    minimized = miniPlayer != null && expandFraction < 0.85f,
                    externalVideoHost = true,
                    onVideoBoundsChanged = { bounds -> miniPlayer?.measuredExpandedVideoBounds = bounds },
                    isMovie = isMoviePlayback,
                    video = {},
                )

                if (sourceSheetOpen) {
                    SourceSelectorSheet(
                        sources = availableSources,
                        selectedId = selectedSourceId,
                        providers = sourceProviders,
                        outcomes = sourceOutcomes,
                        loading = findingSources,
                        onSelect = { chosen ->
                            sourceSheetOpen = false
                            selectSource(chosen)
                        },
                        onTryProvider = ::tryProvider,
                        onRetry = ::retryResolution,
                        onDismiss = { sourceSheetOpen = false },
                    )
                }
            }
        }
    }
}

internal fun resolveMpvReadableUri(context: Context, uri: Uri): Uri {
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

/**
 * Reparents PlayerView's stock SubtitleView out of AspectRatioFrameLayout directly into the root
 * PlayerView viewport (matching Spyou/Zangetsu's SubtitleViewport.kt) so aspect ratio, crop,
 * stretch, orientation, and mini-player transitions never detach or distort subtitles.
 */
@OptIn(UnstableApi::class)
internal fun PlayerView.keepSubtitlesInViewport() {
    val subtitles = subtitleView ?: return
    if (subtitles.parent === this) return
    val parent = subtitles.parent as? android.view.ViewGroup ?: return
    val content = findViewById<android.view.View>(androidx.media3.ui.R.id.exo_content_frame) ?: return
    val contentIndex = indexOfChild(content)
    if (contentIndex < 0) return
    parent.removeView(subtitles)
    addView(
        subtitles,
        contentIndex + 1,
        android.widget.FrameLayout.LayoutParams(
            android.view.ViewGroup.LayoutParams.MATCH_PARENT,
            android.view.ViewGroup.LayoutParams.MATCH_PARENT,
        ),
    )
}
