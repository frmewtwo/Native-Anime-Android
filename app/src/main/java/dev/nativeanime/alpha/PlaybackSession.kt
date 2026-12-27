package dev.nativeanime.alpha

import android.content.Context
import android.os.Build
import android.os.Bundle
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
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy.LoadErrorInfo
import androidx.media3.ui.PlayerView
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
    private var openJob: Job? = null
    private var discoveryJob: Job? = null
    private var loadGeneration = 0
    private var playbackPrefs = StillPlaybackPreferences()
    private var configured = false
    private var isInForeground by mutableStateOf(false)
    private var cachedEpisode: PlayableEpisode? = null
    private var failedSourceIds = emptySet<String>()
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
            }
        }
        scope.launch {
            while (isActive) {
                delay(15_000)
                if (isInForeground && activeTransport.snapshot.isPlaying) checkpoint()
            }
        }
    }

    fun configure(prefs: StillPlaybackPreferences) {
        playbackPrefs = prefs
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
        forceSourceRefresh = false
        fallbackAttemptedForEpisode = false
        userPlayIntent = true
        open()
        persist()
    }

    fun selectSource(chosen: ExtensionSourceOption, automatic: Boolean = false) {
        if (chosen.expiresAtMs?.let { it <= System.currentTimeMillis().toULong() } == true) {
            providerPreference = chosen.providerId
            retryResolution()
            return
        }
        if (chosen.id == selectedSourceId) return
        prepareTransition()
        if (!automatic) {
            failedSourceIds = emptySet()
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
        selectedSourceId = null
        sourceOutcomes = emptyMap()
        fallbackAttemptedForEpisode = false
        forceSourceRefresh = true
        open()
    }

    fun switchEngine(target: PlayerEngineKind, isAutoFallback: Boolean) {
        if (target == activeEngineKind) return
        if (target == PlayerEngineKind.LibMpv && (!mpvAvailable || cachedEpisode?.headers?.isNotEmpty() == true)) {
            showFeedback(if (mpvAvailable) "This source requires Media3 request handling" else "Native libmpv is unavailable")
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
        val activeEngineKind = this.activeEngineKind
        val mpvTransport = this.mpvTransport
        val requestedPosition = this.requestedPosition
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

                val resolvedEpisode = cachedEpisode ?: when {
                    episode.extensionProviderId != null -> {
                        val preselected = availableSources.firstOrNull { it.id == selectedSourceId }
                        if (preselected != null) {
                            ProviderCatalog.applySourceOption(episode, preselected, availableSources)
                        } else {
                            if (activeEngineKind == PlayerEngineKind.LibMpv) mpvTransport.showResolving()
                            else media3Transport.updateState(PlayerPlaybackState.Buffering, "Finding source")
                            try {
                                resolveProgressively(episode, generation)
                            } catch (error: ExtensionPlaybackException) {
                                if (activeEngineKind == PlayerEngineKind.LibMpv) mpvTransport.showSourceError(error.message, error.errorKind)
                                else media3Transport.updateError(error.message, error.errorKind)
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
                            if (activeEngineKind == PlayerEngineKind.LibMpv) mpvTransport.showSourceError(message, kind)
                            else media3Transport.updateError(message, kind)
                            return@launch
                        }
                    }
                    else -> episode
                }
                if (generation != loadGeneration) return@launch
                cachedEpisode = resolvedEpisode
                tracePlayback("SourceReady")

                if (activeEngineKind == PlayerEngineKind.LibMpv) {
                    if (resolvedEpisode.headers.isNotEmpty()) {
                        mpvTransport.showSourceError(
                            "This source requires Media3 request handling.",
                            PlayerErrorKind.UnsupportedFormat,
                        )
                        return@launch
                    }
                    if ((resolvedEpisode.providerEpisode != null || resolvedEpisode.extensionProviderId != null) &&
                        !isValidStreamUri(resolvedEpisode.uri.toString())
                    ) {
                        mpvTransport.showSourceError(
                            "Invalid native stream URL.",
                            PlayerErrorKind.UnsupportedFormat,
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
                    )
                    return@launch
                }

                // Media3 path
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
                        if (media3Player === engine) media3Transport.updateTracks(currentTracks)
                    }

                    override fun onPlayerError(failure: PlaybackException) {
                        if (media3Player !== engine) return
                        val httpStatus = PlaybackErrorPolicy.httpStatus(failure)
                        val causeTypes = generateSequence(failure as Throwable) { it.cause }
                            .take(8).joinToString("/") { it.javaClass.simpleName }
                        Log.w("StillPlayback", "Media3 ${failure.errorCodeName} status=${httpStatus ?: -1} causes=$causeTypes")
                        val kind = PlaybackErrorPolicy.classifyErrorKind(failure.errorCode, httpStatus)
                        if (kind !in setOf(PlayerErrorKind.Unauthorized, PlayerErrorKind.ProtectedMedia) &&
                            resolvedEpisode.extensionProviderId != null && availableSources.size > 1
                        ) {
                            val currentId = selectedSourceId
                                ?: availableSources.firstOrNull { it.url == resolvedEpisode.uri.toString() }?.id
                            val updatedFailed = if (currentId != null) failedSourceIds + currentId else failedSourceIds
                            val nextSource = availableSources.firstOrNull { it.id !in updatedFailed }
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
                            resolvedEpisode.headers.isEmpty() &&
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
                        media3Transport.updateError(
                            message = PlaybackErrorPolicy.classifyErrorMessage(
                                errorCode = failure.errorCode,
                                httpStatus = httpStatus,
                                fallbackAvailable = fallbackEligible,
                            ),
                            errorKind = kind,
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
}
