package dev.nativeanime.alpha

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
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
import `is`.xyz.mpv.MPV
import `is`.xyz.mpv.MPVNode
import java.io.File
import java.security.KeyStore
import java.util.Base64
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import org.json.JSONArray

internal enum class PlayerEngineKind(val label: String) {
    Media3("Media3 ExoPlayer"),
    LibMpv("Spyou-MPV"),
}

internal enum class MpvAvailabilityState {
    Unknown,
    Probing,
    Available,
    Unavailable,
}

internal class SingleFlightAvailabilityProbe(
    private val loader: () -> Boolean,
) {
    private val lock = Any()
    private val stateFlow = kotlinx.coroutines.flow.MutableStateFlow(MpvAvailabilityState.Unknown)
    val state: kotlinx.coroutines.flow.StateFlow<MpvAvailabilityState> = stateFlow

    @Volatile
    private var inFlight: kotlinx.coroutines.CompletableDeferred<Boolean>? = null

    val isAvailable: Boolean
        get() = stateFlow.value == MpvAvailabilityState.Available

    suspend fun await(): Boolean {
        when (stateFlow.value) {
            MpvAvailabilityState.Available -> return true
            MpvAvailabilityState.Unavailable -> return false
            MpvAvailabilityState.Unknown, MpvAvailabilityState.Probing -> Unit
        }
        val (deferred, isLeader) = synchronized(lock) {
            when (stateFlow.value) {
                MpvAvailabilityState.Available -> return true
                MpvAvailabilityState.Unavailable -> return false
                else -> Unit
            }
            val current = inFlight
            if (current != null) {
                current to false
            } else {
                val created = kotlinx.coroutines.CompletableDeferred<Boolean>()
                inFlight = created
                stateFlow.value = MpvAvailabilityState.Probing
                created to true
            }
        }
        if (isLeader) {
            return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                executeAndComplete(deferred)
            }
        }
        return deferred.await()
    }

    fun awaitBlocking(): Boolean {
        when (stateFlow.value) {
            MpvAvailabilityState.Available -> return true
            MpvAvailabilityState.Unavailable -> return false
            MpvAvailabilityState.Unknown, MpvAvailabilityState.Probing -> Unit
        }
        val (deferred, isLeader) = synchronized(lock) {
            when (stateFlow.value) {
                MpvAvailabilityState.Available -> return true
                MpvAvailabilityState.Unavailable -> return false
                else -> Unit
            }
            val current = inFlight
            if (current != null) {
                current to false
            } else {
                val created = kotlinx.coroutines.CompletableDeferred<Boolean>()
                inFlight = created
                stateFlow.value = MpvAvailabilityState.Probing
                created to true
            }
        }
        if (isLeader) {
            return executeAndComplete(deferred)
        }
        return kotlinx.coroutines.runBlocking { deferred.await() }
    }

    private fun executeAndComplete(deferred: kotlinx.coroutines.CompletableDeferred<Boolean>): Boolean {
        var result = false
        try {
            result = loader()
        } finally {
            synchronized(lock) {
                stateFlow.value = if (result) {
                    MpvAvailabilityState.Available
                } else {
                    MpvAvailabilityState.Unavailable
                }
                if (inFlight === deferred) inFlight = null
            }
            deferred.complete(result)
        }
        return result
    }
}

/**
 * Lazy native probe for the upstream Spyou-MPV / mpv-android-lib backend (`is.xyz.mpv.MPV` + `libplayer.so`).
 *
 * Guarantees:
 * - Neither `libmpv.so` nor `libplayer.so` is loaded during app startup or ordinary Media3 playback.
 * - [isAvailable] never blocks or triggers native loading on the main thread.
 * - Concurrent calls to [probe] or [awaitAvailability] share the same single-flight probe and never
 *   observe a premature Unavailable result before native loading and API verification finish.
 */
internal object MpvEngineBridge {
    private const val TAG = "SpyouMpvBridge"

    private val singleFlight = SingleFlightAvailabilityProbe {
        val libraryLoaded = try {
            System.loadLibrary("mpv")
            System.loadLibrary("player")
            true
        } catch (_: UnsatisfiedLinkError) {
            logInfo("Spyou-MPV native libraries not packaged; staying on Media3.")
            false
        } catch (error: SecurityException) {
            logWarn("Blocked loading Spyou-MPV native libraries", error)
            false
        }
        if (libraryLoaded) {
            try {
                Class.forName("is.xyz.mpv.MPV")
                true
            } catch (_: ClassNotFoundException) {
                logWarn("Spyou-MPV Kotlin binding class is.xyz.mpv.MPV missing.", null)
                false
            } catch (_: LinkageError) {
                logWarn("Spyou-MPV linkage verification failed.", null)
                false
            }
        } else {
            false
        }
    }

    val availabilityState: kotlinx.coroutines.flow.StateFlow<MpvAvailabilityState>
        get() = singleFlight.state

    val isAvailable: Boolean
        get() = singleFlight.isAvailable

    val isPlayable: Boolean
        get() = isAvailable

    val isUserSelectable: Boolean
        get() = isAvailable

    suspend fun awaitAvailability(): Boolean = singleFlight.await()

    fun probe(): Boolean = singleFlight.awaitBlocking()

    /**
     * Checks whether [uri] is eligible for the Spyou-MPV transport policy:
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
 * Decides whether a Media3 failure qualifies for a single compatibility fallback to Spyou-MPV.
 *
 * Never triggers an automatic loop and excludes DRM, access-denied, TLS, and network errors.
 */
internal object MpvFallbackPolicy {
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
    ): Boolean = bridgeAvailable && uniffi.native_anime_core.playbackMpvFallbackEligible(
        currentEngine == PlayerEngineKind.Media3,
        alreadyAttempted,
        isDecoderOrFormatError(errorCode),
        MpvEngineBridge.isEligibleTarget(scheme, host, path, userInfo),
    )
}

/**
 * Native Kotlin adaptation of upstream Spyou-MPV's `MpvPlayer` (`io.github.abdallahmehiz:mpv-android-lib:0.2.2`),
 * implementing STILL's shared [PlayerTransport] contract with zero Flutter dependencies and zero custom JNI.
 *
 * Threading model (adapted directly from Spyou-MPV):
 * - Every `MPV` call executes sequentially on a dedicated single-thread worker executor so the UI thread
 *   never blocks on libmpv.
 * - Observer events dispatch back onto the main looper before updating Compose snapshot state.
 */
internal class MpvPlayerTransport(
    initialSpeed: Float,
    initialTextDisabled: Boolean,
) : PlayerTransport {

    companion object {
        private const val TAG = "SpyouMpv"
        private const val MAX_RECENT_LOG_LINES = 20
        private val NEXT_ID = AtomicInteger(1)
        // Classic OpenGL ES renderer avoids libplacebo/gpu-next subtitle alpha/colorspace regressions on Mali GPUs.
        private const val DEFAULT_VO = "gpu"
        private const val FALLBACK_VO = "gpu-next"
        private val BITMAP_SUB_CODECS = setOf(
            "hdmv_pgs_subtitle", "pgssub", "dvd_subtitle", "dvdsub", "dvb_subtitle", "dvbsub", "xsub",
        )
        private val OBSERVED_PROPERTIES = mapOf(
            "pause" to MPV.mpvFormat.MPV_FORMAT_FLAG,
            "paused-for-cache" to MPV.mpvFormat.MPV_FORMAT_FLAG,
            "eof-reached" to MPV.mpvFormat.MPV_FORMAT_FLAG,
            "seeking" to MPV.mpvFormat.MPV_FORMAT_FLAG,
            "duration" to MPV.mpvFormat.MPV_FORMAT_DOUBLE,
            "time-pos" to MPV.mpvFormat.MPV_FORMAT_DOUBLE,
            "demuxer-cache-time" to MPV.mpvFormat.MPV_FORMAT_DOUBLE,
            "container-fps" to MPV.mpvFormat.MPV_FORMAT_DOUBLE,
            "speed" to MPV.mpvFormat.MPV_FORMAT_DOUBLE,
            "video-params/w" to MPV.mpvFormat.MPV_FORMAT_INT64,
            "video-params/h" to MPV.mpvFormat.MPV_FORMAT_INT64,
            "video-codec" to MPV.mpvFormat.MPV_FORMAT_STRING,
            "hwdec-current" to MPV.mpvFormat.MPV_FORMAT_STRING,
            "sub-text" to MPV.mpvFormat.MPV_FORMAT_STRING,
            "track-list" to MPV.mpvFormat.MPV_FORMAT_NODE,
        )
    }

    private val instanceId = NEXT_ID.getAndIncrement()

    override var snapshot by mutableStateOf(
        PlayerPlaybackSnapshot(
            speed = sanitizePlaybackSpeed(initialSpeed),
            textDisabled = initialTextDisabled,
            engine = PlayerEngineKind.LibMpv,
            fallbackAvailable = false,
            loadingStage = "Initializing Spyou-MPV",
        ),
    )
        private set

    override val positionMs: MutableLongState = mutableLongStateOf(0L)
    override val bufferedPositionMs: MutableLongState = mutableLongStateOf(0L)

    var onResolveRetry: (() -> Unit)? = null
    var onSpeedChanged: (Float) -> Unit = {}
    var onTrackPreferencesChanged: (preferAudio: String?, preferText: String?, textDisabled: Boolean) -> Unit =
        { _, _, _ -> }
    var onFileLoaded: () -> Unit = {}
    var onEpisodeCompleted: (durationMs: Long) -> Unit = {}

    private val mainHandler = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "SpyouMpv-$instanceId").apply { isDaemon = true }
    }
    private val destroyed = AtomicBoolean(false)

    private val engineLock = Any()
    @Volatile private var mpv: MPV? = null
    @Volatile private var surfaceAttached = false
    @Volatile private var currentVo = DEFAULT_VO
    @Volatile private var voFallbackAttempted = false

    var plainSubtitleCues by mutableStateOf<List<androidx.media3.common.text.Cue>>(emptyList())
        private set

    private var currentUri: Uri? = null
    private var currentStyle = SubtitleStyleConfig()
    private var currentCaBundle: String? = null
    private var currentConfigDir: String? = null
    private var currentFit = PlayerFitMode.Fit
    private var primarySubtitleId: String? = null
    private var manualSubtitleSelected = false
    @Volatile private var secondarySubtitleId = "no"
    @Volatile private var currentSubCodecs: Map<String, String> = emptyMap()
    @Volatile private var bitmapSubSelected = false
    private val initRejectedProperties = java.util.Collections.synchronizedList(ArrayList<String>())
    private var currentHeaders: Map<String, String> = emptyMap()
    private var currentSubtitles: List<ExternalPlaybackSubtitle> = emptyList()
    private var playbackRestarted = false
    private var videoWidth = 0L
    private var contentFrameRate = 0f
    private var externalSubtitleAdded = false
    private var preferAudio: String? = null
    private var preferText: String? = null
    @Volatile private var textDisabled: Boolean = initialTextDisabled
    private var hwdecFallbackAttempted = false
    private var activeHwdecMode = "auto"
    private var requestedPlay = false
    private var paused = true
    private var pausedForCache = false
    private var eofReached = false
    private var fileLoaded = false
    private val lastLoadError = AtomicReference<PlayerErrorKind?>(null)
    private val recentErrorLogs = ArrayDeque<String>(MAX_RECENT_LOG_LINES)
    private var completedNotified = false
    private var activeSurfaceOwner: Any? = null
    private var activeSurface: Surface? = null
    private var activeSurfaceWidth = 0
    private var activeSurfaceHeight = 0
    private var subtitleHudLiftPercent = 0
    private var lastAppliedSubPos = -1

    private fun useNativeMpvSubtitles(): Boolean =
        !currentStyle.overrideAssStyles || bitmapSubSelected

    private fun syncSubVisibility(instance: MPV) {
        val visible = if (useNativeMpvSubtitles()) "yes" else "no"
        val rc = instance.setPropertyString("sub-visibility", visible)
        if (rc < 0) Log.w(TAG, "mpv property rejected: sub-visibility=$visible (status=$rc)")
        instance.setPropertyString("secondary-sub-visibility", visible)
    }

    private fun noteSelectedSub(id: String?) {
        val codec = id?.let { currentSubCodecs[it]?.lowercase(Locale.US) }
        val isBitmap = codec != null && codec in BITMAP_SUB_CODECS
        if (isBitmap != bitmapSubSelected) {
            bitmapSubSelected = isBitmap
            exec { syncSubVisibility(it) }
            if (isBitmap) mainHandler.post { plainSubtitleCues = emptyList() }
        }
    }

    // ---- Audio focus (managed by PlaybackScreen for LibMpv; transport exposes wantsToPlay) ----

    fun recentLogsSnapshot(): List<String> = synchronized(recentErrorLogs) {
        recentErrorLogs.toList()
    }

    private fun exec(block: (MPV) -> Unit) {
        if (destroyed.get()) return
        runCatching {
            worker.execute {
                val instance = mpv ?: return@execute
                if (!destroyed.get()) {
                    runCatching { block(instance) }.onFailure { Log.w(TAG, "Spyou-MPV call failed", it) }
                }
            }
        }
    }

    private fun <T> callSync(timeoutMs: Long = 2_000L, block: (MPV) -> T?): T? {
        if (destroyed.get() || mpv == null) return null
        return runCatching {
            worker.submit<T?> {
                val instance = mpv ?: return@submit null
                if (destroyed.get()) null else block(instance)
            }.get(timeoutMs, TimeUnit.MILLISECONDS)
        }.getOrNull()
    }

    private fun opt(instance: MPV, name: String, value: String) {
        val status = instance.setOptionString(name, value)
        if (status < 0) {
            Log.w(TAG, "mpv option rejected: $name=$value (status=$status)")
            initRejectedProperties += "$name=$status"
        }
    }

    suspend fun prepareEngine(context: Context, configDir: String?, style: SubtitleStyleConfig): Boolean {
        if (destroyed.get()) return false
        if (mpv != null) return true
        if (!MpvEngineBridge.isAvailable) return false
        this.currentStyle = style.sanitized()
        val initialOverride = if (currentStyle.overrideAssStyles) "strip" else "no"
        val initialSubVis = if (useNativeMpvSubtitles()) "yes" else "no"

        val created = withContext(Dispatchers.IO) {
            runCatching {
                worker.submit<Boolean> {
                    if (destroyed.get()) return@submit false
                    initRejectedProperties.clear()
                    val resolvedConfigDir = configDir ?: context.filesDir.resolve("spyou_mpv").apply { mkdirs() }.absolutePath
                    val resolvedCacheDir = context.cacheDir.resolve("spyou_mpv").apply { mkdirs() }.absolutePath
                    // Point libass/fontconfig at the exported fonts.conf BEFORE MPV() invokes nativeInit().
                    val fontsConf = File(resolvedConfigDir, "fontconfig/fonts.conf")
                    if (fontsConf.exists()) {
                        runCatching {
                            android.system.Os.setenv("FONTCONFIG_FILE", fontsConf.absolutePath, true)
                            android.system.Os.setenv("XDG_CACHE_HOME", resolvedConfigDir, true)
                        }.onFailure { err ->
                            Log.w(TAG, "Could not set FONTCONFIG_FILE before MPV init", err)
                        }
                    }
                    val instance = MPV(context.applicationContext, resolvedConfigDir, resolvedCacheDir)
                    var published = false
                    try {
                        instance.command("apply-profile", "fast")

                        val cacheBytes = 64 * 1024 * 1024
                        opt(instance, "vo", currentVo)
                        opt(instance, "hwdec", activeHwdecMode)
                        opt(instance, "tls-verify", "yes")
                        opt(instance, "ytdl", "no")
                        opt(instance, "msg-level", "all=warn")
                        opt(instance, "demuxer-max-bytes", "$cacheBytes")
                        opt(instance, "demuxer-max-back-bytes", "$cacheBytes")
                        opt(instance, "demuxer-lavf-o", "protocol_whitelist=[file,crypto,data,http,https,tcp,tls]")
                        opt(instance, "volume-max", "200")
                        opt(instance, "vd-lavc-film-grain", "cpu")
                        // Independent subtitle geometry: keep dialogue subtitles anchored to viewport, never stretched/cropped.
                        val fontsDir = File(resolvedConfigDir, "fonts").apply { mkdirs() }
                        opt(instance, "sub-fonts-dir", fontsDir.absolutePath)
                        opt(instance, "sub-font-provider", "auto")
                        opt(instance, "sub-font-size", "55")
                        opt(instance, "sub-visibility", initialSubVis)
                        opt(instance, "secondary-sub-visibility", initialSubVis)
                        opt(instance, "blend-subtitles", "no")
                        opt(instance, "sub-bold", "no")
                        opt(instance, "sub-italic", "no")
                        opt(instance, "sub-gray", "no")
                        opt(instance, "sub-spacing", "0")
                        opt(instance, "sub-scale-by-window", "yes")
                        opt(instance, "sub-scale-with-window", "yes")
                        opt(instance, "sub-ass-scale-with-window", "yes")
                        opt(instance, "sub-use-margins", "yes")
                        opt(instance, "sub-ass-force-margins", "no")
                        opt(instance, "sub-margin-y", "0")
                        opt(instance, "sub-margin-x", "24")
                        opt(instance, "sub-ass-style-overrides", "")
                        opt(instance, "sub-ass-override", initialOverride)
                        opt(instance, "secondary-sub-ass-override", initialOverride)
                        opt(instance, "idle", "yes")
                        opt(instance, "force-window", "no")
                        instance.addLogObserver(logObserver)
                        instance.addObserver(eventObserver)
                        OBSERVED_PROPERTIES.forEach { (prop, fmt) -> instance.observeProperty(prop, fmt) }
                        synchronized(engineLock) {
                            if (!destroyed.get()) {
                                mpv = instance
                                published = true
                            }
                        }
                        published
                    } finally {
                        if (!published) runCatching { instance.close() }
                    }
                }.get(5_000L, TimeUnit.MILLISECONDS)
            }.onFailure { error ->
                Log.e(TAG, "Spyou-MPV initialization failed", error)
            }.getOrDefault(false)
        }

        if (destroyed.get()) return false
        if (!created) {
            destroy()
            snapshot = snapshot.copy(
                state = PlayerPlaybackState.Idle,
                errorMessage = "Spyou-MPV failed to initialize.",
                errorKind = PlayerErrorKind.DecoderInit,
                loadingStage = null,
            )
            return false
        }
        val surface = activeSurface
        if (surface != null && surface.isValid) {
            attachSurfaceOnWorker(surface, activeSurfaceWidth, activeSurfaceHeight)
        }
        return true
    }

    private fun attachSurfaceOnWorker(surface: Surface, width: Int, height: Int) = exec { instance ->
        if (!surface.isValid) return@exec
        instance.attachSurface(surface)
        surfaceAttached = true
        val fwRc = instance.setPropertyString("force-window", "yes")
        if (fwRc < 0) Log.w(TAG, "mpv property rejected: force-window=yes (status=$fwRc)")
        val voRc = instance.setPropertyString("vo", currentVo)
        if (voRc < 0) Log.w(TAG, "mpv property rejected: vo=$currentVo (status=$voRc)")
        if (width > 0 && height > 0) {
            instance.setPropertyString("android-surface-size", "${width}x$height")
        }
    }

    private fun detachSurfaceNow(instance: MPV) {
        if (!surfaceAttached) return
        surfaceAttached = false
        runCatching {
            try {
                instance.setPropertyString("vo", "null")
                instance.setPropertyString("force-window", "no")
            } finally {
                instance.detachSurface()
            }
        }
    }

    fun attachSurface(owner: Any, surface: Surface, width: Int, height: Int) {
        if (destroyed.get()) return
        activeSurfaceOwner = owner
        activeSurface = surface
        applySurfaceFrameRate()
        if (width > 0) activeSurfaceWidth = width
        if (height > 0) activeSurfaceHeight = height
        if (mpv == null) return
        attachSurfaceOnWorker(surface, width, height)
    }

    private fun applySurfaceFrameRate() {
        if (Build.VERSION.SDK_INT < 30) return
        val surface = activeSurface?.takeIf { it.isValid } ?: return
        try {
            if (Build.VERSION.SDK_INT >= 31) {
                surface.setFrameRate(
                    contentFrameRate,
                    Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE,
                    Surface.CHANGE_FRAME_RATE_ONLY_IF_SEAMLESS,
                )
            } else {
                surface.setFrameRate(contentFrameRate, Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE)
            }
        } catch (_: IllegalStateException) {
            // Surface was detached before display hint arrived.
        }
    }

    fun updateSurfaceSize(owner: Any, width: Int, height: Int) {
        if (activeSurfaceOwner !== owner) return
        if (width > 0) activeSurfaceWidth = width
        if (height > 0) activeSurfaceHeight = height
        if (mpv == null || destroyed.get() || width <= 0 || height <= 0) return
        exec { it.setPropertyString("android-surface-size", "${width}x$height") }
    }

    fun detachSurface(owner: Any) {
        if (activeSurfaceOwner !== owner) return
        activeSurfaceOwner = null
        activeSurface = null
        activeSurfaceWidth = 0
        activeSurfaceHeight = 0
        if (mpv == null || destroyed.get()) return
        // Android destroys the Surface immediately after surfaceDestroyed returns, so wait briefly without ANRing the UI thread.
        callSync(timeoutMs = 250L) { detachSurfaceNow(it); true }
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
        this.currentStyle = subtitleStyle
        this.currentFit = fitMode
        this.lastAppliedSubPos = -1
        if (mpv == null) return

        this.currentUri = uri
        this.currentCaBundle = caBundlePath
        this.currentConfigDir = configDir
        this.primarySubtitleId = null
        this.manualSubtitleSelected = false
        this.secondarySubtitleId = "no"
        this.currentSubCodecs = emptyMap()
        this.bitmapSubSelected = false
        this.plainSubtitleCues = emptyList()
        this.currentHeaders = headers
        this.lastLoadError.set(null)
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
        this.voFallbackAttempted = false
        this.activeHwdecMode = "auto"
        this.fileLoaded = false
        this.eofReached = false
        this.completedNotified = false
        this.paused = !playWhenReady
        this.requestedPlay = playWhenReady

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
            playRequested = playWhenReady,
        )

        val safeHeaders = PlaybackHeaderPolicy.mpvSafeHeaderProperties(headers)
        val decodedTextPref = SubtitlePolicy.decodePreference(preferText)
        val startOpt = if (safeStart > 0L) "+%.3f".format(Locale.US, safeStart / 1000.0) else "none"

        exec { instance ->
            instance.setPropertyString("hwdec", activeHwdecMode)
            instance.setPropertyDouble("speed", safeSpeed.toDouble())
            instance.setPropertyBoolean("pause", !playWhenReady)
            instance.setPropertyString("start", startOpt)
            instance.setPropertyString("alang", preferAudio.orEmpty())
            instance.setPropertyString("slang", decodedTextPref.language.orEmpty())
            // Keep sid=no during open so libmpv never auto-picks an ASS/SSA track before our policy runs.
            instance.setPropertyString("secondary-sid", "no")
            instance.setPropertyString("sid", "no")
            if (!caBundlePath.isNullOrBlank()) {
                val rc = instance.setPropertyString("tls-ca-file", caBundlePath)
                if (rc < 0) Log.w(TAG, "mpv property rejected: tls-ca-file (status=$rc)")
            }
            if (!safeHeaders.userAgent.isNullOrBlank()) {
                val rc = instance.setPropertyString("user-agent", safeHeaders.userAgent)
                if (rc < 0) Log.w(TAG, "mpv property rejected: user-agent (status=$rc)")
            }
            val refRc = instance.setPropertyString("referrer", safeHeaders.referrer.orEmpty())
            if (refRc < 0) Log.w(TAG, "mpv property rejected: referrer (status=$refRc)")
            val hdrRc = instance.setPropertyString("http-header-fields", safeHeaders.extraHeaderFields)
            if (hdrRc < 0) Log.w(TAG, "mpv property rejected: http-header-fields (status=$hdrRc)")

            applySubtitleStyleOnWorker(instance, subtitleStyle)
            applyFitModeOnWorker(instance, fitMode)

            val rc = if (safeStart > 0L) {
                instance.command("loadfile", uri.toString(), "replace", "-1", "start=$startOpt")
            } else {
                instance.command("loadfile", uri.toString(), "replace")
            }
            if (rc < 0) {
                mainHandler.post {
                    if (!destroyed.get()) {
                        snapshot = snapshot.copy(
                            state = PlayerPlaybackState.Idle,
                            errorMessage = "Unable to open stream in Spyou-MPV.",
                            errorKind = PlayerErrorKind.UnsupportedFormat,
                            loadingStage = null,
                        )
                    }
                }
            }
        }
    }

    private fun applyFitModeOnWorker(instance: MPV, fitMode: PlayerFitMode) {
        when (fitMode) {
            PlayerFitMode.Fit -> {
                instance.setPropertyString("keepaspect", "yes")
                instance.setPropertyDouble("panscan", 0.0)
            }
            PlayerFitMode.Crop -> {
                instance.setPropertyString("keepaspect", "yes")
                instance.setPropertyDouble("panscan", 1.0)
            }
            PlayerFitMode.Stretch -> {
                instance.setPropertyString("keepaspect", "no")
                instance.setPropertyDouble("panscan", 0.0)
            }
        }
    }

    fun setFitMode(fitMode: PlayerFitMode) {
        currentFit = fitMode
        exec { applyFitModeOnWorker(it, fitMode) }
    }

    fun setSubtitleHudLift(percent: Int) {
        subtitleHudLiftPercent = percent.coerceIn(0, 55)
        applyEffectiveSubPos()
    }

    private fun applyEffectiveSubPos() {
        val effectiveMargin = resolveEffectiveSubtitleBottomMargin(
            userBottomMargin = currentStyle.bottomMargin,
            hudClearanceFraction = subtitleHudLiftPercent / 100f,
        )
        val subPos = resolveMpvSubPos(effectiveMargin)
        if (subPos != lastAppliedSubPos) {
            lastAppliedSubPos = subPos
            exec { it.setPropertyString("sub-pos", subPos.toString()) }
        }
    }

    private fun setPropStringChecked(instance: MPV, name: String, value: String, rejected: MutableList<String>): Boolean {
        val rc = instance.setPropertyString(name, value)
        if (rc < 0) {
            Log.w(TAG, "mpv property rejected: $name=$value (status=$rc)")
            rejected += "$name=$rc"
            return false
        }
        return true
    }

    private fun setPropDoubleChecked(instance: MPV, name: String, value: Double, rejected: MutableList<String>): Boolean {
        val rc = instance.setPropertyDouble(name, value)
        if (rc < 0) {
            Log.w(TAG, "mpv double property rejected: $name=$value (status=$rc)")
            rejected += "$name=$rc"
            return false
        }
        return true
    }

    private fun applySubtitleStyleOnWorker(instance: MPV, style: SubtitleStyleConfig) {
        val safe = style.sanitized()
        val effectiveMargin = resolveEffectiveSubtitleBottomMargin(
            userBottomMargin = safe.bottomMargin,
            hudClearanceFraction = subtitleHudLiftPercent / 100f,
        )
        val subPos = resolveMpvSubPos(effectiveMargin)
        lastAppliedSubPos = subPos
        val plan = MpvSubtitleStylePolicy.buildProperties(safe, subPos)
        val rejected = synchronized(initRejectedProperties) { ArrayList(initRejectedProperties) }

        syncSubVisibility(instance)
        plan.stringProperties.forEach { (name, value) ->
            val rc = instance.setPropertyString(name, value)
            if (rc < 0) {
                if (name == "sub-outline-color") {
                    if (!setPropStringChecked(instance, "sub-border-color", value, rejected)) {
                        rejected += "$name=$rc"
                    }
                } else {
                    Log.w(TAG, "mpv string property rejected: $name=$value (status=$rc)")
                    rejected += "$name=$rc"
                }
            }
        }
        plan.doubleProperties.forEach { (name, value) ->
            val rc = instance.setPropertyDouble(name, value)
            if (rc < 0) {
                if (name == "sub-outline-size") {
                    if (!setPropDoubleChecked(instance, "sub-border-size", value, rejected)) {
                        rejected += "$name=$rc"
                    }
                } else {
                    Log.w(TAG, "mpv double property rejected: $name=$value (status=$rc)")
                    rejected += "$name=$rc"
                }
            }
        }

        // Read back the actual applied engine values so UI never reports stale preferences.
        val readOverride = instance.getPropertyString("sub-ass-override")
        val readFont = instance.getPropertyString("sub-font")
        val readScale = instance.getPropertyDouble("sub-scale")
        val readColor = instance.getPropertyString("sub-color")
        val readOutlineColor = instance.getPropertyString("sub-outline-color")
            ?: instance.getPropertyString("sub-border-color")
        val readOutline = instance.getPropertyDouble("sub-outline-size")
            ?: instance.getPropertyDouble("sub-border-size")
        val readShadow = instance.getPropertyDouble("sub-shadow-offset")
        val readBorderStyle = instance.getPropertyString("sub-border-style")
        val readBackColor = instance.getPropertyString("sub-back-color")
        val readPos = instance.getPropertyInt("sub-pos")
        val readDelaySec = instance.getPropertyDouble("sub-delay")

        val expectedOverride = plan.overrideMode
        val colorMatches = readColor != null &&
            MpvSubtitleStylePolicy.colorsEquivalent(readColor, safe.color.mpvColorHex)
        val outlineColorMatches = readOutlineColor == null ||
            MpvSubtitleStylePolicy.colorsEquivalent(readOutlineColor, "#FF000000")
        val outlineMatches = readOutline != null && kotlin.math.abs(readOutline - plan.outlineSize) < 0.05
        val shadowMatches = readShadow != null && kotlin.math.abs(readShadow - plan.shadowOffset) < 0.05
        val scaleMatches = readScale != null && kotlin.math.abs(readScale - safe.fontScale.toDouble()) < 0.05
        val fontMatches = readFont != null && readFont.trim().equals(safe.font.mpvFontName, ignoreCase = true)
        val borderStyleMatches = readBorderStyle != null && readBorderStyle.equals(plan.borderStyle, ignoreCase = true)
        val backColorMatches = readBackColor != null &&
            MpvSubtitleStylePolicy.colorsEquivalent(readBackColor, plan.backColorHex)
        val delayMatches = readDelaySec != null &&
            kotlin.math.abs(readDelaySec * 1000.0 - safe.delayMs) <= 50.0
        val posMatches = readPos != null && kotlin.math.abs(readPos - subPos.coerceIn(30, 100)) <= 1
        val applied = SubtitleEngineAppliedState(
            engine = PlayerEngineKind.LibMpv,
            overrideMode = readOverride ?: expectedOverride,
            fontFamily = readFont ?: safe.font.mpvFontName,
            fontScale = readScale?.toFloat() ?: safe.fontScale,
            colorHex = readColor ?: safe.color.mpvColorHex,
            outlineSize = readOutline ?: plan.outlineSize,
            shadowOffset = readShadow ?: plan.shadowOffset,
            borderStyle = readBorderStyle ?: plan.borderStyle,
            backColorHex = readBackColor ?: plan.backColorHex,
            subPos = readPos ?: subPos,
            delayMs = readDelaySec?.let { kotlin.math.round(it * 1000.0).toInt() } ?: safe.delayMs,
            verified = readOverride == expectedOverride &&
                fontMatches &&
                scaleMatches &&
                colorMatches &&
                outlineColorMatches &&
                outlineMatches &&
                shadowMatches &&
                borderStyleMatches &&
                backColorMatches &&
                posMatches &&
                delayMatches &&
                rejected.isEmpty(),
            rejectedProperties = rejected,
        )
        mainHandler.post {
            if (!destroyed.get()) {
                snapshot = snapshot.copy(subtitleEngineState = applied)
            }
        }
    }

    fun applySubtitleStyle(style: SubtitleStyleConfig) {
        currentStyle = style.sanitized()
        if (useNativeMpvSubtitles()) {
            plainSubtitleCues = emptyList()
        }
        lastAppliedSubPos = -1
        exec { applySubtitleStyleOnWorker(it, currentStyle) }
        updateSecondarySubtitle(snapshot.textTracks)
    }

    val hasMedia: Boolean get() = currentUri != null
    val wantsToPlay: Boolean get() = requestedPlay

    override fun play() {
        if (destroyed.get() || mpv == null) return
        requestedPlay = true
        snapshot = snapshot.copy(playRequested = true)
        exec { instance ->
            if (eofReached) instance.command("seek", "0", "absolute")
            instance.setPropertyBoolean("pause", false)
        }
    }

    override fun pause() {
        if (destroyed.get() || mpv == null) return
        requestedPlay = false
        snapshot = snapshot.copy(playRequested = false)
        exec { it.setPropertyBoolean("pause", true) }
    }

    override fun togglePlayPause() {
        if (wantsToPlay && !eofReached) pause() else play()
    }

    override fun seekTo(positionMs: Long) {
        if (destroyed.get() || mpv == null || !snapshot.seekable) return
        val target = clampSeekPosition(positionMs, snapshot.durationMs)
        this.positionMs.longValue = target
        exec { it.command("seek", "%.3f".format(Locale.US, target / 1000.0), "absolute+exact") }
    }

    override fun seekBy(deltaMs: Long) {
        val target = clampSeekPosition(positionMs.longValue + deltaMs, snapshot.durationMs)
        seekTo(target)
    }

    override fun setSpeed(speed: Float) {
        val safeSpeed = sanitizePlaybackSpeed(speed)
        snapshot = snapshot.copy(speed = safeSpeed)
        onSpeedChanged(safeSpeed)
        exec { it.setPropertyDouble("speed", safeSpeed.toDouble()) }
    }

    override fun selectTrack(option: PlayerTrackOption) {
        if (destroyed.get() || mpv == null) return
        val trackId = option.id.substringAfterLast(':')
        when (option.kind) {
            PlayerTrackKind.Audio -> {
                preferAudio = option.language
                exec { it.setPropertyString("aid", trackId) }
            }
            PlayerTrackKind.Text -> {
                if (uniffi.native_anime_core.shouldPersistSubtitleSelection(option.isAss, currentStyle.autoSelectAssSubtitles)) {
                    preferText = SubtitlePolicy.encodePreference(option.language, option.label, role = option.subtitleRole)
                }
                textDisabled = false
                manualSubtitleSelected = true
                primarySubtitleId = trackId
                noteSelectedSub(trackId)
                setSecondarySubtitle("no")
                val styleToApply = currentStyle
                exec { instance ->
                    instance.setPropertyString("sid", trackId)
                    applySubtitleStyleOnWorker(instance, styleToApply)
                }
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
        manualSubtitleSelected = false
        primarySubtitleId = null
        bitmapSubSelected = false
        plainSubtitleCues = emptyList()
        setSecondarySubtitle("no")
        onTrackPreferencesChanged(preferAudio, preferText, true)
        exec { it.setPropertyString("sid", "no") }
        snapshot = snapshot.copy(
            textDisabled = true,
            tracks = snapshot.tracks.map { existing ->
                if (existing.kind == PlayerTrackKind.Text) existing.copy(selected = false)
                else existing
            },
        )
    }

    override fun selectQuality(option: PlayerQualityOption) {
        // Spyou-MPV manages adaptive bitrate internally via FFmpeg/mpv.
    }

    override fun selectAutoQuality() {
        // Auto quality is the default behavior in Spyou-MPV.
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
            configDir = currentConfigDir,
        )
    }

    fun stopForSwitch() {
        exec { instance ->
            instance.setPropertyBoolean("pause", true)
            instance.command("stop")
        }
        currentUri = null
        currentHeaders = emptyMap()
        currentSubtitles = emptyList()
        fileLoaded = false
        eofReached = false
        playbackRestarted = false
        manualSubtitleSelected = false
        primarySubtitleId = null
        currentSubCodecs = emptyMap()
        bitmapSubSelected = false
        plainSubtitleCues = emptyList()
        videoWidth = 0L
        snapshot = PlayerPlaybackSnapshot(engine = PlayerEngineKind.LibMpv)
    }

    fun destroy() {
        if (!destroyed.compareAndSet(false, true)) return
        val instance = synchronized(engineLock) {
            mpv.also { mpv = null }
        }
        if (instance == null) {
            worker.shutdownNow()
            return
        }
        runCatching {
            worker.execute {
                runCatching { detachSurfaceNow(instance) }
                runCatching { instance.removeObserver(eventObserver) }
                runCatching { instance.removeLogObserver(logObserver) }
                runCatching { instance.close() }
                worker.shutdown()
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

    private val logObserver = object : MPV.LogObserver {
        override fun logMessage(prefix: String, level: Int, text: String) {
            val sanitized = PlaybackDiagnosticBuffer.redactText("[$prefix] $text").trim()
            if (sanitized.isNotEmpty()) {
                synchronized(recentErrorLogs) {
                    if (recentErrorLogs.size >= MAX_RECENT_LOG_LINES) recentErrorLogs.removeFirst()
                    recentErrorLogs.addLast(sanitized.take(240))
                }
            }
            val kind = MpvErrorPolicy.classify(text)
            if (kind != PlayerErrorKind.Unknown) {
                lastLoadError.updateAndGet { prev ->
                    if (prev == null || kind == PlayerErrorKind.Unauthorized || kind == PlayerErrorKind.Expired) {
                        kind
                    } else {
                        prev
                    }
                }
            }
        }
    }

    private val eventObserver = object : MPV.EventObserver {
        override fun eventProperty(property: String) = Unit

        override fun eventProperty(property: String, value: Boolean) {
            mainHandler.post {
                if (destroyed.get()) return@post
                when (property) {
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
                        if (value) notifyCompletion()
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

        override fun eventProperty(property: String, value: Double) {
            mainHandler.post {
                if (destroyed.get() || !value.isFinite()) return@post
                when (property) {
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
                        snapshot = snapshot.copy(speed = sanitizePlaybackSpeed(value.toFloat()))
                    }
                }
            }
        }

        override fun eventProperty(property: String, value: Long) {
            mainHandler.post {
                if (destroyed.get()) return@post
                when (property) {
                    "video-params/w" -> {
                        videoWidth = value
                        recomputePlaybackState()
                    }
                    "video-params/h" -> {
                        if (value > 0L) snapshot = snapshot.copy(videoHeightPx = value.toInt())
                    }
                }
            }
        }

        @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
        override fun eventProperty(property: String, value: String) {
            mainHandler.post {
                if (destroyed.get()) return@post
                when (property) {
                    "sub-text" -> {
                        if (!fileLoaded || textDisabled || value.isBlank() || useNativeMpvSubtitles()) {
                            plainSubtitleCues = emptyList()
                        } else {
                            plainSubtitleCues = listOf(androidx.media3.common.text.Cue.Builder().setText(value).build())
                            snapshot = snapshot.copy(captionReceived = true)
                        }
                    }
                    "video-codec" -> {
                        val normalized = normalizeVideoCodecLabel(value)
                        if (normalized != null) snapshot = snapshot.copy(videoCodec = normalized)
                    }
                    "hwdec-current" -> {
                        val label = if (value.isBlank() || value == "no") "Spyou-MPV (software)" else "Spyou-MPV ($value)"
                        snapshot = snapshot.copy(decoderName = label)
                    }
                }
            }
        }

        override fun eventProperty(property: String, value: MPVNode) {
            if (property != "track-list") return
            val json = runCatching { value.toJson() }.getOrDefault("[]")
            val parsedTracks = parseTrackList(json, textDisabled)
            mainHandler.post {
                if (destroyed.get()) return@post
                snapshot = snapshot.copy(tracks = parsedTracks)
                applySubtitleTrackPolicy(parsedTracks.filter { it.kind == PlayerTrackKind.Text })
            }
        }

        override fun event(eventId: Int, data: MPVNode) {
            val endReason = if (eventId == MPV.mpvEvent.MPV_EVENT_END_FILE) data["reason"]?.asString().orEmpty() else ""
            val endError = if (eventId == MPV.mpvEvent.MPV_EVENT_END_FILE) data["file_error"]?.asString().orEmpty() else ""
            mainHandler.post {
                if (destroyed.get() || currentUri == null) return@post
                when (eventId) {
                    MPV.mpvEvent.MPV_EVENT_START_FILE -> {
                        fileLoaded = false
                        plainSubtitleCues = emptyList()
                        lastLoadError.set(null)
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
                    MPV.mpvEvent.MPV_EVENT_FILE_LOADED -> {
                        fileLoaded = true
                        onFileLoaded()
                        val styleToApply = currentStyle
                        if (!externalSubtitleAdded) {
                            externalSubtitleAdded = true
                            val preferredIdx = SubtitlePolicy.selectPreferredIndex(
                                tracks = currentSubtitles,
                                preferredLanguage = preferText,
                                textDisabled = textDisabled,
                                autoSelectAss = currentStyle.autoSelectAssSubtitles,
                            )
                            val subs = currentSubtitles
                            val disabled = textDisabled
                            exec { instance ->
                                subs.forEachIndexed { idx, track ->
                                    val isPreferred = preferredIdx == idx
                                    val flags = if (isPreferred) "select" else "auto"
                                    val normalizedLang = SubtitlePolicy.normalizeLanguage(track.language) ?: track.language
                                    val rc = instance.command("sub-add", track.uri.toString(), flags, track.label, normalizedLang)
                                    if (rc < 0) {
                                        Log.w(TAG, "Spyou-MPV sub-add failed rc=$rc (${instance.errorString(rc)}) lang=$normalizedLang")
                                    }
                                }
                                if (disabled || preferredIdx == null) {
                                    instance.setPropertyString("sid", "no")
                                    instance.setPropertyString("secondary-sid", "no")
                                }
                                applySubtitleStyleOnWorker(instance, styleToApply)
                            }
                            if (preferredIdx != null) {
                                secondarySubtitleId = "no"
                            }
                        } else {
                            exec { applySubtitleStyleOnWorker(it, styleToApply) }
                        }
                        if (currentSubtitles.isEmpty()) {
                            applySubtitleTrackPolicy(snapshot.textTracks)
                        }
                        recomputePlaybackState()
                    }
                    MPV.mpvEvent.MPV_EVENT_PLAYBACK_RESTART -> {
                        playbackRestarted = true
                        recomputePlaybackState()
                    }
                    MPV.mpvEvent.MPV_EVENT_SEEK -> recomputePlaybackState()
                    MPV.mpvEvent.MPV_EVENT_END_FILE -> {
                        if (endReason == "error") {
                            handleMpvFailure(endError.ifBlank { endReason })
                        } else if (endReason == "eof") {
                            eofReached = true
                            recomputePlaybackState()
                            notifyCompletion()
                        }
                    }
                }
            }
        }
    }

    private fun notifyCompletion() {
        if (!fileLoaded || currentUri == null || completedNotified) return
        completedNotified = true
        onEpisodeCompleted(snapshot.durationMs)
    }

    private fun handleMpvFailure(detail: String) {
        val kind = lastLoadError.get() ?: MpvErrorPolicy.classify(detail)
        val logsSnapshot = recentLogsSnapshot()
        Log.w(TAG, "Spyou-MPV end-file kind=$kind logs=${logsSnapshot.size}")
        if (!fileLoaded && !voFallbackAttempted && currentVo != FALLBACK_VO &&
            (detail.contains("vo", ignoreCase = true) || kind == PlayerErrorKind.DecoderInit)
        ) {
            voFallbackAttempted = true
            currentVo = FALLBACK_VO
            retryLoadWithCurrentState("Switching video output to $FALLBACK_VO")
            return
        }
        if (kind == PlayerErrorKind.DecoderInit && !hwdecFallbackAttempted && activeHwdecMode != "mediacodec-copy") {
            hwdecFallbackAttempted = true
            activeHwdecMode = "mediacodec-copy"
            retryLoadWithCurrentState("Retrying with MediaCodec copy-back")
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
                        stage = "spyou-mpv-log",
                        resourceType = "media",
                        detail = logLine,
                    ),
                )
            }
            record(
                PlaybackDiagnosticEvent(
                    timestampMs = System.currentTimeMillis(),
                    stage = "spyou-mpv-end-file",
                    resourceType = "media",
                    redactedUrl = currentUri?.let { PlaybackDiagnosticBuffer.redactUrl(it.toString()) },
                    detail = PlaybackDiagnosticBuffer.redactText(detail),
                ),
            )
        }.formatReport(
            engine = PlayerEngineKind.LibMpv,
            errorKind = kind,
            errorCodeName = "SPYOU_MPV_ERROR",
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

    private fun retryLoadWithCurrentState(stage: String) {
        val uri = currentUri ?: return
        fileLoaded = false
        snapshot = snapshot.copy(tracks = emptyList(), loadingStage = stage)
        externalSubtitleAdded = false
        primarySubtitleId = null
        manualSubtitleSelected = false
        setSecondarySubtitle("no")
        val resumePos = positionMs.longValue.coerceAtLeast(0L)
        val startOpt = if (resumePos > 0L) "+%.3f".format(Locale.US, resumePos / 1000.0) else "none"
        exec { instance ->
            instance.setPropertyString("vo", currentVo)
            instance.setPropertyString("hwdec", activeHwdecMode)
            instance.setPropertyString("sid", "no")
            if (resumePos > 0L) {
                instance.command("loadfile", uri.toString(), "replace", "-1", "start=$startOpt")
            } else {
                instance.command("loadfile", uri.toString(), "replace")
            }
        }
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
        if (secondarySubtitleId == id) return
        secondarySubtitleId = id
        exec { it.setPropertyString("secondary-sid", id) }
    }

    private fun applySubtitleTrackPolicy(tracks: List<PlayerTrackOption>) {
        if (!fileLoaded || textDisabled || SubtitlePolicy.decodePreference(preferText).disabled) {
            exec { it.setPropertyString("sid", "no") }
            setSecondarySubtitle("no")
            return
        }
        val autoAss = currentStyle.autoSelectAssSubtitles
        if (!manualSubtitleSelected && primarySubtitleId == null) {
            val preferred = SubtitlePolicy.selectPreferredTrackOption(
                tracks = tracks,
                preferredLanguage = preferText,
                textDisabled = textDisabled,
                autoSelectAss = autoAss,
            )
            if (preferred != null) {
                val id = preferred.id.substringAfterLast(':')
                primarySubtitleId = id
                noteSelectedSub(id)
                setSecondarySubtitle("no")
                exec { it.setPropertyString("sid", id) }
            } else {
                exec { it.setPropertyString("sid", "no") }
                setSecondarySubtitle("no")
            }
        }
        updateSecondarySubtitle(tracks)
    }

    private fun updateSecondarySubtitle(tracks: List<PlayerTrackOption>, explicit: PlayerTrackOption? = null) {
        if (!fileLoaded || textDisabled || !currentStyle.autoPairForcedSigns) {
            setSecondarySubtitle("no")
            return
        }
        val sid = primarySubtitleId ?: return
        val primary = explicit ?: tracks.firstOrNull { it.id.substringAfterLast(':') == sid }
        val paired = SubtitlePolicy.secondaryTrack(primary, tracks, autoSelectAss = currentStyle.autoSelectAssSubtitles)
        setSecondarySubtitle(paired?.id?.substringAfterLast(':') ?: "no")
    }

    private fun parseTrackList(json: String, textDisabled: Boolean): List<PlayerTrackOption> {
        return runCatching {
            val array = JSONArray(json)
            val result = ArrayList<PlayerTrackOption>(array.length())
            val codecs = HashMap<String, String>()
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
                if (kind == PlayerTrackKind.Text && codec != null) {
                    codecs[idNum.toString()] = codec
                }
                val label = title ?: lang?.uppercase(Locale.US) ?: codec ?: "Track $idNum"
                val isAss = kind == PlayerTrackKind.Text && SubtitlePolicy.isAssOrSsaFormat(
                    codecs = codec,
                    uriPath = obj.optString("external-filename").takeIf { it.isNotBlank() },
                )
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
                    mimeType = if (isAss) "text/x-ssa" else codec,
                    isAss = isAss,
                )
            }
            currentSubCodecs = codecs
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
    cornerRadiusPx: Float = 0f,
) {
    AndroidView(
        modifier = modifier.fillMaxSize(),
        factory = { viewContext ->
            SurfaceView(viewContext).apply {
                setZOrderOnTop(false)
                setZOrderMediaOverlay(false)
                if (Build.VERSION.SDK_INT >= 31) {
                    tag = cornerRadiusPx
                    outlineProvider = object : android.view.ViewOutlineProvider() {
                        override fun getOutline(view: android.view.View, outline: android.graphics.Outline) {
                            val r = (view.tag as? Float ?: 0f).coerceAtLeast(0f)
                            outline.setRoundRect(0, 0, view.width, view.height, r)
                        }
                    }
                    clipToOutline = cornerRadiusPx > 0.5f
                }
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
        update = { view ->
            if (Build.VERSION.SDK_INT >= 31) {
                val previous = view.tag as? Float ?: -1f
                if (kotlin.math.abs(previous - cornerRadiusPx) > 0.5f) {
                    view.tag = cornerRadiusPx
                    view.clipToOutline = cornerRadiusPx > 0.5f
                    view.invalidateOutline()
                }
            }
        },
        onRelease = {
            transport.detachSurface(it.holder)
        },
    )
}

internal data class MpvSubtitlePropertyPlan(
    val overrideMode: String,
    val outlineSize: Double,
    val shadowOffset: Double,
    val borderStyle: String,
    val backColorHex: String,
    val stringProperties: List<Pair<String, String>>,
    val doubleProperties: List<Pair<String, Double>>,
)

/**
 * Pure, JVM-testable mapping from STILL's [SubtitleStyleConfig] to verified
 * mpv v0.42.0-dev properties (matching `io.github.abdallahmehiz:mpv-android-lib:0.2.2`).
 */
internal object MpvSubtitleStylePolicy {
    fun colorsEquivalent(actual: String, expected: String): Boolean {
        val normActual = normalizeColorToArgb(actual) ?: return false
        val normExpected = normalizeColorToArgb(expected) ?: return false
        return normActual == normExpected
    }

    internal fun normalizeColorToArgb(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.startsWith("#")) {
            val hex = trimmed.substring(1).uppercase(Locale.US)
            return when (hex.length) {
                6 -> "FF$hex"
                8 -> hex
                else -> null
            }
        }
        val parts = trimmed.split('/')
        if (parts.size == 3 || parts.size == 4) {
            val vals = parts.map { it.toDoubleOrNull() ?: return null }
            val r = (vals[0].coerceIn(0.0, 1.0) * 255.0 + 0.5).toInt()
            val g = (vals[1].coerceIn(0.0, 1.0) * 255.0 + 0.5).toInt()
            val b = (vals[2].coerceIn(0.0, 1.0) * 255.0 + 0.5).toInt()
            val a = if (vals.size == 4) (vals[3].coerceIn(0.0, 1.0) * 255.0 + 0.5).toInt() else 255
            return "%02X%02X%02X%02X".format(Locale.US, a, r, g, b)
        }
        return null
    }

    fun buildProperties(style: SubtitleStyleConfig, subPos: Int): MpvSubtitlePropertyPlan {
        val safe = style.sanitized()
        val hasBox = safe.boxOpacity > 0f
        val (borderStyle, outlineSize, shadowOffset, backColorHex) = when {
            hasBox -> Quadruple(
                "background-box",
                0.0,
                4.0,
                "#%08X".format(Locale.US, safe.backgroundArgb),
            )
            safe.edge == SubtitleEdgePreset.DropShadow -> Quadruple("outline-and-shadow", 0.0, 1.5, "#80000000")
            safe.edge == SubtitleEdgePreset.Outline -> Quadruple("outline-and-shadow", 1.5, 0.0, "#00000000")
            safe.edge == SubtitleEdgePreset.Both -> Quadruple("outline-and-shadow", 1.5, 1.2, "#70000000")
            else -> Quadruple("outline-and-shadow", 0.0, 0.0, "#00000000")
        }
        // Strip authored tags and styles while keeping the subtitle track enabled.
        val overrideMode = if (safe.overrideAssStyles) "strip" else "no"
        val clampedPos = subPos.coerceIn(30, 100)
        val secondaryPos = (100 - clampedPos).coerceIn(5, 40)
        val delaySec = safe.delayMs / 1000.0

        val stringProperties = listOf(
            // Independent viewport geometry (never stretched/cropped/zoomed with video).
            "sub-scale-by-window" to "yes",
            "sub-scale-with-window" to "yes",
            "sub-ass-scale-with-window" to "yes",
            "sub-use-margins" to "yes",
            "sub-ass-force-margins" to "no",
            // Keep overlay crisp and prevent inherited bold/italic/gray/blending mutations.
            "blend-subtitles" to "no",
            "sub-bold" to "no",
            "sub-italic" to "no",
            "sub-gray" to "no",
            // Clear previous per-style overrides when toggling authored styling.
            "sub-ass-style-overrides" to "",
            "sub-ass-override" to overrideMode,
            "secondary-sub-ass-override" to overrideMode,
            "sub-font" to safe.font.mpvFontName,
            "sub-color" to safe.color.mpvColorHex,
            "sub-outline-color" to "#FF000000",
            "sub-border-style" to borderStyle,
            // Do not set sub-shadow-color: in mpv 0.42 it aliases sub-back-color and overwrites box/shadow alpha.
            "sub-back-color" to backColorHex,
            // Single positioning knob (sub-pos) so margin and HUD lift never double-displace.
            "sub-margin-y" to "0",
            "sub-margin-x" to "24",
            "sub-pos" to clampedPos.toString(),
            "secondary-sub-pos" to secondaryPos.toString(),
        )
        val doubleProperties = listOf(
            "sub-scale" to safe.fontScale.toDouble(),
            "secondary-sub-scale" to safe.fontScale.toDouble(),
            "sub-outline-size" to outlineSize,
            "sub-shadow-offset" to shadowOffset,
            "sub-spacing" to 0.0,
            "sub-delay" to delaySec,
            "secondary-sub-delay" to delaySec,
        )
        return MpvSubtitlePropertyPlan(
            overrideMode = overrideMode,
            outlineSize = outlineSize,
            shadowOffset = shadowOffset,
            borderStyle = borderStyle,
            backColorHex = backColorHex,
            stringProperties = stringProperties,
            doubleProperties = doubleProperties,
        )
    }

    private data class Quadruple<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)
}

internal object MpvSubtitleFontExporter {
    @SuppressLint("ResourceType") // R.font.plus_jakarta_sans_* are raw TTF binaries, not XML font families.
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
        val fontsDir = File(directory, "fonts").apply { mkdirs() }
        exportRawFont(context, fontsDir, "PlusJakartaSans-Regular.ttf", R.font.plus_jakarta_sans_regular)
        exportRawFont(context, fontsDir, "PlusJakartaSans-SemiBold.ttf", R.font.plus_jakarta_sans_semibold)
        val cacheDir = File(directory, "fc-cache").apply { mkdirs() }
        val fontconfigDir = File(directory, "fontconfig").apply { mkdirs() }
        val fontsConf = File(fontconfigDir, "fonts.conf")
        val confText = buildFontsConf(fontsDir.absolutePath, cacheDir.absolutePath)
        if (!fontsConf.exists() || runCatching { fontsConf.readText() }.getOrNull() != confText) {
            val staging = File(fontconfigDir, "fonts.conf.tmp")
            staging.writeText(confText)
            staging.renameTo(fontsConf)
        }
        val cacert = File(directory, "cacert.pem")
        if (!cacert.exists()) {
            runCatching {
                val staging = File(directory, "cacert.pem.tmp")
                context.assets.open("mpv/cacert.pem").use { input ->
                    staging.outputStream().use { input.copyTo(it) }
                }
                staging.renameTo(cacert)
            }
        }
        directory.absolutePath
    }.getOrNull()

    private fun exportRawFont(context: Context, fontsDir: File, fileName: String, resId: Int) {
        val target = File(fontsDir, fileName)
        if (target.exists()) return
        runCatching {
            val staging = File(fontsDir, "$fileName.tmp")
            context.resources.openRawResource(resId).use { input ->
                staging.outputStream().use { input.copyTo(it) }
            }
            staging.renameTo(target)
        }
    }

    internal fun buildFontsConf(fontsDirPath: String, cacheDirPath: String): String {
        val escFonts = xmlEscape(fontsDirPath)
        val escCache = xmlEscape(cacheDirPath)
        return """
            <?xml version="1.0"?>
            <!DOCTYPE fontconfig SYSTEM "urn:fontconfig:fonts.dtd">
            <fontconfig>
              <dir>/system/fonts/</dir>
              <dir>/product/fonts/</dir>
              <dir>$escFonts</dir>
              <cachedir>$escCache</cachedir>
              <alias>
                <family>sans-serif</family>
                <prefer>
                  <family>Roboto</family>
                  <family>Noto Sans</family>
                </prefer>
              </alias>
              <alias>
                <family>serif</family>
                <prefer>
                  <family>Noto Serif</family>
                  <family>Droid Serif</family>
                </prefer>
              </alias>
              <alias>
                <family>monospace</family>
                <prefer>
                  <family>Droid Sans Mono</family>
                  <family>Roboto Mono</family>
                </prefer>
              </alias>
            </fontconfig>
        """.trimIndent() + "\n"
    }

    private fun xmlEscape(value: String): String = value
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
}

/**
 * Exports Android's default [X509TrustManager] root CA certificates to a private
 * PEM bundle in `cacheDir` so Spyou-MPV/FFmpeg can verify HTTPS streams with `tls-verify=yes`.
 */
internal object MpvCaBundleExporter {
    private const val CA_FILENAME = "mpv_cacert.pem"
    private const val FINGERPRINT_FILENAME = "mpv_cacert.pem.fingerprint"
    private val lock = Any()

    fun export(cacheDir: File, fingerprint: String = Build.FINGERPRINT.orEmpty()): File? =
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
