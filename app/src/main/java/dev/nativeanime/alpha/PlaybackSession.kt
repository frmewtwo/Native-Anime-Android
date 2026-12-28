package dev.nativeanime.alpha

import android.content.Context
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.util.Log
import androidx.annotation.OptIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.ForwardingRenderer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.text.TextOutput
import androidx.media3.exoplayer.text.TextRenderer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy.LoadErrorInfo
import androidx.media3.ui.PlayerView
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uniffi.native_anime_core.CatalogException
import uniffi.native_anime_core.ProviderDiscoveryOutcome

@OptIn(UnstableApi::class)
internal class PlaybackSession(
    val request: PlaybackSessionRequest,
    private val context: Context,
    private val restored: Bundle?,
    private val saveState: (Bundle) -> Unit,
    val initialOrientation: Int,
) {
    private val database = StillDatabase.get(context)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val diagnosticBuffer = PlaybackDiagnosticBuffer()
    private var openJob: Job? = null
    private var discoveryJob: Job? = null
    private var prefetchJob: Job? = null
    private var prefetchAttemptKey: String? = null
    var prefetchedEpisodeKey by mutableStateOf<String?>(null)
        private set
    @Volatile private var subtitleDelayUs = 0L
    private var loadGeneration = 0
    private var playbackPrefs = StillPlaybackPreferences()
    private var configured = false
    private var isInForeground by mutableStateOf(false)
    private var cachedEpisode: PlayableEpisode? = null
    private var failedSourceIds = emptySet<String>()
    private var refreshAttemptedForSourceIds = emptySet<String>()
    private var forceSourceRefresh = false
    private var fallbackAttemptedForEpisode = false
    private var providerPreference = restored?.getString("provider")
    private var explicitProviderId: String? = null
    private var requestedPosition = restored?.takeIf { it.containsKey("position") }?.getLong("position")
    private var speed = restored?.getFloat("speed", 1f) ?: 1f
    private var preferAudio: String? = restored?.getString("audio")
    private var preferText: String? = restored?.getString("text")
    private var textDisabled = restored?.getBoolean("textDisabled") ?: false
    private var userPlayIntent by mutableStateOf(restored?.getBoolean("play", true) ?: true)
    private val currentEpisode get() = request.episodes[index]

    var orientationOverride: Int? = restored?.takeIf { it.containsKey("orientation") }?.getInt("orientation")
    var index by mutableIntStateOf(
        request.episodes.indexOfFirst { it.key == restored?.getString("episode") }
            .takeIf { it >= 0 } ?: request.initialIndex.coerceIn(0, request.episodes.lastIndex),
    )
        private set
    var activeEngineKind by mutableStateOf(PlayerEngineKind.Media3)
        private set
    var mpvAvailable by mutableStateOf(false)
        private set
    var fitMode by mutableStateOf(PlayerFitMode.Fit)
    var media3Player by mutableStateOf<ExoPlayer?>(null)
        private set
    var videoView: PlayerView? = null
    var renderSubtitleCues: ((List<androidx.media3.common.text.Cue>) -> Unit)? = null
    var availableSources by mutableStateOf<List<ExtensionSourceOption>>(emptyList())
        private set
    var selectedSourceId by mutableStateOf<String?>(null)
        private set
    var sourceProviders by mutableStateOf<List<Pair<String, String>>>(emptyList())
        private set
    var sourceOutcomes by mutableStateOf<Map<String, ProviderDiscoveryOutcome>>(emptyMap())
        private set
    var findingSources by mutableStateOf(false)
        private set
    var feedbackMessage by mutableStateOf<String?>(null)
        private set
    var feedbackNonce by mutableIntStateOf(0)
        private set

    val media3Transport = Media3PlayerTransport(speed, textDisabled)
    var mpvTransport by mutableStateOf(newMpvTransport())
        private set
    val activeTransport: PlayerTransport
        get() = if (activeEngineKind == PlayerEngineKind.LibMpv) mpvTransport else media3Transport
    val playIntent: Boolean
        get() = media3Player?.playWhenReady
            ?: if (activeEngineKind == PlayerEngineKind.LibMpv && mpvTransport.hasMedia) {
                mpvTransport.wantsToPlay
            } else userPlayIntent

    init {
        scope.launch {
            snapshotFlow { isInForeground && activeTransport.snapshot.isPlaying }.collect {
                StillExtensionController.setActivePlaybackIfInitialized(it)
            }
        }
        media3Transport.onSpeedChanged = {
            speed = it
            persist()
        }
        media3Transport.onTrackPreferencesChanged = ::setTrackPreferences
        scope.launch {
            while (isActive) {
                delay(250)
                if (!isInForeground || !activeTransport.snapshot.isPlaying) continue
                val engine = media3Player
                if (engine != null) {
                    media3Transport.positionMs.longValue = engine.currentPosition.coerceAtLeast(0L)
                    media3Transport.bufferedPositionMs.longValue = engine.bufferedPosition.coerceAtLeast(0L)
                }
                maybePrefetchNextEpisode()
            }
        }
        scope.launch {
            while (isActive) {
                delay(15_000)
                if (isInForeground && activeTransport.snapshot.isPlaying) checkpoint()
            }
        }
    }

    private fun maybePrefetchNextEpisode() {
        if (!playbackPrefs.autoNext) return
        val active = activeTransport
        val duration = active.snapshot.durationMs
        if (duration <= 0 || active.positionMs.longValue < duration * 0.85) return
        val next = request.episodes.getOrNull(index + 1) ?: return
        if (next.extensionProviderId == null || prefetchAttemptKey == next.key) return
        prefetchAttemptKey = next.key
        val prefs = playbackPrefs
        prefetchJob = scope.launch {
            try {
                ProviderCatalog.resolveExtensionEpisode(
                    context = context,
                    request = request,
                    episode = next,
                    audioPreference = prefs.preferredAudio,
                    preferredQuality = prefs.qualityPreference,
                    preferredProviderId = providerPreference,
                    // Generic LOW tasks are paused while video is playing. NORMAL is
                    // the lowest lane eligible during playback, below a user's play request.
                    priority = uniffi.native_anime_core.TaskPriority.NORMAL,
                )
                prefetchedEpisodeKey = next.key
            } catch (cancelled: CancellationException) {
                StillExtensionController.cancelDiscovery("prefetch:${next.key}")
                throw cancelled
            } catch (_: Exception) {
                // The foreground request retries normally when the next episode is opened.
            }
        }
    }

    fun configure(prefs: StillPlaybackPreferences) {
        playbackPrefs = prefs
        val delayUs = prefs.subtitleStyle.delayMs * 1000L
        if (subtitleDelayUs != delayUs) {
            subtitleDelayUs = delayUs
            // Reset text renderer lookahead when the timing changes during playback.
            media3Player?.let { it.seekTo(it.currentPosition) }
        }
        if (!prefs.autoNext) {
            prefetchJob?.cancel()
            prefetchAttemptKey = null
            prefetchedEpisodeKey = null
        }
        if (configured) return
        configured = true
        fitMode = restored?.getString("fit")?.let { name -> PlayerFitMode.entries.find { it.name == name } }
            ?: prefs.defaultFitMode
        if (restored == null) {
            preferAudio = prefs.preferredAudio.takeIf(String::isNotBlank)
            preferText = prefs.preferredSubtitle.takeIf { it.isNotBlank() && it != "off" }
            textDisabled = prefs.preferredSubtitle == "off"
        }
        scope.launch {
            val preferred = restored?.getString("engine")
                ?.let { name -> PlayerEngineKind.entries.find { it.name == name } }
            val wantsMpv = preferred == PlayerEngineKind.LibMpv ||
                (preferred == null && PlaybackEngineSelector.resolveInitialEngine(request.enginePreference, true) == PlayerEngineKind.LibMpv)
            if (!wantsMpv) open()
            mpvAvailable = withContext(Dispatchers.IO) { MpvEngineBridge.isAvailable }
            if (wantsMpv) {
                activeEngineKind = if (mpvAvailable) PlayerEngineKind.LibMpv else PlayerEngineKind.Media3
                open()
            }
        }
    }

    fun setForeground(value: Boolean) {
        if (isInForeground == value) return
        if (!value) {
            userPlayIntent = playIntent
            checkpoint()
        }
        isInForeground = value
        if (value && userPlayIntent && activeTransport.snapshot.state != PlayerPlaybackState.Ended) {
            activeTransport.play()
        } else if (!value) {
            activeTransport.pause()
        }
    }

    val pendingPlayRequested: Boolean
        get() = !hasActiveMedia() && activeTransport.snapshot.state == PlayerPlaybackState.Buffering && userPlayIntent

    private fun hasActiveMedia() = media3Player != null ||
        (activeEngineKind == PlayerEngineKind.LibMpv && mpvTransport.hasMedia)

    fun togglePlayback() {
        if (hasActiveMedia()) activeTransport.togglePlayPause()
        else userPlayIntent = !userPlayIntent
        persist()
    }

    fun showFeedback(message: String) {
        feedbackMessage = message
        feedbackNonce++
    }

    fun selectEpisode(nextIndex: Int) {
        if (nextIndex !in request.episodes.indices || nextIndex == index) return
        saveProgress()
        retire()
        index = nextIndex
        requestedPosition = null
        cachedEpisode = null
        availableSources = emptyList()
        selectedSourceId = null
        sourceOutcomes = emptyMap()
        explicitProviderId = null
        failedSourceIds = emptySet()
        refreshAttemptedForSourceIds = emptySet()
        forceSourceRefresh = false
        fallbackAttemptedForEpisode = false
        userPlayIntent = true
        open()
        persist()
    }

    fun selectSource(chosen: ExtensionSourceOption, automatic: Boolean = false) {
        if (PlaybackHeaderPolicy.isSourceExpired(chosen.expiresAtMs)) {
            providerPreference = chosen.providerId
            retryResolution()
            return
        }
        if (chosen.id == selectedSourceId) return
        prepareTransition()
        if (!automatic) {
            failedSourceIds = emptySet()
            refreshAttemptedForSourceIds = emptySet()
            explicitProviderId = null
        }
        selectedSourceId = chosen.id
        providerPreference = chosen.providerId
        cachedEpisode = ProviderCatalog.applySourceOption(currentEpisode, chosen, availableSources)
        showFeedback("Switched source to ${chosen.providerName}")
        open()
        persist()
    }

    fun tryProvider(providerId: String) {
        explicitProviderId = providerId
        providerPreference = providerId
        retryResolution()
    }

    fun retryResolution() {
        prepareTransition()
        cachedEpisode = null
        availableSources = emptyList()
        failedSourceIds = emptySet()
        refreshAttemptedForSourceIds = emptySet()
        selectedSourceId = null
        sourceOutcomes = emptyMap()
        fallbackAttemptedForEpisode = false
        forceSourceRefresh = true
        open()
    }

    fun switchEngine(target: PlayerEngineKind, isAutoFallback: Boolean) {
        if (target == activeEngineKind) return
        val requiresMedia3 = PlaybackHeaderPolicy.requiresOriginScopedClient(cachedEpisode?.headers.orEmpty())
        if (target == PlayerEngineKind.LibMpv && (!mpvAvailable || requiresMedia3)) {
            showFeedback(if (mpvAvailable) "This source requires Media3 for secure header scoping" else "Native libmpv is unavailable")
            return
        }
        prepareTransition()
        fallbackAttemptedForEpisode = isAutoFallback || fallbackAttemptedForEpisode
        activeEngineKind = target
        showFeedback("Switched to ${target.label}")
        open()
        persist()
    }

    private fun prepareTransition() {
        userPlayIntent = if (isInForeground) playIntent else userPlayIntent
        requestedPosition = positionToSave()
        saveProgress()
        retire()
    }

    private fun positionToSave(): Long? {
        if (activeTransport.snapshot.state == PlayerPlaybackState.Ended) return null
        return if (activeTransport.snapshot.seekable) {
            media3Player?.currentPosition?.coerceAtLeast(0L) ?: activeTransport.positionMs.longValue
        } else requestedPosition
    }

    private fun saveProgress() {
        if (!activeTransport.snapshot.seekable || activeTransport.snapshot.state == PlayerPlaybackState.Ended) return
        val position = positionToSave() ?: return
        database.saveProgressAsync(
            currentEpisode.key,
            positionMs = position,
            durationMs = activeTransport.snapshot.durationMs,
            animeId = currentEpisode.animeId,
            title = currentEpisode.title,
        )
    }

    private fun checkpoint() {
        saveProgress()
        persist()
    }

    fun persist() {
        if (!configured) return
        saveState(Bundle().apply {
            putString("episode", currentEpisode.key)
            putString("provider", providerPreference)
            putString("engine", activeEngineKind.name)
            putFloat("speed", speed)
            putString("fit", fitMode.name)
            putString("audio", preferAudio)
            putString("text", preferText)
            putBoolean("textDisabled", textDisabled)
            putBoolean("play", if (isInForeground) playIntent else userPlayIntent)
            orientationOverride?.let { putInt("orientation", it) }
            positionToSave()?.let { putLong("position", it) }
        })
    }

    fun close() {
        saveProgress()
        retire()
        scope.cancel()
        StillExtensionController.setActivePlaybackIfInitialized(false)
    }

    private fun retire() {
        loadGeneration++
        openJob?.cancel()
        openJob = null
        discoveryJob?.cancel()
        discoveryJob = null
        prefetchJob?.cancel()
        prefetchJob = null
        prefetchAttemptKey = null
        prefetchedEpisodeKey = null
        findingSources = false
        val engine = media3Player
        media3Player = null
        if (engine != null) {
            if (videoView?.player === engine) videoView?.player = null
            media3Transport.attach(null, speed, preferAudio, preferText, textDisabled)
            engine.release()
        }
        if (activeEngineKind == PlayerEngineKind.LibMpv) {
            // Retire the native callback with the file. Old events can arrive after "stop".
            mpvTransport.destroy()
            mpvTransport = newMpvTransport()
        }
    }

    private fun setTrackPreferences(audio: String?, text: String?, disabled: Boolean) {
        preferAudio = audio
        preferText = text
        textDisabled = disabled
        persist()
    }

    private fun newMpvTransport() = MpvPlayerTransport(speed, textDisabled).apply {
        onSpeedChanged = {
            speed = it
            persist()
        }
        onTrackPreferencesChanged = ::setTrackPreferences
        onResolveRetry = ::retryResolution
        onEpisodeCompleted = { duration ->
            database.markCompletedAsync(
                currentEpisode.key,
                durationMs = duration,
                animeId = currentEpisode.animeId,
                title = currentEpisode.title,
            )
        }
    }

    private suspend fun resolveProgressively(episode: PlayableEpisode, generation: Int): PlayableEpisode {
        val first = CompletableDeferred<PlayableEpisode>()
        val preferred = providerPreference ?: episode.extensionProviderId
        val requiredProvider = episode.requiredExtensionEpisodeId?.let { episode.extensionProviderId } ?: explicitProviderId
        val refresh = forceSourceRefresh
        forceSourceRefresh = false
        findingSources = true

        fun accept(sources: List<ExtensionSourceOption>) {
            if (loadGeneration != generation || sources.isEmpty()) return
            availableSources = (availableSources + sources).distinctBy(ExtensionSourceOption::id)
            if (first.isCompleted) return
            val chosen = if (requiredProvider != null) {
                sources.firstOrNull { it.providerId == requiredProvider } ?: return
            } else {
                sources.firstOrNull { it.providerId == preferred } ?: sources.first()
            }
            selectedSourceId = chosen.id
            providerPreference = chosen.providerId
            first.complete(ProviderCatalog.applySourceOption(episode, chosen, availableSources))
        }
        discoveryJob = scope.launch {
            val roster = launch {
                val providers = StillExtensionController.getEnabledExtensionSummaries(context)
                if (loadGeneration == generation) sourceProviders = providers
            }
            try {
                val resolved = ProviderCatalog.resolveExtensionEpisode(
                    context = context,
                    request = request,
                    episode = episode,
                    audioPreference = playbackPrefs.preferredAudio,
                    preferredQuality = playbackPrefs.qualityPreference,
                    preferredProviderId = requiredProvider ?: preferred,
                    forceRefresh = refresh,
                    onSources = { outcome, batch ->
                        scope.launch(Dispatchers.Main) {
                            if (loadGeneration == generation) {
                                sourceOutcomes = sourceOutcomes + (outcome.providerId to outcome)
                                accept(batch)
                            }
                        }
                    },
                )
                accept(resolved.availableSources)
                if (!first.isCompleted) {
                    first.completeExceptionally(ExtensionPlaybackException(
                        "The selected provider has no compatible source for this episode.",
                        PlayerErrorKind.NoSource,
                    ))
                }
            } catch (error: CancellationException) {
                first.cancel(error)
                throw error
            } catch (error: Exception) {
                first.completeExceptionally(error)
            } finally {
                roster.cancel()
                if (loadGeneration == generation) findingSources = false
            }
        }
        return first.await()
    }

    private fun tracePlayback(stage: String) {
        if (context.packageName.endsWith(".smoke")) {
            Log.i("StillPlayback", "$stage elapsedMs=${android.os.SystemClock.elapsedRealtime()}")
        }
    }

    private fun open() {
        val episode = currentEpisode
        val generation = ++loadGeneration
        var activeEngineKind = this.activeEngineKind
        val mpvTransport = this.mpvTransport
        val requestedPosition = this.requestedPosition
        diagnosticBuffer.clear()
        media3Transport.onResolveRetry = ::retryResolution
        if (activeEngineKind == PlayerEngineKind.Media3) {
            media3Transport.resetForEpisode(requestedPosition ?: 0L, speed, preferAudio, preferText, textDisabled)
        } else {
            mpvTransport.showResolving()
        }
        openJob = scope.launch {
            try {
                tracePlayback("ResolveStart")
                val resumePositionMs = requestedPosition ?: try {
                    if (playbackPrefs.resumeMode == "start_over" ||
                        (request.startAtBeginning && index == request.initialIndex)
                    ) 0L
                    else withContext(Dispatchers.IO) { database.getPositionMs(episode.key) }
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    0L
                }

                // Never reuse an expired cached episode; refresh if supported, otherwise resolve fresh sources.
                var usableCached = cachedEpisode
                if (usableCached != null && PlaybackHeaderPolicy.isSourceExpired(usableCached.expiresAtMs)) {
                    val expiredSourceId = selectedSourceId
                    val expiredOption = availableSources.firstOrNull { it.id == expiredSourceId }
                    cachedEpisode = null
                    availableSources = availableSources.filterNot { PlaybackHeaderPolicy.isSourceExpired(it.expiresAtMs) }
                    selectedSourceId = null
                    if (usableCached.canRefresh &&
                        expiredOption != null &&
                        expiredOption.id !in refreshAttemptedForSourceIds
                    ) {
                        refreshAttemptedForSourceIds = refreshAttemptedForSourceIds + expiredOption.id
                        val refreshed = StillExtensionController.refreshSource(context, expiredOption)
                        if (generation != loadGeneration) return@launch
                        usableCached = refreshed.getOrNull()?.let { freshOption ->
                            selectedSourceId = freshOption.id
                            availableSources = (availableSources + freshOption).distinctBy(ExtensionSourceOption::id)
                            ProviderCatalog.applySourceOption(episode, freshOption, availableSources)
                        }
                    } else {
                        usableCached = null
                    }
                    if (usableCached == null) {
                        forceSourceRefresh = true
                    }
                }

                val resolvedEpisode = usableCached ?: when {
                    episode.extensionProviderId != null -> {
                        val preselected = availableSources.firstOrNull {
                            it.id == selectedSourceId && !PlaybackHeaderPolicy.isSourceExpired(it.expiresAtMs)
                        }
                        if (preselected != null) {
                            ProviderCatalog.applySourceOption(episode, preselected, availableSources)
                        } else {
                            if (activeEngineKind == PlayerEngineKind.LibMpv) mpvTransport.showResolving()
                            else media3Transport.updateState(PlayerPlaybackState.Buffering, "Finding source")
                            try {
                                resolveProgressively(episode, generation)
                            } catch (error: ExtensionPlaybackException) {
                                val report = diagnosticBuffer.formatReport(
                                    engine = activeEngineKind,
                                    errorKind = error.errorKind,
                                    message = error.message,
                                    providerId = episode.extensionProviderId,
                                )
                                if (activeEngineKind == PlayerEngineKind.LibMpv) {
                                    mpvTransport.showSourceError(error.message, error.errorKind, report)
                                } else {
                                    media3Transport.updateError(error.message, error.errorKind, diagnosticReport = report)
                                }
                                return@launch
                            }
                        }
                    }
                    episode.providerEpisode != null -> {
                        if (activeEngineKind == PlayerEngineKind.LibMpv) mpvTransport.showResolving()
                        else media3Transport.updateState(PlayerPlaybackState.Buffering, "Finding source")
                        try {
                            ProviderCatalog.resolveEpisode(episode, playbackPrefs.preferredAudio)
                        } catch (error: CatalogException) {
                            val (message, kind) = when (error) {
                                is CatalogException.Unavailable -> "No native source is available for this episode and audio preference." to PlayerErrorKind.NoSource
                                is CatalogException.Unauthorized -> "Playback source rejected access." to PlayerErrorKind.Unauthorized
                                is CatalogException.Offline -> "Could not reach playback source. Retry playback." to PlayerErrorKind.Network
                                is CatalogException.RateLimited -> "Playback source rate limited this request. Retry shortly." to PlayerErrorKind.Network
                                is CatalogException.InvalidResponse -> "Playback source returned invalid stream data." to PlayerErrorKind.UnsupportedFormat
                            }
                            val report = diagnosticBuffer.formatReport(
                                engine = activeEngineKind,
                                errorKind = kind,
                                message = message,
                            )
                            if (activeEngineKind == PlayerEngineKind.LibMpv) {
                                mpvTransport.showSourceError(message, kind, report)
                            } else {
                                media3Transport.updateError(message, kind, diagnosticReport = report)
                            }
                            return@launch
                        }
                    }
                    else -> episode
                }
                if (generation != loadGeneration) return@launch
                cachedEpisode = resolvedEpisode
                tracePlayback("SourceReady")

                // Select a compatible engine before initializing playback rather than failing with UnsupportedFormat.
                val compatibleEngine = PlaybackEngineSelector.resolveCompatibleEngine(
                    requestedEngine = activeEngineKind,
                    mpvAvailable = mpvAvailable,
                    headers = resolvedEpisode.headers,
                )
                if (compatibleEngine != activeEngineKind) {
                    activeEngineKind = compatibleEngine
                    this@PlaybackSession.activeEngineKind = compatibleEngine
                    if (compatibleEngine == PlayerEngineKind.Media3) {
                        media3Transport.resetForEpisode(resumePositionMs, speed, preferAudio, preferText, textDisabled)
                        showFeedback("Using Media3 for secure header scoping")
                    }
                    persist()
                }

                if (activeEngineKind == PlayerEngineKind.LibMpv) {
                    if ((resolvedEpisode.providerEpisode != null || resolvedEpisode.extensionProviderId != null) &&
                        !isValidStreamUri(resolvedEpisode.uri.toString())
                    ) {
                        val report = diagnosticBuffer.formatReport(
                            engine = activeEngineKind,
                            errorKind = PlayerErrorKind.UnsupportedFormat,
                            message = "Invalid native stream URL.",
                            providerId = resolvedEpisode.extensionProviderId,
                        )
                        mpvTransport.showSourceError(
                            "Invalid native stream URL.",
                            PlayerErrorKind.UnsupportedFormat,
                            report,
                        )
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
                    val (caBundlePath, mpvConfigDir) = withContext(Dispatchers.IO) {
                        MpvCaBundleExporter.export(context.cacheDir)?.absolutePath to
                            MpvSubtitleFontExporter.export(context)
                    }
                    if (generation != loadGeneration) return@launch
                    mpvTransport.loadMedia(
                        uri = resolvedUri,
                        headers = resolvedEpisode.headers,
                        subtitles = subtitles,
                        startPositionMs = resumePositionMs,
                        playWhenReady = isInForeground && userPlayIntent,
                        speed = sanitizePlaybackSpeed(speed),
                        preferAudio = preferAudio,
                        preferText = preferText,
                        textDisabled = textDisabled,
                        subtitleStyle = playbackPrefs.subtitleStyle,
                        fitMode = fitMode,
                        caBundlePath = caBundlePath,
                        configDir = mpvConfigDir,
                    )
                    return@launch
                }

                // Media3 path
                media3Transport.updateState(PlayerPlaybackState.Buffering, "Preparing video")
                media3Transport.positionMs.longValue = resumePositionMs
                media3Transport.bufferedPositionMs.longValue = resumePositionMs

                val renderers = object : DefaultRenderersFactory(context.applicationContext) {
                    override fun buildTextRenderers(
                        context: Context,
                        output: TextOutput,
                        outputLooper: Looper,
                        extensionRendererMode: Int,
                        out: ArrayList<Renderer>,
                    ) {
                        out += object : ForwardingRenderer(TextRenderer(output, outputLooper)) {
                            override fun render(positionUs: Long, elapsedRealtimeUs: Long) {
                                super.render(positionUs - subtitleDelayUs, elapsedRealtimeUs)
                            }
                        }
                    }
                }.setEnableDecoderFallback(true)
                if (Build.HARDWARE == "ranchu" && Build.SUPPORTED_ABIS.firstOrNull() == "x86_64") {
                    renderers.setMediaCodecSelector { mime, secure, tunneling ->
                        val decoders = MediaCodecSelector.DEFAULT.getDecoderInfos(mime, secure, tunneling)
                        decoders.filter { it.softwareOnly }.ifEmpty { decoders }
                    }
                }
                val dataSourceFactory = resolvedMediaDataSource(
                    context = context.applicationContext,
                    episode = resolvedEpisode,
                    diagnostics = diagnosticBuffer,
                )
                val sourceFactory = DefaultMediaSourceFactory(dataSourceFactory)
                    .setLoadErrorHandlingPolicy(object : DefaultLoadErrorHandlingPolicy(1) {
                        override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorInfo): Long {
                            val status = PlaybackErrorPolicy.httpStatus(loadErrorInfo.exception)
                            if (status != null && PlaybackErrorPolicy.isPermanentHttpStatus(status)) {
                                return C.TIME_UNSET
                            }
                            return if (loadErrorInfo.errorCount > 1) C.TIME_UNSET
                            else super.getRetryDelayMsFor(loadErrorInfo)
                        }
                    })
                val engine = ExoPlayer.Builder(context.applicationContext, renderers)
                    .setMediaSourceFactory(sourceFactory)
                    .build()
                if (generation != loadGeneration) {
                    engine.release()
                    return@launch
                }
                media3Player = engine
                val activeSpeed = sanitizePlaybackSpeed(speed)
                media3Transport.attach(engine, activeSpeed, preferAudio, preferText, textDisabled)
                media3Transport.updateState(PlayerPlaybackState.Buffering, "Preparing video")
                val audioAttributes = AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                    .build()
                engine.setAudioAttributes(audioAttributes, true)
                engine.setHandleAudioBecomingNoisy(true)
                engine.setPlaybackSpeed(activeSpeed)

                val decodedTextPref = SubtitlePolicy.decodePreference(preferText)
                val trackParamsBuilder = engine.trackSelectionParameters.buildUpon()
                    .setPreferredAudioLanguage(preferAudio)
                    .setPreferredTextLanguage(decodedTextPref.language)
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, textDisabled || decodedTextPref.disabled)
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

                    override fun onLoadError(
                        eventTime: AnalyticsListener.EventTime,
                        loadEventInfo: LoadEventInfo,
                        mediaLoadData: MediaLoadData,
                        error: IOException,
                        wasCanceled: Boolean,
                    ) {
                        if (media3Player !== engine || wasCanceled) return
                        val resourceType = PlaybackDiagnosticBuffer.classifyResourceType(
                            dataType = mediaLoadData.dataType,
                            trackType = mediaLoadData.trackType,
                        )
                        val httpStatus = PlaybackErrorPolicy.httpStatus(error)
                        val mediaUrl = resolvedEpisode.uri.toString().toHttpUrlOrNull()
                        val reqUrl = loadEventInfo.uri.toString().toHttpUrlOrNull()
                        val crossOrigin = if (mediaUrl != null && reqUrl != null) {
                            !PlaybackHeaderPolicy.isSameOrigin(
                                reqUrl.scheme, reqUrl.host, reqUrl.port,
                                mediaUrl.scheme, mediaUrl.host, mediaUrl.port,
                            )
                        } else {
                            false
                        }
                        val redactedUrl = PlaybackDiagnosticBuffer.redactUrl(loadEventInfo.uri.toString())
                        val detail = PlaybackDiagnosticBuffer.redactText(error.javaClass.simpleName)
                        val stage = if (mediaLoadData.trackType == C.TRACK_TYPE_TEXT) "subtitle-load-error" else "load-error"
                        diagnosticBuffer.record(
                            PlaybackDiagnosticEvent(
                                timestampMs = System.currentTimeMillis(),
                                stage = stage,
                                resourceType = resourceType,
                                httpStatus = httpStatus,
                                redactedUrl = redactedUrl,
                                crossOrigin = crossOrigin,
                                detail = detail,
                            ),
                        )
                        Log.w(
                            "StillPlayback",
                            "Media3 $stage type=$resourceType status=${httpStatus ?: -1} crossOrigin=$crossOrigin url=$redactedUrl err=$detail",
                        )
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

                    private var lastLoggedCueCount = 0

                    override fun onCues(cueGroup: CueGroup) {
                        if (media3Player !== engine) return
                        renderSubtitleCues?.invoke(cueGroup.cues)
                        val count = cueGroup.cues.size
                        if (count > 0) {
                            val firstCue = !media3Transport.snapshot.captionReceived
                            media3Transport.updateCaptionReceived()
                            if (firstCue || count != lastLoggedCueCount) {
                                lastLoggedCueCount = count
                                val sv = videoView?.subtitleView
                                val bounds = if (sv != null) {
                                    "vis=${sv.visibility == android.view.View.VISIBLE} size=${sv.width}x${sv.height}"
                                } else {
                                    "attached=false"
                                }
                                diagnosticBuffer.record(
                                    PlaybackDiagnosticEvent(
                                        timestampMs = System.currentTimeMillis(),
                                        stage = "subtitle-cues",
                                        resourceType = "subtitle",
                                        detail = "count=$count $bounds",
                                    ),
                                )
                            }
                        }
                    }

                    override fun onPlaybackStateChanged(playbackState: Int) {
                        if (media3Player !== engine) return
                        if (engine.playerError == null) {
                            media3Transport.updateState(
                                playbackState.toPlayerPlaybackState(),
                                if (media3Transport.snapshot.firstFrameRendered) "Buffering" else "Preparing video",
                            )
                        }
                        if (playbackState == Player.STATE_ENDED) {
                            database.markCompletedAsync(
                                episode.key,
                                durationMs = engine.duration.coerceAtLeast(0L),
                                animeId = episode.animeId,
                                title = episode.title,
                            )
                        }
                    }

                    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                        if (media3Player === engine) media3Transport.updatePlayRequest(playWhenReady)
                    }

                    override fun onIsPlayingChanged(isPlaying: Boolean) {
                        if (media3Player === engine) media3Transport.updatePlaying(isPlaying)
                    }

                    override fun onRenderedFirstFrame() {
                        if (media3Player === engine && !media3Transport.snapshot.firstFrameRendered) {
                            media3Transport.updateFirstFrame()
                            tracePlayback("FirstMedia3Frame")
                        }
                    }

                    override fun onTracksChanged(currentTracks: Tracks) {
                        if (media3Player === engine) {
                            media3Transport.updateTracks(currentTracks)
                            media3Transport.applyPreferredSubtitleRole()
                        }
                    }

                    override fun onPlayerError(failure: PlaybackException) {
                        if (media3Player !== engine) return
                        val httpStatus = PlaybackErrorPolicy.httpStatus(failure)
                        val causeTypes = generateSequence(failure as Throwable) { it.cause }
                            .take(8).joinToString("/") { it.javaClass.simpleName }
                        Log.w("StillPlayback", "Media3 ${failure.errorCodeName} status=${httpStatus ?: -1} causes=$causeTypes")
                        val kind = PlaybackErrorPolicy.classifyErrorKind(failure.errorCode, httpStatus)
                        val currentId = selectedSourceId
                            ?: availableSources.firstOrNull { it.url == resolvedEpisode.uri.toString() }?.id
                        val isRefreshableFailure = httpStatus == 401 || httpStatus == 403 || httpStatus == 404 || httpStatus == 410
                        if (isRefreshableFailure &&
                            resolvedEpisode.extensionProviderId != null &&
                            currentId != null &&
                            currentId !in refreshAttemptedForSourceIds
                        ) {
                            val currentOption = availableSources.firstOrNull { it.id == currentId }
                            if (resolvedEpisode.canRefresh && currentOption != null) {
                                refreshAttemptedForSourceIds = refreshAttemptedForSourceIds + currentId
                                scope.launch(Dispatchers.Main) {
                                    if (media3Player !== engine) return@launch
                                    val refreshed = StillExtensionController.refreshSource(context, currentOption)
                                    val freshOption = refreshed.getOrNull()
                                    if (media3Player !== engine) return@launch
                                    if (freshOption != null) {
                                        prepareTransition()
                                        selectedSourceId = freshOption.id
                                        availableSources = (availableSources.filterNot { it.id == currentId } + freshOption)
                                            .distinctBy(ExtensionSourceOption::id)
                                        cachedEpisode = ProviderCatalog.applySourceOption(episode, freshOption, availableSources)
                                        open()
                                    } else {
                                        retryResolution()
                                    }
                                }
                                return
                            } else if (PlaybackHeaderPolicy.isSourceExpired(resolvedEpisode.expiresAtMs)) {
                                refreshAttemptedForSourceIds = refreshAttemptedForSourceIds + currentId
                                scope.launch(Dispatchers.Main) {
                                    if (media3Player === engine) retryResolution()
                                }
                                return
                            }
                        }
                        if (kind !in setOf(PlayerErrorKind.Unauthorized, PlayerErrorKind.ProtectedMedia) &&
                            resolvedEpisode.extensionProviderId != null && availableSources.size > 1
                        ) {
                            val updatedFailed = if (currentId != null) failedSourceIds + currentId else failedSourceIds
                            val nextSource = availableSources.firstOrNull {
                                it.id !in updatedFailed && !PlaybackHeaderPolicy.isSourceExpired(it.expiresAtMs)
                            }
                            if (nextSource != null) {
                                failedSourceIds = updatedFailed
                                // Queue the transition so the player listener can return before release.
                                scope.launch(Dispatchers.Main) {
                                    if (media3Player === engine) selectSource(nextSource, automatic = true)
                                }
                                return
                            }
                        }
                        val fallbackEligible = mpvAvailable &&
                            !PlaybackHeaderPolicy.requiresOriginScopedClient(resolvedEpisode.headers) &&
                            httpStatus == null &&
                            resolvedEpisode.providerEpisode == null &&
                            MpvFallbackPolicy.shouldOfferFallback(
                                currentEngine = PlayerEngineKind.Media3,
                                alreadyAttempted = fallbackAttemptedForEpisode,
                                errorCode = failure.errorCode,
                                uri = resolvedEpisode.uri,
                            )
                        if (fallbackEligible && request.enginePreference == PlayerEnginePreference.Auto) {
                            scope.launch(Dispatchers.Main) {
                                if (media3Player === engine) switchEngine(PlayerEngineKind.LibMpv, true)
                            }
                            return
                        }
                        val errorMessage = PlaybackErrorPolicy.classifyErrorMessage(
                            errorCode = failure.errorCode,
                            httpStatus = httpStatus,
                            fallbackAvailable = fallbackEligible,
                        )
                        val report = diagnosticBuffer.formatReport(
                            engine = PlayerEngineKind.Media3,
                            errorKind = kind,
                            errorCodeName = failure.errorCodeName,
                            httpStatus = httpStatus,
                            message = errorMessage,
                            providerId = resolvedEpisode.extensionProviderId,
                            sourceExpiresAtMs = resolvedEpisode.expiresAtMs,
                            canRefresh = resolvedEpisode.canRefresh,
                        )
                        media3Transport.updateError(
                            message = errorMessage,
                            errorKind = kind,
                            fallbackAvailable = fallbackEligible,
                            fallbackEligible = fallbackEligible,
                            diagnosticReport = report,
                        )
                    }
                })
                val subtitles = resolvedEpisode.externalSubtitles + listOfNotNull(resolvedEpisode.subtitle?.let {
                    ExternalPlaybackSubtitle(it, "en", "English", true)
                })
                val resolvedSubs = ArrayList<Pair<ExternalPlaybackSubtitle, SubtitleResolution>>(subtitles.size)
                val recognizedFormats = LinkedHashSet<String>()
                subtitles.forEach { track ->
                    var resolution = SubtitlePolicy.resolveMimeType(
                        declaredFormat = track.format,
                        uriPath = track.uri.lastPathSegment ?: track.uri.path,
                    )
                    if (resolution.mimeType == null && track.uri.scheme.equals("https", ignoreCase = true)) {
                        resolution = withContext(Dispatchers.IO) {
                            probeSubtitleFormat(track.uri.toString(), resolvedEpisode)
                        }
                    }
                    val mime = resolution.mimeType
                    if (mime == null) {
                        diagnosticBuffer.record(
                            PlaybackDiagnosticEvent(
                                timestampMs = System.currentTimeMillis(),
                                stage = "subtitle-format-unknown",
                                resourceType = "subtitle",
                                redactedUrl = PlaybackDiagnosticBuffer.redactUrl(track.uri.toString()),
                                detail = "lang=${track.language} declared=${track.format ?: "none"} source=${resolution.source}",
                            ),
                        )
                        Log.w("StillPlayback", "Unknown subtitle format for lang=${track.language} declared=${track.format ?: "none"}")
                        return@forEach
                    }
                    recognizedFormats += "${SubtitlePolicy.formatLabel(mime)}(${resolution.source})"
                    resolvedSubs += track to resolution
                }
                val supportedTracks = resolvedSubs.map { it.first }
                val preferredSubIdx = SubtitlePolicy.selectPreferredIndex(
                    tracks = supportedTracks,
                    preferredLanguage = preferText,
                    textDisabled = textDisabled,
                )
                val subtitleConfigs = ArrayList<MediaItem.SubtitleConfiguration>(resolvedSubs.size)
                resolvedSubs.forEachIndexed { idx, (track, resolution) ->
                    val mime = resolution.mimeType ?: return@forEachIndexed
                    val normalizedLang = SubtitlePolicy.normalizeLanguage(track.language) ?: track.language
                    val isSelected = preferredSubIdx == idx
                    val isForced = SubtitlePolicy.classifyRole(track.label, track.language) == SubtitleTrackRole.Forced
                    // Set SELECTION_FLAG_DEFAULT on at most one track so Media3 selects the intended track.
                    val flags = (if (isSelected) C.SELECTION_FLAG_DEFAULT else 0) or
                        (if (isForced) C.SELECTION_FLAG_FORCED else 0)
                    subtitleConfigs += MediaItem.SubtitleConfiguration.Builder(track.uri)
                        .setMimeType(mime)
                        .setLanguage(normalizedLang)
                        .setLabel(track.label)
                        .setSelectionFlags(flags)
                        .build()
                }
                diagnosticBuffer.record(
                    PlaybackDiagnosticEvent(
                        timestampMs = System.currentTimeMillis(),
                        stage = if (subtitles.isEmpty()) "subtitles-none" else "subtitles-discovered",
                        resourceType = "subtitle",
                        detail = "external=${subtitles.size} loaded=${subtitleConfigs.size} selectedIdx=${preferredSubIdx ?: -1} formats=${recognizedFormats.joinToString(",")} pref=${if (textDisabled) "off" else preferText ?: "auto"}",
                    ),
                )
                val item = MediaItem.Builder()
                    .setMediaId(episode.key)
                    .setUri(resolvedEpisode.uri)
                    .setMimeType(resolvedEpisode.mimeType)
                    .setSubtitleConfigurations(subtitleConfigs)
                engine.setMediaItem(item.build(), resumePositionMs)
                engine.playWhenReady = isInForeground && userPlayIntent
                tracePlayback("PrepareMedia3")
                engine.prepare()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (generation != loadGeneration) return@launch
                Log.w("StillPlayback", "Preparation failed (${error.javaClass.simpleName})")
                val message = "Could not prepare this video."
                if (activeEngineKind == PlayerEngineKind.LibMpv) mpvTransport.showSourceError(message, PlayerErrorKind.Unknown)
                else media3Transport.updateError(message, PlayerErrorKind.Unknown)
            }
        }
    }

    private val subtitleProbeClient by lazy {
        okhttp3.OkHttpClient.Builder()
            .connectTimeout(4, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(4, java.util.concurrent.TimeUnit.SECONDS)
            .followSslRedirects(false)
            .build()
    }

    fun buildDiagnosticsReport(): String {
        val snap = activeTransport.snapshot
        val subView = videoView?.subtitleView
        val subViewInfo = if (subView != null) {
            "visible=${subView.visibility == android.view.View.VISIBLE} size=${subView.width}x${subView.height}"
        } else {
            "attached=false"
        }
        val textTracks = snap.textTracks
        val selectedSub = textTracks.firstOrNull { it.selected }
        return buildString {
            appendLine(
                diagnosticBuffer.formatReport(
                    engine = activeEngineKind,
                    errorKind = snap.errorKind,
                    message = snap.errorMessage,
                    providerId = cachedEpisode?.extensionProviderId,
                    sourceExpiresAtMs = cachedEpisode?.expiresAtMs,
                    canRefresh = cachedEpisode?.canRefresh,
                ),
            )
            appendLine("textTracks=${textTracks.size} selectedSub=${selectedSub?.label ?: "none"}(${selectedSub?.language ?: "-"})")
            appendLine("textDisabled=$textDisabled cueReceived=${snap.captionReceived} subtitleView=($subViewInfo)")
            val mpvLogs = mpvTransport.recentLogsSnapshot()
            if (mpvLogs.isNotEmpty()) {
                appendLine("mpvRecentLogs:")
                mpvLogs.forEach { appendLine("  $it") }
            }
            if (!snap.diagnosticReport.isNullOrBlank()) {
                appendLine("activeDiagnosticReport:")
                appendLine(snap.diagnosticReport)
            }
        }.trimEnd()
    }

    private fun probeSubtitleFormat(urlString: String, episode: PlayableEpisode): SubtitleResolution {
        val targetUrl = urlString.toHttpUrlOrNull() ?: return SubtitleResolution(null, "invalid-url")
        if (!targetUrl.isHttps) return SubtitleResolution(null, "non-https")
        val mediaUrl = episode.uri.toString().toHttpUrlOrNull()
        val requestBuilder = okhttp3.Request.Builder()
            .url(targetUrl)
            .header("Range", "bytes=0-511")
        if (mediaUrl != null) {
            PlaybackHeaderPolicy.sanitizeHeaders(episode.headers).forEach { (name, value) ->
                if (PlaybackHeaderPolicy.shouldAttachHeader(
                        headerName = name,
                        headerValue = value,
                        requestScheme = targetUrl.scheme,
                        requestHost = targetUrl.host,
                        requestPort = targetUrl.port,
                        mediaScheme = mediaUrl.scheme,
                        mediaHost = mediaUrl.host,
                        mediaPort = mediaUrl.port,
                        isExternalSubtitle = true,
                    )
                ) {
                    requestBuilder.header(name, value)
                }
            }
        }
        return runCatching {
            subtitleProbeClient.newCall(requestBuilder.build()).execute().use { response ->
                val contentType = response.header("Content-Type")
                diagnosticBuffer.record(
                    PlaybackDiagnosticEvent(
                        timestampMs = System.currentTimeMillis(),
                        stage = "subtitle-probe",
                        resourceType = "subtitle",
                        httpStatus = response.code,
                        redactedUrl = PlaybackDiagnosticBuffer.redactUrl(urlString),
                        detail = "contentType=${contentType ?: "none"}",
                    ),
                )
                if (!response.isSuccessful) {
                    return@use SubtitleResolution(null, "http-${response.code}")
                }
                val buf = ByteArray(512)
                var total = 0
                response.body?.byteStream()?.let { stream ->
                    while (total < buf.size) {
                        val read = stream.read(buf, total, buf.size - total)
                        if (read <= 0) break
                        total += read
                    }
                }
                val prefix = if (total > 0) buf.copyOf(total).toString(Charsets.UTF_8) else ""
                SubtitlePolicy.resolveMimeType(
                    declaredFormat = null,
                    uriPath = targetUrl.encodedPath,
                    contentType = contentType,
                    contentPrefix = prefix,
                )
            }
        }.getOrElse { SubtitleResolution(null, "probe-error") }
    }
}
