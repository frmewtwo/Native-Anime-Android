package dev.nativeanime.alpha

import android.content.Context
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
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
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uniffi.native_anime_core.ProviderDiscoveryOutcome
import uniffi.native_anime_core.TaskPriority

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
    private data class PrefetchKey(
        val episodeKey: String,
        val provider: String?,
        val audio: String,
        val quality: String,
        val providerGeneration: Long,
    )
    private class Prefetch(val key: PrefetchKey, val started: Long, val traceId: ULong) {
        val updates = MutableStateFlow<Map<String, Pair<ProviderDiscoveryOutcome, List<ExtensionSourceOption>>>>(emptyMap())
        lateinit var result: Deferred<PlayableEpisode>
    }
    private var prefetch: Prefetch? = null
    private var recentResolutionMs = 4_000L
    private var startupTrace: StartupLatency.Trace? = null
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

    private fun prefetchKey(episode: PlayableEpisode, provider: String?) = PrefetchKey(
        episode.key,
        provider,
        ExtensionSourcePolicy.audioVariantForPreference(playbackPrefs.preferredAudio).name,
        playbackPrefs.qualityPreference,
        ProviderCatalog.currentAvailabilityGeneration(),
    )

    private fun maybePrefetchNextEpisode() {
        if (!playbackPrefs.autoNext) return
        val active = activeTransport
        val snapshot = active.snapshot
        if (snapshot.state != PlayerPlaybackState.Ready) {
            if (prefetch?.result?.isActive == true) clearPrefetch()
            return
        }
        val duration = snapshot.durationMs
        val position = active.positionMs.longValue
        if (duration <= 0) return
        val remaining = ((duration - position).coerceAtLeast(0) / speed.coerceAtLeast(0.25f)).toLong()
        val maxLead = if (cachedEpisode?.expiresAtMs == null) 12_000L else 35_000L
        val lead = (recentResolutionMs * 3 + 3_000).coerceIn(8_000L, maxLead)
        if (position < duration * 0.85 || remaining > lead) {
            if (prefetch?.result?.isActive == true) clearPrefetch()
            return
        }
        val next = request.episodes.getOrNull(index + 1) ?: return
        if (!next.requiresExtensionResolution) return
        val preferred = next.requiredExtensionEpisodeId?.let { next.extensionProviderId }
            ?: providerPreference ?: next.extensionProviderId
        val key = prefetchKey(next, preferred)
        val now = SystemClock.elapsedRealtime()
        val existing = prefetch
        if (existing?.key == key && (
                existing.result.isActive || now - existing.started < 30_000 ||
                    (now - existing.started < 120_000 && existing.updates.value.values.any { (_, sources) ->
                        sources.any { source ->
                            if (next.requiredExtensionEpisodeId != null && source.providerId != next.extensionProviderId) {
                                false
                            } else {
                                isPrefetchedSourceFresh(source.expiresAtMs, now - existing.started, remaining + 2_000)
                            }
                        }
                    })
                )
        ) return
        clearPrefetch()
        val pending = Prefetch(key, now, StartupLatency.begin().id.toULong())
        val prefs = playbackPrefs
        pending.result = scope.async(start = CoroutineStart.LAZY) {
            if (!withContext(Dispatchers.IO) { allowsSpeculativeProviderNetwork(context) }) return@async next
            val result = ProviderCatalog.resolveExtensionEpisode(
                context = context,
                request = request,
                episode = next,
                audioPreference = prefs.preferredAudio,
                preferredQuality = prefs.qualityPreference,
                preferredProviderId = preferred,
                priority = TaskPriority.NORMAL,
                traceId = pending.traceId,
                onSources = { outcome, sources ->
                    pending.updates.update { it + (outcome.providerId to (outcome to sources)) }
                },
            )
            if (prefetch === pending && result.availableSources.any {
                    isPrefetchedSourceFresh(it.expiresAtMs, SystemClock.elapsedRealtime() - pending.started, remaining + 2_000)
                }
            ) prefetchedEpisodeKey = next.key
            result
        }
        prefetch = pending
        pending.result.start()
    }

    private fun clearPrefetch() {
        prefetch?.result?.cancel()
        prefetch = null
        prefetchedEpisodeKey = null
    }

    fun configure(prefs: StillPlaybackPreferences) {
        playbackPrefs = prefs
        val delayUs = prefs.subtitleStyle.delayMs * 1000L
        if (subtitleDelayUs != delayUs) {
            subtitleDelayUs = delayUs
            // Reset text renderer lookahead when the timing changes during playback.
            media3Player?.let { it.seekTo(it.currentPosition) }
        }
        if (!prefs.autoNext) clearPrefetch()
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
            if (!wantsMpv) {
                mpvAvailable = MpvEngineBridge.isAvailable
                open()
                return@launch
            }
            mpvAvailable = MpvEngineBridge.awaitAvailability()
            activeEngineKind = if (mpvAvailable) PlayerEngineKind.LibMpv else PlayerEngineKind.Media3
            open()
        }
    }

    fun setForeground(value: Boolean) {
        if (isInForeground == value) return
        if (!value) {
            userPlayIntent = playIntent
            checkpoint()
        }
        isInForeground = value
        if (!value) clearPrefetch()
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
        val next = request.episodes[nextIndex]
        val preferred = next.requiredExtensionEpisodeId?.let { next.extensionProviderId }
            ?: providerPreference ?: next.extensionProviderId
        val adoptPrefetch = prefetch?.key == prefetchKey(next, preferred)
        retire(keepPrefetch = adoptPrefetch)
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
        if (target == PlayerEngineKind.LibMpv && requiresMedia3) {
            showFeedback("This source requires Media3 for secure header scoping")
            return
        }
        if (target == PlayerEngineKind.LibMpv && !mpvAvailable) {
            if (MpvEngineBridge.availabilityState.value == MpvAvailabilityState.Unavailable) {
                showFeedback("Native libmpv is unavailable")
                return
            }
            scope.launch {
                val ready = MpvEngineBridge.awaitAvailability()
                mpvAvailable = ready
                if (ready) switchEngine(PlayerEngineKind.LibMpv, isAutoFallback)
                else showFeedback("Native libmpv is unavailable")
            }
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

    private fun retire(keepPrefetch: Boolean = false) {
        loadGeneration++
        openJob?.cancel()
        openJob = null
        discoveryJob?.cancel()
        discoveryJob = null
        if (!keepPrefetch) clearPrefetch()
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
        val resolutionStarted = SystemClock.elapsedRealtime()
        val preferred = providerPreference ?: episode.extensionProviderId
        val requiredProvider = episode.requiredExtensionEpisodeId?.let { episode.extensionProviderId } ?: explicitProviderId
        val refresh = forceSourceRefresh
        forceSourceRefresh = false
        findingSources = true

        fun accept(sources: List<ExtensionSourceOption>) {
            if (loadGeneration != generation) return
            val usable = sources.filterNot { PlaybackHeaderPolicy.isSourceExpired(it.expiresAtMs, skewMs = 2_000) }
            if (usable.isEmpty()) return
            val merged = LinkedHashMap<String, ExtensionSourceOption>(availableSources.size + usable.size)
            var changed = false
            for (existing in availableSources) {
                if (PlaybackHeaderPolicy.isSourceExpired(existing.expiresAtMs)) {
                    changed = true
                } else {
                    merged[existing.id] = existing
                }
            }
            for (candidate in usable) {
                val previous = merged.put(candidate.id, candidate)
                if (previous != candidate) changed = true
            }
            if (changed) {
                availableSources = merged.values.toList()
            }
            if (first.isCompleted) return
            val chosen = if (requiredProvider != null) {
                usable.firstOrNull { it.providerId == requiredProvider } ?: return
            } else {
                usable.firstOrNull { it.providerId == preferred } ?: usable.first()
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
            fun deliver(outcome: ProviderDiscoveryOutcome, batch: List<ExtensionSourceOption>) {
                if (loadGeneration != generation) return
                sourceOutcomes = sourceOutcomes + (outcome.providerId to outcome)
                accept(batch)
            }
            try {
                val pending = prefetch?.takeIf {
                    !refresh && explicitProviderId == null &&
                        SystemClock.elapsedRealtime() - it.started < 120_000 &&
                        it.key == prefetchKey(episode, requiredProvider ?: preferred)
                }
                if (pending == null && prefetch?.key?.episodeKey == episode.key) clearPrefetch()
                if (pending != null) {
                    prefetch = null
                    StillExtensionController.promoteDiscovery(
                        ProviderCatalog.resolutionRequestKey(episode.key, TaskPriority.NORMAL, pending.traceId),
                    )
                    startupTrace?.adoptPrefetch(pending.traceId)
                    fun fresh(sources: List<ExtensionSourceOption>) = sources.filter {
                        isPrefetchedSourceFresh(it.expiresAtMs, SystemClock.elapsedRealtime() - pending.started, 2_000)
                    }
                    val updates = launch(start = CoroutineStart.UNDISPATCHED) {
                        pending.updates.collect { batches ->
                            batches.values.forEach { (outcome, sources) -> deliver(outcome, fresh(sources)) }
                        }
                    }
                    try {
                        accept(fresh(pending.result.await().availableSources))
                    } catch (error: CancellationException) {
                        if (!isActive) throw error
                    } catch (_: Exception) {
                        // A speculative failure gets a normal foreground attempt.
                    } finally {
                        updates.cancel()
                        pending.result.cancel()
                    }
                    pending.updates.value.values.forEach { (outcome, sources) -> deliver(outcome, fresh(sources)) }
                    if (first.isCompleted) return@launch
                }
                val resolved = ProviderCatalog.resolveExtensionEpisode(
                    context = context,
                    request = request,
                    episode = episode,
                    audioPreference = playbackPrefs.preferredAudio,
                    preferredQuality = playbackPrefs.qualityPreference,
                    preferredProviderId = requiredProvider ?: preferred,
                    forceRefresh = refresh,
                    traceId = startupTrace?.id?.toULong() ?: 0uL,
                    onSources = { outcome, batch ->
                        scope.launch(Dispatchers.Main) {
                            deliver(outcome, batch)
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
        return first.await().also {
            val elapsed = (SystemClock.elapsedRealtime() - resolutionStarted).coerceIn(750L, 15_000L)
            recentResolutionMs = (recentResolutionMs * 2 + elapsed) / 3
        }
    }

    private fun tracePlayback(stage: String) {
        if (context.packageName.endsWith(".smoke")) {
            Log.i("StillPlayback", "$stage elapsedMs=${android.os.SystemClock.elapsedRealtime()}")
        }
    }

    private fun open() {
        val episode = currentEpisode
        val generation = ++loadGeneration
        val trace = StartupLatency.begin()
        startupTrace = trace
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
                val resume = async {
                    requestedPosition ?: try {
                        if (playbackPrefs.resumeMode == "start_over" ||
                            (request.startAtBeginning && index == request.initialIndex)
                        ) 0L
                        else withContext(Dispatchers.IO) { database.getPositionMs(episode.key) }
                    } catch (error: CancellationException) {
                        throw error
                    } catch (_: Exception) {
                        0L
                    }
                }

                // Never reuse an expired cached episode; refresh if supported, otherwise resolve fresh sources.
                var usableCached = cachedEpisode
                if (usableCached != null && PlaybackHeaderPolicy.isSourceExpired(usableCached.expiresAtMs)) {
                    val expiredSourceId = selectedSourceId
                    val expiredOption = availableSources.firstOrNull { it.id == expiredSourceId }
                    cachedEpisode = null
                    availableSources = availableSources.filterNot { PlaybackHeaderPolicy.isSourceExpired(it.expiresAtMs) }
                    selectedSourceId = null
                    val required = episode.requiredExtensionEpisodeId?.let { episode.extensionProviderId } ?: explicitProviderId
                    val alternatives = availableSources.filter {
                        it.id !in failedSourceIds && (required == null || it.providerId == required)
                    }
                    val alternative = alternatives.firstOrNull { it.providerId == providerPreference }
                        ?: alternatives.firstOrNull()
                    if (alternative != null) {
                        selectedSourceId = alternative.id
                        providerPreference = alternative.providerId
                        usableCached = ProviderCatalog.applySourceOption(episode, alternative, availableSources)
                    } else if (usableCached.canRefresh &&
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
                    episode.requiresExtensionResolution -> {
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
                    else -> episode
                }
                if (generation != loadGeneration) return@launch
                cachedEpisode = resolvedEpisode
                tracePlayback("SourceReady")
                trace.mark("TTFS")
                val resumePositionMs = resume.await()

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
                    if (resolvedEpisode.extensionProviderId != null &&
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
                    val subtitleStarted = SystemClock.elapsedRealtime()
                    val (resolvedUri, subtitles, caBundlePath, mpvConfigDir) = coroutineScope {
                        val streamUriTask = async(Dispatchers.IO) {
                            resolveMpvReadableUri(context, resolvedEpisode.uri)
                        }
                        val subtitlesTask = async(Dispatchers.IO) {
                            resolvedEpisode.externalSubtitles.map {
                                it.copy(uri = resolveMpvReadableUri(context, it.uri))
                            } + listOfNotNull(resolvedEpisode.subtitle?.let {
                                ExternalPlaybackSubtitle(resolveMpvReadableUri(context, it), "en", "English", true)
                            })
                        }
                        val caTask = async(Dispatchers.IO) {
                            MpvCaBundleExporter.export(context.cacheDir)?.absolutePath
                        }
                        val fontTask = async(Dispatchers.IO) {
                            MpvSubtitleFontExporter.export(context)
                        }
                        val resolvedSubs = subtitlesTask.await()
                        trace.span("mpv-subtitle-prepare", subtitleStarted)
                        arrayOf<Any?>(streamUriTask.await(), resolvedSubs, caTask.await(), fontTask.await())
                    }
                    @Suppress("UNCHECKED_CAST")
                    val mpvUri = resolvedUri as android.net.Uri
                    @Suppress("UNCHECKED_CAST")
                    val mpvSubtitles = subtitles as List<ExternalPlaybackSubtitle>
                    val mpvCaPath = caBundlePath as String?
                    val mpvDir = mpvConfigDir as String?
                    if (generation != loadGeneration) return@launch
                    trace.mark("mpv-engine-prepare")
                    mpvTransport.loadMedia(
                        context = context,
                        uri = mpvUri,
                        headers = resolvedEpisode.headers,
                        subtitles = mpvSubtitles,
                        startPositionMs = resumePositionMs,
                        playWhenReady = isInForeground && userPlayIntent,
                        speed = sanitizePlaybackSpeed(speed),
                        preferAudio = preferAudio,
                        preferText = preferText,
                        textDisabled = textDisabled,
                        subtitleStyle = playbackPrefs.subtitleStyle,
                        fitMode = fitMode,
                        caBundlePath = mpvCaPath,
                        configDir = mpvDir,
                    )
                    launch {
                        snapshotFlow { mpvTransport.snapshot.videoOutputReady }.first { it }
                        if (generation == loadGeneration) trace.mark("mpv-video-output-ready")
                    }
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
                            trace.mark("TTFF")
                        }
                    }

                    override fun onTracksChanged(currentTracks: Tracks) {
                        if (media3Player === engine) {
                            media3Transport.updateTracks(currentTracks)
                            media3Transport.applyPreferredSubtitleRole(
                                autoSelectAss = playbackPrefs.subtitleStyle.autoSelectAssSubtitles,
                            )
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
                        val mpvState = MpvEngineBridge.availabilityState.value
                        val headerSafe = !PlaybackHeaderPolicy.requiresOriginScopedClient(resolvedEpisode.headers)
                        val candidateFallback = httpStatus == null &&
                            headerSafe &&
                            MpvFallbackPolicy.shouldOfferFallbackForState(
                                currentEngine = PlayerEngineKind.Media3,
                                alreadyAttempted = fallbackAttemptedForEpisode,
                                errorCode = failure.errorCode,
                                uri = resolvedEpisode.uri,
                                availabilityState = mpvState,
                            )
                        if (candidateFallback &&
                            (mpvState == MpvAvailabilityState.Unknown || mpvState == MpvAvailabilityState.Probing)
                        ) {
                            scope.launch(Dispatchers.Main) {
                                val available = MpvEngineBridge.awaitAvailability()
                                mpvAvailable = available
                                if (media3Player !== engine) return@launch
                                if (available && request.enginePreference == PlayerEnginePreference.Auto) {
                                    switchEngine(PlayerEngineKind.LibMpv, true)
                                } else {
                                    val errorMessage = PlaybackErrorPolicy.classifyErrorMessage(
                                        errorCode = failure.errorCode,
                                        httpStatus = httpStatus,
                                        fallbackAvailable = available,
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
                                        fallbackAvailable = available,
                                        fallbackEligible = available,
                                        diagnosticReport = report,
                                    )
                                }
                            }
                            return
                        }
                        val fallbackEligible = mpvAvailable && candidateFallback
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
                val autoSelectAss = playbackPrefs.subtitleStyle.autoSelectAssSubtitles
                val subtitleStarted = android.os.SystemClock.elapsedRealtime()
                val batch = SubtitleProbes.resolve(
                    subtitles, resolvedEpisode, preferText, textDisabled, autoSelectAss = autoSelectAss,
                )
                trace.span("media3-subtitle-prepare", subtitleStarted)
                trace.increment("subtitle-probe-requests", batch.requests)
                trace.increment("subtitle-probe-cache-hits", batch.cacheHits)
                val resolvedSubs = subtitles.zip(batch.formats).filter { (_, resolution) ->
                    resolution.mimeType != null
                }
                val recognizedFormats = resolvedSubs.mapNotNull { (_, resolution) ->
                    resolution.mimeType?.let { "${SubtitlePolicy.formatLabel(it)}(${resolution.source})" }
                }.toSet()
                diagnosticBuffer.record(
                    PlaybackDiagnosticEvent(
                        timestampMs = System.currentTimeMillis(),
                        stage = "subtitle-prepare",
                        resourceType = "subtitle",
                        detail = "durationMs=${android.os.SystemClock.elapsedRealtime() - subtitleStarted} " +
                            "probeRequests=${batch.requests} cacheHits=${batch.cacheHits}",
                    ),
                )
                val supportedTracks = resolvedSubs.map { it.first }
                val preferredSubIdx = SubtitlePolicy.selectPreferredIndex(
                    tracks = supportedTracks,
                    preferredLanguage = preferText,
                    textDisabled = textDisabled,
                    autoSelectAss = autoSelectAss,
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
                trace.mark("media3-engine-prepare")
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
            startupTrace?.let { appendLine(it.format()) }
            appendLine(StartupLatency.summary())
            appendLine(StartupLatency.recentTraces())
            val nativeTrace = StillExtensionController.startupDiagnostics()
            if (nativeTrace.isNotBlank()) appendLine(nativeTrace)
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
}
