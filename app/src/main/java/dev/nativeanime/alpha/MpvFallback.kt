package dev.nativeanime.alpha

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.annotation.Keep
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableLongState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.PlaybackException
import java.io.File
import java.security.KeyStore
import java.util.Base64
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import org.json.JSONArray

internal enum class PlayerEngineKind(val label: String) {
    Media3("Media3 ExoPlayer"),
    LibMpv("libmpv (compatibility)"),
}

/**
 * Lazy native bridge probe for the optional libmpv compatibility engine.
 *
 * Guarantees:
 * - No libmpv shared library is loaded during startup or ordinary Media3 playback.
 * - Calling [isAvailable] or [isUserSelectable] never throws [UnsatisfiedLinkError] into Compose or Media3.
 * - Full native libmpv playback activates only when the STILL `mpv_still`
 *   JNI library is packaged for the current ABI AND its JNI playback symbols resolve cleanly.
 */
internal object MpvEngineBridge {
    private const val TAG = "StillMpv"
    private const val LIBRARY_NAME = "mpv_still"

    private val probed = AtomicBoolean(false)

    @Volatile
    private var loaded: Boolean = false

    @Volatile
    private var symbolsVerified: Boolean = false

    val isAvailable: Boolean
        get() {
            if (!probed.get()) {
                probe()
            }
            return loaded && symbolsVerified
        }

    val isPlayable: Boolean
        get() = isAvailable

    val isUserSelectable: Boolean
        get() = isAvailable

    fun probe(): Boolean {
        if (probed.compareAndSet(false, true)) {
            val libraryLoaded = try {
                System.loadLibrary(LIBRARY_NAME)
                true
            } catch (_: UnsatisfiedLinkError) {
                logInfo("Optional native libmpv library not packaged; staying on Media3.")
                false
            } catch (error: SecurityException) {
                logWarn("Blocked loading optional libmpv library", error)
                false
            }
            val verified = if (libraryLoaded) {
                try {
                    nativeProtocolVersion() > 0 && nativeHasPlaybackSymbols()
                } catch (_: UnsatisfiedLinkError) {
                    logWarn("Native libmpv library loaded without required JNI playback symbols.", null)
                    false
                } catch (_: LinkageError) {
                    logWarn("Native libmpv JNI linkage check failed.", null)
                    false
                }
            } else {
                false
            }
            loaded = libraryLoaded
            symbolsVerified = verified
        }
        return loaded && symbolsVerified
    }

    @Keep
    @JvmStatic
    private external fun nativeProtocolVersion(): Int

    @Keep
    @JvmStatic
    private external fun nativeHasPlaybackSymbols(): Boolean

    /**
     * Checks whether [uri] is eligible for the libmpv transport policy:
     * local QA fixtures and authorized direct HTTPS media only.
     */
    fun isUriEligible(uri: Uri): Boolean =
        isEligibleTarget(uri.scheme, uri.host, uri.path, uri.userInfo)

    internal fun isEligibleTarget(
        scheme: String?,
        host: String?,
        path: String?,
        userInfo: String? = null,
    ): Boolean {
        val normalized = scheme?.lowercase(Locale.US) ?: return false
        return when (normalized) {
            "https" -> !host.isNullOrBlank() && userInfo.isNullOrEmpty()
            "asset", "file", "content" -> !path.isNullOrBlank()
            else -> false
        }
    }

    private fun logInfo(message: String) {
        try {
            Log.i(TAG, message)
        } catch (_: RuntimeException) {
            // Android Log stub is unmocked under plain JVM unit tests.
        }
    }

    private fun logWarn(message: String, error: Throwable?) {
        try {
            if (error != null) Log.w(TAG, message, error) else Log.w(TAG, message)
        } catch (_: RuntimeException) {
            // Android Log stub is unmocked under plain JVM unit tests.
        }
    }
}

/**
 * Decides whether a Media3 failure qualifies for a single compatibility fallback to libmpv.
 *
 * Never triggers an automatic loop and excludes DRM, access-denied, TLS, and network errors.
 */
internal object MpvFallbackPolicy {
    fun shouldOfferFallback(
        currentEngine: PlayerEngineKind,
        alreadyAttempted: Boolean,
        errorCode: Int,
        uri: Uri,
    ): Boolean = shouldOfferFallbackForTarget(
        currentEngine = currentEngine,
        alreadyAttempted = alreadyAttempted,
        errorCode = errorCode,
        scheme = uri.scheme,
        host = uri.host,
        path = uri.path,
        userInfo = uri.userInfo,
        bridgeAvailable = MpvEngineBridge.isAvailable,
    )

    internal fun isDecoderOrFormatError(errorCode: Int): Boolean = when (errorCode) {
        PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
        PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED,
        -> true
        else -> false
    }

    internal fun shouldOfferFallbackForTarget(
        currentEngine: PlayerEngineKind,
        alreadyAttempted: Boolean,
        errorCode: Int,
        scheme: String?,
        host: String?,
        path: String?,
        userInfo: String? = null,
        bridgeAvailable: Boolean,
    ): Boolean {
        if (!bridgeAvailable) return false
        if (currentEngine != PlayerEngineKind.Media3) return false
        if (alreadyAttempted) return false
        if (!MpvEngineBridge.isEligibleTarget(scheme, host, path, userInfo)) return false
        return isDecoderOrFormatError(errorCode)
    }
}

internal interface MpvNativeCallback {
    @Keep fun onPropertyFlag(name: String, value: Boolean)
    @Keep fun onPropertyDouble(name: String, value: Double)
    @Keep fun onPropertyLong(name: String, value: Long)
    @Keep fun onPropertyString(name: String, value: String)
    @Keep fun onTrackListJson(json: String)
    @Keep fun onMpvEvent(eventId: Int, errorCode: Int, errorMessage: String)
}

internal object MpvNative {
    @Keep
    @JvmStatic
    external fun nativeCreate(callbackTarget: MpvNativeCallback, configDir: String?): Long

    @Keep
    @JvmStatic
    external fun nativeAttachSurface(handle: Long, surface: Surface)

    @Keep
    @JvmStatic
    external fun nativeDetachSurface(handle: Long)

    @Keep
    @JvmStatic
    external fun nativeSetSurfaceSize(handle: Long, width: Int, height: Int)

    @Keep
    @JvmStatic
    external fun nativeCommand(handle: Long, args: Array<String>): Int

    @Keep
    @JvmStatic
    external fun nativeSetPropertyString(handle: Long, name: String, value: String): Int

    @Keep
    @JvmStatic
    external fun nativeSetPropertyDouble(handle: Long, name: String, value: Double): Int

    @Keep
    @JvmStatic
    external fun nativeSetPropertyFlag(handle: Long, name: String, value: Boolean): Int

    @Keep
    @JvmStatic
    external fun nativeGetPropertyString(handle: Long, name: String): String?

    @Keep
    @JvmStatic
    external fun nativeDestroy(handle: Long)
}

internal class MpvPlayerTransport(
    initialSpeed: Float,
    initialTextDisabled: Boolean,
) : PlayerTransport, MpvNativeCallback {

    companion object {
        private const val TAG = "StillMpvTransport"
        internal const val MPV_EVENT_NONE = 0
        internal const val MPV_EVENT_SHUTDOWN = 1
        internal const val MPV_EVENT_LOG_MESSAGE = 2
        internal const val MPV_EVENT_START_FILE = 6
        internal const val MPV_EVENT_END_FILE = 7
        internal const val MPV_EVENT_FILE_LOADED = 8
        internal const val MPV_EVENT_VIDEO_RECONFIG = 17
        internal const val MPV_EVENT_AUDIO_RECONFIG = 18
        internal const val MPV_EVENT_SEEK = 20
        internal const val MPV_EVENT_PLAYBACK_RESTART = 21
        internal const val MPV_EVENT_PROPERTY_CHANGE = 22
        private const val MAX_RECENT_LOG_LINES = 6
    }

    override var snapshot by mutableStateOf(
        PlayerPlaybackSnapshot(
            speed = sanitizePlaybackSpeed(initialSpeed),
            textDisabled = initialTextDisabled,
            engine = PlayerEngineKind.LibMpv,
            fallbackAvailable = false,
            loadingStage = "Initializing libmpv",
        ),
    )
        private set

    override val positionMs: MutableLongState = mutableLongStateOf(0L)
    override val bufferedPositionMs: MutableLongState = mutableLongStateOf(0L)

    var onResolveRetry: (() -> Unit)? = null
    var onSpeedChanged: (Float) -> Unit = {}
    var onTrackPreferencesChanged: (preferAudio: String?, preferText: String?, textDisabled: Boolean) -> Unit =
        { _, _, _ -> }
    var onEpisodeCompleted: (durationMs: Long) -> Unit = {}

    private val mainHandler = Handler(Looper.getMainLooper())
    private val destroyed = AtomicBoolean(false)

    @Volatile
    private var handle: Long = 0L

    private var currentUri: Uri? = null
    private var currentStyle = SubtitleStyleConfig()
    private var currentCaBundle: String? = null
    private var currentFit = PlayerFitMode.Fit
    private var primarySubtitleId: String? = null
    private var secondarySubtitleId = "no"
    private var currentHeaders: Map<String, String> = emptyMap()
    private var currentSubtitles: List<ExternalPlaybackSubtitle> = emptyList()
    private var playbackRestarted = false
    private var videoWidth = 0L
    private var contentFrameRate = 0f
    private var externalSubtitleAdded: Boolean = false
    private var preferAudio: String? = null
    private var preferText: String? = null
    private var textDisabled: Boolean = initialTextDisabled
    private var hwdecFallbackAttempted: Boolean = false
    private var activeHwdecMode: String = "mediacodec"
    private var requestedPlay = false
    private var paused: Boolean = true
    private var pausedForCache: Boolean = false
    private var eofReached: Boolean = false
    private var fileLoaded: Boolean = false
    private var lastLoadError: PlayerErrorKind? = null
    private val recentErrorLogs = ArrayDeque<String>(MAX_RECENT_LOG_LINES)
    private var completedNotified: Boolean = false
    private var activeSurfaceOwner: Any? = null
    private var activeSurface: Surface? = null
    private var activeSurfaceWidth: Int = 0
    private var activeSurfaceHeight: Int = 0

    fun recentLogsSnapshot(): List<String> = synchronized(recentErrorLogs) {
        recentErrorLogs.toList()
    }

    private fun ensureCreated(configDir: String?): Boolean {
        if (destroyed.get()) return false
        if (handle != 0L) return true
        if (!MpvEngineBridge.isAvailable) return false
        val created = MpvNative.nativeCreate(this, configDir)
        if (created == 0L) {
            snapshot = snapshot.copy(
                state = PlayerPlaybackState.Idle,
                errorMessage = "Native libmpv failed to initialize.",
                errorKind = PlayerErrorKind.DecoderInit,
                loadingStage = null,
            )
            return false
        }
        handle = created
        val surface = activeSurface
        if (surface != null && surface.isValid) {
            MpvNative.nativeAttachSurface(created, surface)
            if (activeSurfaceWidth > 0 && activeSurfaceHeight > 0) {
                MpvNative.nativeSetSurfaceSize(created, activeSurfaceWidth, activeSurfaceHeight)
            }
        }
        return true
    }

    fun attachSurface(owner: Any, surface: Surface, width: Int, height: Int) {
        if (destroyed.get()) return
        activeSurfaceOwner = owner
        activeSurface = surface
        applySurfaceFrameRate()
        if (width > 0) activeSurfaceWidth = width
        if (height > 0) activeSurfaceHeight = height
        val h = handle
        if (h == 0L) return
        MpvNative.nativeAttachSurface(h, surface)
        if (width > 0 && height > 0) {
            MpvNative.nativeSetSurfaceSize(h, width, height)
        }
    }

    private fun applySurfaceFrameRate() {
        if (Build.VERSION.SDK_INT < 30) return
        val surface = activeSurface?.takeIf { it.isValid } ?: return
        try {
            if (Build.VERSION.SDK_INT >= 31) {
                surface.setFrameRate(contentFrameRate, Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE,
                    Surface.CHANGE_FRAME_RATE_ONLY_IF_SEAMLESS)
            } else {
                surface.setFrameRate(contentFrameRate, Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE)
            }
        } catch (_: IllegalStateException) {
            // The surface was detached before the display hint arrived.
        }
    }

    fun updateSurfaceSize(owner: Any, width: Int, height: Int) {
        if (activeSurfaceOwner !== owner) return
        if (width > 0) activeSurfaceWidth = width
        if (height > 0) activeSurfaceHeight = height
        val h = handle
        if (h == 0L || destroyed.get() || width <= 0 || height <= 0) return
        MpvNative.nativeSetSurfaceSize(h, width, height)
    }

    fun detachSurface(owner: Any) {
        if (activeSurfaceOwner !== owner) return
        activeSurfaceOwner = null
        activeSurface = null
        activeSurfaceWidth = 0
        activeSurfaceHeight = 0
        val h = handle
        if (h == 0L || destroyed.get()) return
        MpvNative.nativeDetachSurface(h)
    }

    fun loadMedia(
        uri: Uri,
        headers: Map<String, String> = emptyMap(),
        subtitles: List<ExternalPlaybackSubtitle> = emptyList(),
        startPositionMs: Long = 0L,
        playWhenReady: Boolean = true,
        speed: Float = snapshot.speed,
        preferAudio: String? = this.preferAudio,
        preferText: String? = this.preferText,
        textDisabled: Boolean = this.textDisabled,
        subtitleStyle: SubtitleStyleConfig = SubtitleStyleConfig(),
        fitMode: PlayerFitMode = PlayerFitMode.Fit,
        caBundlePath: String? = null,
        configDir: String? = null,
    ) {
        if (destroyed.get()) return
        if (!MpvEngineBridge.isUriEligible(uri)) {
            snapshot = snapshot.copy(
                state = PlayerPlaybackState.Idle,
                errorMessage = "Stream URI is not eligible for native playback.",
                errorKind = PlayerErrorKind.UnsupportedFormat,
                loadingStage = null,
            )
            return
        }
        if (!ensureCreated(configDir)) return

        this.currentUri = uri
        this.currentCaBundle = caBundlePath
        primarySubtitleId = null
        secondarySubtitleId = "no"
        this.currentHeaders = headers
        lastLoadError = null
        this.currentSubtitles = subtitles
        this.playbackRestarted = false
        this.videoWidth = 0L
        this.contentFrameRate = 0f
        applySurfaceFrameRate()
        this.externalSubtitleAdded = false
        this.preferAudio = preferAudio
        this.preferText = preferText
        this.textDisabled = textDisabled
        this.hwdecFallbackAttempted = false
        this.activeHwdecMode = "mediacodec"
        this.fileLoaded = false
        this.eofReached = false
        this.completedNotified = false
        this.paused = !playWhenReady

        val safeSpeed = sanitizePlaybackSpeed(speed)
        val safeStart = startPositionMs.coerceAtLeast(0L)
        positionMs.longValue = safeStart
        bufferedPositionMs.longValue = safeStart

        snapshot = PlayerPlaybackSnapshot(
            state = PlayerPlaybackState.Buffering,
            isPlaying = false,
            speed = safeSpeed,
            textDisabled = textDisabled,
            engine = PlayerEngineKind.LibMpv,
            fallbackAvailable = false,
            loadingStage = "Opening stream",
        )

        val h = handle
        if (h == 0L) return

        MpvNative.nativeSetPropertyString(h, "hwdec", activeHwdecMode)
        MpvNative.nativeSetPropertyDouble(h, "speed", safeSpeed.toDouble())
        requestedPlay = playWhenReady
        snapshot = snapshot.copy(playRequested = playWhenReady)
        MpvNative.nativeSetPropertyFlag(h, "pause", !playWhenReady)
        MpvNative.nativeSetPropertyString(h, "start", if (safeStart > 0L) "+${safeStart / 1000.0}" else "none")
        MpvNative.nativeSetPropertyString(h, "alang", preferAudio.orEmpty())
        val decodedTextPref = SubtitlePolicy.decodePreference(preferText)
        MpvNative.nativeSetPropertyString(h, "slang", decodedTextPref.language.orEmpty())
        MpvNative.nativeSetPropertyString(h, "secondary-sid", "no")
        if (textDisabled || decodedTextPref.disabled) {
            MpvNative.nativeSetPropertyString(h, "sid", "no")
        } else {
            MpvNative.nativeSetPropertyString(h, "sid", "auto")
        }

        if (!caBundlePath.isNullOrBlank()) {
            MpvNative.nativeSetPropertyString(h, "tls-ca-file", caBundlePath)
        }

        val safeHeaders = PlaybackHeaderPolicy.mpvSafeHeaderProperties(headers)
        if (!safeHeaders.userAgent.isNullOrBlank()) {
            MpvNative.nativeSetPropertyString(h, "user-agent", safeHeaders.userAgent)
        }
        MpvNative.nativeSetPropertyString(h, "referrer", safeHeaders.referrer.orEmpty())
        MpvNative.nativeSetPropertyString(h, "http-header-fields", safeHeaders.extraHeaderFields)

        applySubtitleStyle(subtitleStyle)
        setFitMode(fitMode)

        val rc = MpvNative.nativeCommand(h, arrayOf("loadfile", uri.toString(), "replace"))
        if (rc < 0) {
            snapshot = snapshot.copy(
                state = PlayerPlaybackState.Idle,
                errorMessage = "Unable to open stream in libmpv.",
                errorKind = PlayerErrorKind.UnsupportedFormat,
                loadingStage = null,
            )
        }
    }

    fun setFitMode(fitMode: PlayerFitMode) {
        currentFit = fitMode
        val h = handle
        if (h == 0L || destroyed.get()) return
        when (fitMode) {
            PlayerFitMode.Fit -> {
                MpvNative.nativeSetPropertyString(h, "keepaspect", "yes")
                MpvNative.nativeSetPropertyDouble(h, "panscan", 0.0)
            }
            PlayerFitMode.Crop -> {
                MpvNative.nativeSetPropertyString(h, "keepaspect", "yes")
                MpvNative.nativeSetPropertyDouble(h, "panscan", 1.0)
            }
            PlayerFitMode.Stretch -> {
                MpvNative.nativeSetPropertyString(h, "keepaspect", "no")
                MpvNative.nativeSetPropertyDouble(h, "panscan", 0.0)
            }
        }
    }

    private var subtitleHudLiftPercent = 0
    private var lastAppliedSubPos = -1

    fun setSubtitleHudLift(percent: Int) {
        subtitleHudLiftPercent = percent.coerceIn(0, 55)
        applyEffectiveSubPos()
    }

    private fun applyEffectiveSubPos() {
        val h = handle
        if (h == 0L || destroyed.get()) return
        val effectiveMargin = resolveEffectiveSubtitleBottomMargin(
            userBottomMargin = currentStyle.bottomMargin,
            hudClearanceFraction = subtitleHudLiftPercent / 100f,
        )
        val subPos = resolveMpvSubPos(effectiveMargin)
        if (subPos != lastAppliedSubPos) {
            lastAppliedSubPos = subPos
            MpvNative.nativeSetPropertyString(h, "sub-pos", subPos.toString())
        }
    }

    fun applySubtitleStyle(style: SubtitleStyleConfig) {
        currentStyle = style
        val h = handle
        if (h == 0L || destroyed.get()) return
        val outline = style.edge == SubtitleEdgePreset.Outline || style.edge == SubtitleEdgePreset.Both
        val shadow = style.edge == SubtitleEdgePreset.DropShadow || style.edge == SubtitleEdgePreset.Both
        MpvNative.nativeSetPropertyDouble(h, "sub-scale", style.fontScale.toDouble())
        MpvNative.nativeSetPropertyDouble(h, "secondary-sub-scale", style.fontScale.toDouble())
        MpvNative.nativeSetPropertyString(h, "sub-color", style.color.mpvColorHex)
        MpvNative.nativeSetPropertyDouble(h, "sub-border-size", if (outline) 3.0 else 0.0)
        MpvNative.nativeSetPropertyString(h, "sub-border-color", "#FF000000")
        val hasBox = style.boxOpacity > 0f
        MpvNative.nativeSetPropertyString(h, "sub-border-style", if (hasBox) "background-box" else "outline-and-shadow")
        MpvNative.nativeSetPropertyDouble(h, "sub-shadow-offset", if (hasBox || shadow) 2.0 else 0.0)
        val background = if (hasBox) "#%08X".format(Locale.US, style.backgroundArgb) else "#AA000000"
        MpvNative.nativeSetPropertyString(h, "sub-back-color", background)
        // Use sub-pos as the single positioning knob so margin and HUD lift never double-displace.
        MpvNative.nativeSetPropertyString(h, "sub-margin-y", "0")
        lastAppliedSubPos = -1
        applyEffectiveSubPos()
        val assOverride = if (style.overrideAssStyles) "force" else "scale"
        MpvNative.nativeSetPropertyString(h, "sub-ass-override", assOverride)
        MpvNative.nativeSetPropertyString(h, "secondary-sub-ass-override", assOverride)
        MpvNative.nativeSetPropertyDouble(h, "sub-delay", style.delayMs / 1000.0)
        MpvNative.nativeSetPropertyDouble(h, "secondary-sub-delay", style.delayMs / 1000.0)
        updateSecondarySubtitle(snapshot.textTracks)
    }

    val hasMedia: Boolean get() = currentUri != null
    val wantsToPlay: Boolean get() = requestedPlay

    override fun play() {
        val h = handle
        if (h == 0L || destroyed.get()) return
        if (eofReached) {
            MpvNative.nativeCommand(h, arrayOf("seek", "0", "absolute"))
        }
        requestedPlay = true
        snapshot = snapshot.copy(playRequested = true)
        MpvNative.nativeSetPropertyFlag(h, "pause", false)
    }

    override fun pause() {
        val h = handle
        if (h == 0L || destroyed.get()) return
        requestedPlay = false
        snapshot = snapshot.copy(playRequested = false)
        MpvNative.nativeSetPropertyFlag(h, "pause", true)
    }

    override fun togglePlayPause() {
        if (wantsToPlay && !eofReached) pause() else play()
    }

    override fun seekTo(positionMs: Long) {
        val h = handle
        if (h == 0L || destroyed.get() || !snapshot.seekable) return
        val target = clampSeekPosition(positionMs, snapshot.durationMs)
        MpvNative.nativeCommand(h, arrayOf("seek", (target / 1000.0).toString(), "absolute"))
        this.positionMs.longValue = target
    }

    override fun seekBy(deltaMs: Long) {
        val target = clampSeekPosition(positionMs.longValue + deltaMs, snapshot.durationMs)
        seekTo(target)
    }

    override fun setSpeed(speed: Float) {
        val safeSpeed = sanitizePlaybackSpeed(speed)
        snapshot = snapshot.copy(speed = safeSpeed)
        onSpeedChanged(safeSpeed)
        val h = handle
        if (h != 0L && !destroyed.get()) {
            MpvNative.nativeSetPropertyDouble(h, "speed", safeSpeed.toDouble())
        }
    }

    override fun selectTrack(option: PlayerTrackOption) {
        val h = handle
        if (h == 0L || destroyed.get()) return
        val trackId = option.id.substringAfterLast(':')
        when (option.kind) {
            PlayerTrackKind.Audio -> {
                preferAudio = option.language
                MpvNative.nativeSetPropertyString(h, "aid", trackId)
            }
            PlayerTrackKind.Text -> {
                preferText = SubtitlePolicy.encodePreference(option.language, option.label, role = option.subtitleRole)
                textDisabled = false
                primarySubtitleId = trackId
                setSecondarySubtitle("no")
                MpvNative.nativeSetPropertyString(h, "sid", trackId)
                updateSecondarySubtitle(snapshot.textTracks, option)
            }
        }
        onTrackPreferencesChanged(preferAudio, preferText, textDisabled)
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
        primarySubtitleId = null
        setSecondarySubtitle("no")
        onTrackPreferencesChanged(preferAudio, preferText, true)
        val h = handle
        if (h != 0L && !destroyed.get()) {
            MpvNative.nativeSetPropertyString(h, "sid", "no")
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
        // libmpv does not expose ABR quality buckets via ExoPlayer TrackSelectionParameters; no-op.
    }

    override fun selectAutoQuality() {
        // Auto quality is the default behavior in libmpv.
    }

    override fun retry() {
        onResolveRetry?.let { it(); return }
        val uri = currentUri ?: return
        loadMedia(
            uri = uri,
            headers = currentHeaders,
            subtitles = currentSubtitles,
            startPositionMs = positionMs.longValue,
            playWhenReady = true,
            speed = snapshot.speed,
            preferAudio = preferAudio,
            preferText = preferText,
            textDisabled = textDisabled,
            subtitleStyle = currentStyle,
            fitMode = currentFit,
            caBundlePath = currentCaBundle,
        )
    }

    fun stopForSwitch() {
        val h = handle
        if (h != 0L && !destroyed.get()) {
            MpvNative.nativeSetPropertyFlag(h, "pause", true)
            MpvNative.nativeCommand(h, arrayOf("stop"))
        }
        currentUri = null
        currentHeaders = emptyMap()
        currentSubtitles = emptyList()
        fileLoaded = false
        eofReached = false
        playbackRestarted = false
        videoWidth = 0L
        snapshot = PlayerPlaybackSnapshot(engine = PlayerEngineKind.LibMpv)
    }

    fun destroy() {
        if (!destroyed.compareAndSet(false, true)) return
        val h = handle
        handle = 0L
        if (h != 0L) {
            MpvNative.nativeDestroy(h)
        }
    }

    @Keep
    override fun onPropertyFlag(name: String, value: Boolean) {
        mainHandler.post {
            if (destroyed.get()) return@post
            when (name) {
                "pause" -> {
                    paused = value
                    recomputePlaybackState()
                }
                "paused-for-cache" -> {
                    pausedForCache = value
                    recomputePlaybackState()
                }
                "eof-reached" -> {
                    eofReached = value
                    recomputePlaybackState()
                    if (value && fileLoaded && currentUri != null && !completedNotified) {
                        completedNotified = true
                        onEpisodeCompleted(snapshot.durationMs)
                    }
                }
                "seeking" -> {
                    if (value) {
                        snapshot = snapshot.copy(loadingStage = "Seeking")
                    } else if (fileLoaded) {
                        snapshot = snapshot.copy(loadingStage = null)
                    }
                }
            }
        }
    }

    @Keep
    override fun onPropertyDouble(name: String, value: Double) {
        mainHandler.post {
            if (destroyed.get() || !value.isFinite()) return@post
            when (name) {
                "duration" -> {
                    val durMs = (value * 1000.0).toLong().coerceAtLeast(0L)
                    snapshot = snapshot.copy(durationMs = durMs, seekable = durMs > 0L)
                }
                "time-pos" -> {
                    positionMs.longValue = (value * 1000.0).toLong().coerceAtLeast(0L)
                }
                "demuxer-cache-time" -> {
                    val cachedMs = (value * 1000.0).toLong().coerceAtLeast(0L)
                    bufferedPositionMs.longValue = (positionMs.longValue + cachedMs)
                        .let { if (snapshot.durationMs > 0L) it.coerceAtMost(snapshot.durationMs) else it }
                }
                "container-fps" -> {
                    val fps = value.toFloat().takeIf { it in 10f..120f } ?: 0f
                    if (contentFrameRate != fps) {
                        contentFrameRate = fps
                        applySurfaceFrameRate()
                    }
                }
                "speed" -> {
                    val safe = sanitizePlaybackSpeed(value.toFloat())
                    snapshot = snapshot.copy(speed = safe)
                }
            }
        }
    }

    @Keep
    override fun onPropertyLong(name: String, value: Long) {
        mainHandler.post {
            if (destroyed.get()) return@post
            if (name == "video-params/w") {
                videoWidth = value
                recomputePlaybackState()
            }
        }
    }

    @Keep
    override fun onPropertyString(name: String, value: String) {
        mainHandler.post {
            if (destroyed.get()) return@post
            when (name) {
                "sub-text" -> {
                    if (fileLoaded && !textDisabled && value.isNotBlank()) {
                        snapshot = snapshot.copy(captionReceived = true)
                    }
                }
                "hwdec-current" -> {
                    val label = if (value.isBlank() || value == "no") "libmpv (software)" else "libmpv ($value)"
                    snapshot = snapshot.copy(decoderName = label)
                }
            }
        }
    }

    @Keep
    override fun onTrackListJson(json: String) {
        mainHandler.post {
            if (destroyed.get()) return@post
            val tracks = parseTrackList(json, textDisabled)
            snapshot = snapshot.copy(tracks = tracks)
            applySubtitleTrackPolicy(tracks.filter { it.kind == PlayerTrackKind.Text })
        }
    }

    @Keep
    override fun onMpvEvent(eventId: Int, errorCode: Int, errorMessage: String) {
        mainHandler.post {
            if (destroyed.get()) return@post
            if (currentUri == null) return@post
            when (eventId) {
                MPV_EVENT_START_FILE -> {
                    fileLoaded = false
                    lastLoadError = null
                    synchronized(recentErrorLogs) { recentErrorLogs.clear() }
                    playbackRestarted = false
                    snapshot = snapshot.copy(
                        state = PlayerPlaybackState.Buffering,
                        loadingStage = "Preparing video",
                        videoOutputReady = false,
                        errorMessage = null,
                        errorKind = PlayerErrorKind.None,
                    )
                }
                MPV_EVENT_FILE_LOADED -> {
                    fileLoaded = true
                    if (!externalSubtitleAdded && handle != 0L) {
                        externalSubtitleAdded = true
                        val preferredIdx = SubtitlePolicy.selectPreferredIndex(
                            tracks = currentSubtitles,
                            preferredLanguage = preferText,
                            textDisabled = textDisabled,
                        )
                        currentSubtitles.forEachIndexed { idx, track ->
                            val role = SubtitlePolicy.classifyRole(track.label, track.language)
                            val mode = if (preferredIdx == idx) "select" else "auto"
                            val flags = when (role) {
                                SubtitleTrackRole.Forced, SubtitleTrackRole.SignsAndSongs -> "$mode+forced"
                                SubtitleTrackRole.Sdh -> "$mode+hearing-impaired"
                                SubtitleTrackRole.Standard -> mode
                            }
                            val normalizedLang = SubtitlePolicy.normalizeLanguage(track.language) ?: track.language
                            val rc = MpvNative.nativeCommand(handle, arrayOf(
                                "sub-add", track.uri.toString(), flags,
                                track.label, normalizedLang,
                            ))
                            if (rc < 0) {
                                Log.w(TAG, "libmpv sub-add failed rc=$rc lang=$normalizedLang")
                            }
                        }
                        if (textDisabled) {
                            MpvNative.nativeSetPropertyString(handle, "sid", "no")
                            setSecondarySubtitle("no")
                        }
                    }
                    applySubtitleTrackPolicy(snapshot.textTracks)
                    recomputePlaybackState()
                }
                MPV_EVENT_PLAYBACK_RESTART -> {
                    playbackRestarted = true
                    recomputePlaybackState()
                }
                MPV_EVENT_SEEK -> {
                    recomputePlaybackState()
                }
                MPV_EVENT_END_FILE -> {
                    if (errorCode != 0) {
                        handleMpvFailure(errorCode, errorMessage)
                    } else {
                        eofReached = true
                        recomputePlaybackState()
                    }
                }
                MPV_EVENT_LOG_MESSAGE -> {
                    val sanitized = PlaybackDiagnosticBuffer.redactText(errorMessage).trim()
                    if (sanitized.isNotEmpty()) {
                        synchronized(recentErrorLogs) {
                            if (recentErrorLogs.size >= MAX_RECENT_LOG_LINES) recentErrorLogs.removeFirst()
                            recentErrorLogs.addLast(sanitized.take(240))
                        }
                    }
                    val kind = MpvErrorPolicy.classify(errorMessage)
                    if (kind != PlayerErrorKind.Unknown && (lastLoadError == null ||
                            kind == PlayerErrorKind.Unauthorized || kind == PlayerErrorKind.Expired)
                    ) {
                        lastLoadError = kind
                    }
                }
            }
        }
    }

    fun showResolving() {
        snapshot = PlayerPlaybackSnapshot(
            engine = PlayerEngineKind.LibMpv,
            state = PlayerPlaybackState.Buffering,
            loadingStage = "Finding source",
        )
    }

    fun showSourceError(
        message: String,
        kind: PlayerErrorKind,
        diagnosticReport: String? = null,
    ) {
        snapshot = PlayerPlaybackSnapshot(
            engine = PlayerEngineKind.LibMpv,
            errorMessage = message,
            errorKind = kind,
            diagnosticReport = diagnosticReport,
        )
    }

    private fun handleMpvFailure(code: Int, detail: String) {
        val kind = lastLoadError ?: MpvErrorPolicy.classify(detail)
        val logsSnapshot = recentLogsSnapshot()
        Log.w(TAG, "libmpv end-file code=$code kind=$kind logs=${logsSnapshot.size}")
        if (kind == PlayerErrorKind.DecoderInit && !hwdecFallbackAttempted && activeHwdecMode != "no") {
            retryWithCopyBackDecoder()
            return
        }
        val message = when (kind) {
            PlayerErrorKind.Unauthorized -> "Playback authorization failed."
            PlayerErrorKind.Expired -> "This stream is no longer available."
            PlayerErrorKind.Network -> "Connection interrupted. Retry playback."
            PlayerErrorKind.DecoderInit -> "This video could not be decoded."
            PlayerErrorKind.UnsupportedFormat -> "The video format is unsupported."
            else -> "Could not open this video."
        }
        val report = PlaybackDiagnosticBuffer().apply {
            logsSnapshot.forEach { logLine ->
                record(
                    PlaybackDiagnosticEvent(
                        timestampMs = System.currentTimeMillis(),
                        stage = "mpv-log",
                        resourceType = "media",
                        detail = logLine,
                    ),
                )
            }
            record(
                PlaybackDiagnosticEvent(
                    timestampMs = System.currentTimeMillis(),
                    stage = "mpv-end-file",
                    resourceType = "media",
                    redactedUrl = currentUri?.let { PlaybackDiagnosticBuffer.redactUrl(it.toString()) },
                    detail = "code=$code ${PlaybackDiagnosticBuffer.redactText(detail)}",
                ),
            )
        }.formatReport(
            engine = PlayerEngineKind.LibMpv,
            errorKind = kind,
            errorCodeName = "MPV_END_FILE_$code",
            message = message,
        )
        snapshot = snapshot.copy(
            state = PlayerPlaybackState.Idle,
            isPlaying = false,
            loadingStage = null,
            errorMessage = message,
            errorKind = kind,
            diagnosticReport = report,
        )
    }

    private fun retryWithCopyBackDecoder() {
        val uri = currentUri ?: return
        val h = handle
        if (h == 0L || destroyed.get()) return
        hwdecFallbackAttempted = true
        fileLoaded = false
        snapshot = snapshot.copy(tracks = emptyList())
        externalSubtitleAdded = false
        primarySubtitleId = null
        setSecondarySubtitle("no")
        activeHwdecMode = "mediacodec-copy"
        try {
            Log.i(TAG, "Hardware decode failed; retrying libmpv with copy-back decoding (hwdec=mediacodec-copy).")
        } catch (_: RuntimeException) {
        }
        val resumePos = positionMs.longValue.coerceAtLeast(0L)
        MpvNative.nativeSetPropertyString(h, "hwdec", activeHwdecMode)
        MpvNative.nativeSetPropertyString(h, "sid", if (textDisabled) "no" else "auto")
        MpvNative.nativeSetPropertyString(h, "start", if (resumePos > 0L) "+${resumePos / 1000.0}" else "none")
        MpvNative.nativeCommand(h, arrayOf("loadfile", uri.toString(), "replace"))
    }

    private fun recomputePlaybackState() {
        if (snapshot.errorMessage != null) return
        val nextState = when {
            eofReached -> PlayerPlaybackState.Ended
            !fileLoaded || pausedForCache -> PlayerPlaybackState.Buffering
            else -> PlayerPlaybackState.Ready
        }
        val playing = nextState == PlayerPlaybackState.Ready && !paused && !pausedForCache && !eofReached
        val stage = when {
            nextState == PlayerPlaybackState.Buffering && !fileLoaded -> "Preparing video"
            nextState == PlayerPlaybackState.Buffering && pausedForCache -> "Buffering"
            else -> null
        }
        snapshot = snapshot.copy(
            state = nextState,
            isPlaying = playing,
            loadingStage = stage,
            videoOutputReady = playbackRestarted && videoWidth > 0L && activeSurface != null,
        )
    }

    private fun setSecondarySubtitle(id: String) {
        val h = handle
        if (h == 0L || secondarySubtitleId == id) return
        if (MpvNative.nativeSetPropertyString(h, "secondary-sid", id) >= 0) secondarySubtitleId = id
    }

    private fun applySubtitleTrackPolicy(tracks: List<PlayerTrackOption>) {
        if (!fileLoaded || textDisabled || SubtitlePolicy.decodePreference(preferText).disabled) return
        val preferred = SubtitlePolicy.explicitRoleTrack(tracks, preferText)
        if (primarySubtitleId == null && preferred != null) {
            val id = preferred.id.substringAfterLast(':')
            setSecondarySubtitle("no")
            if (MpvNative.nativeSetPropertyString(handle, "sid", id) >= 0) primarySubtitleId = id
        }
        updateSecondarySubtitle(tracks)
    }

    private fun updateSecondarySubtitle(tracks: List<PlayerTrackOption>, explicit: PlayerTrackOption? = null) {
        val h = handle
        if (h == 0L || !fileLoaded || textDisabled || !currentStyle.autoPairForcedSigns) {
            setSecondarySubtitle("no")
            return
        }
        val sid = primarySubtitleId ?: MpvNative.nativeGetPropertyString(h, "sid")
        val primary = explicit ?: tracks.firstOrNull { it.id.substringAfterLast(':') == sid }
        setSecondarySubtitle(SubtitlePolicy.secondaryTrack(primary, tracks)?.id?.substringAfterLast(':') ?: "no")
    }

    private fun parseTrackList(json: String, textDisabled: Boolean): List<PlayerTrackOption> {
        return runCatching {
            val array = JSONArray(json)
            val result = ArrayList<PlayerTrackOption>(array.length())
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val type = obj.optString("type")
                val kind = when (type) {
                    "audio" -> PlayerTrackKind.Audio
                    "sub" -> PlayerTrackKind.Text
                    else -> continue
                }
                val idNum = obj.optLong("id", 0L)
                if (idNum <= 0L) continue
                val lang = obj.optString("lang").takeIf { it.isNotBlank() }
                val title = obj.optString("title").takeIf { it.isNotBlank() }
                val codec = obj.optString("codec").takeIf { it.isNotBlank() }
                val label = title ?: lang?.uppercase(Locale.US) ?: codec ?: "Track $idNum"
                val selected = obj.optBoolean("selected", false) &&
                    (kind != PlayerTrackKind.Text || (!textDisabled && idNum.toString() != secondarySubtitleId))
                result += PlayerTrackOption(
                    id = "${kind.name}:$idNum",
                    kind = kind,
                    label = label,
                    language = lang,
                    selected = selected,
                    subtitleRole = SubtitlePolicy.classifyRole(label, lang, obj.optBoolean("forced")),
                    isDefault = obj.optBoolean("default"),
                )
            }
            result
        }.getOrDefault(emptyList())
    }
}

internal object MpvErrorPolicy {
    private val httpStatus = Regex("""(?i)\b(?:HTTP(?:/\d(?:\.\d)?)?(?: error)?|server returned)\s+([45]\d{2})\b""")

    fun classify(detail: String): PlayerErrorKind {
        val lower = detail.lowercase(Locale.US)
        return when (httpStatus.find(detail)?.groupValues?.get(1)?.toIntOrNull() ?: 0) {
            401, 403 -> PlayerErrorKind.Unauthorized
            404, 410 -> PlayerErrorKind.Expired
            in 400..599 -> PlayerErrorKind.Network
            else -> when {
                "unauthorized" in lower || "forbidden" in lower -> PlayerErrorKind.Unauthorized
                "network" in lower || "timeout" in lower || "connection" in lower ||
                    "tls" in lower -> PlayerErrorKind.Network
                "decoder" in lower || "hwdec" in lower || "mediacodec" in lower -> PlayerErrorKind.DecoderInit
                "unrecognized file format" in lower || "unsupported format" in lower -> PlayerErrorKind.UnsupportedFormat
                else -> PlayerErrorKind.Unknown
            }
        }
    }
}

@Composable
internal fun MpvVideoSurface(
    transport: MpvPlayerTransport,
    modifier: Modifier = Modifier,
) {
    AndroidView(
        modifier = modifier.fillMaxSize(),
        factory = { viewContext ->
            SurfaceView(viewContext).apply {
                holder.addCallback(object : SurfaceHolder.Callback {
                    override fun surfaceCreated(holder: SurfaceHolder) {
                        transport.attachSurface(holder, holder.surface, width, height)
                    }

                    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                        transport.updateSurfaceSize(holder, width, height)
                    }

                    override fun surfaceDestroyed(holder: SurfaceHolder) {
                        transport.detachSurface(holder)
                    }
                })
            }
        },
        onRelease = {
            transport.detachSurface(it.holder)
        },
    )
}

internal object MpvSubtitleFontExporter {
    @Synchronized
    fun export(context: Context): String? = runCatching {
        val directory = File(context.cacheDir, "mpv-font-0.2.2").apply { mkdirs() }
        val font = File(directory, "subfont.ttf")
        if (!font.exists()) {
            val staging = File(directory, "subfont.ttf.tmp")
            context.assets.open("mpv/subfont.ttf").use { input ->
                staging.outputStream().use { input.copyTo(it) }
            }
            check(staging.renameTo(font))
        }
        directory.absolutePath
    }.getOrNull()
}

/**
 * Exports Android's default [X509TrustManager] root CA certificates to a private
 * PEM bundle in `cacheDir` so libmpv/FFmpeg (MbedTLS) can verify HTTPS streams
 * with `tls-verify=yes`. Regenerates when missing or when `Build.FINGERPRINT` changes.
 */
internal object MpvCaBundleExporter {
    private const val CA_FILENAME = "mpv_cacert.pem"
    private const val FINGERPRINT_FILENAME = "mpv_cacert.pem.fingerprint"
    private val lock = Any()

    fun export(cacheDir: File, fingerprint: String = android.os.Build.FINGERPRINT.orEmpty()): File? =
        synchronized(lock) {
            runCatching {
                cacheDir.mkdirs()
                val pemFile = File(cacheDir, CA_FILENAME)
                val fpFile = File(cacheDir, FINGERPRINT_FILENAME)
                if (pemFile.exists() && pemFile.length() > 0L && fpFile.exists() &&
                    fpFile.readText(Charsets.UTF_8) == fingerprint
                ) {
                    return@runCatching pemFile
                }
                val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
                tmf.init(null as KeyStore?)
                val trustManager = tmf.trustManagers.filterIsInstance<X509TrustManager>().firstOrNull()
                    ?: return@runCatching null
                val issuers = trustManager.acceptedIssuers
                if (issuers.isEmpty()) return@runCatching null
                val encoder = Base64.getMimeEncoder(64, byteArrayOf('\n'.code.toByte()))
                val pem = buildString(issuers.size * 1024) {
                    issuers.forEach { cert ->
                        append("-----BEGIN CERTIFICATE-----\n")
                        append(encoder.encodeToString(cert.encoded))
                        append("\n-----END CERTIFICATE-----\n")
                    }
                }
                val tmp = File(cacheDir, "$CA_FILENAME.tmp")
                tmp.writeText(pem, Charsets.UTF_8)
                applyOwnerOnlyPermissions(tmp)
                if (!tmp.renameTo(pemFile)) {
                    pemFile.writeText(pem, Charsets.UTF_8)
                    tmp.delete()
                }
                applyOwnerOnlyPermissions(pemFile)
                fpFile.writeText(fingerprint, Charsets.UTF_8)
                applyOwnerOnlyPermissions(fpFile)
                pemFile
            }.getOrNull()
        }

    private fun applyOwnerOnlyPermissions(file: File) {
        file.setReadable(false, false)
        file.setReadable(true, true)
        file.setWritable(false, false)
        file.setWritable(true, true)
        file.setExecutable(false, false)
    }
}
