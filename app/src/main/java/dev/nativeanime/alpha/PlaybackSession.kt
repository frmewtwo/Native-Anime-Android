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
import uniffi.native_anime_core.PlaybackCandidate
import uniffi.native_anime_core.PlaybackFailure
import uniffi.native_anime_core.PlaybackMpvCapability
import uniffi.native_anime_core.PlaybackRecovery
import uniffi.native_anime_core.claimPlaybackFailure
import uniffi.native_anime_core.claimPlaybackRediscovery
import uniffi.native_anime_core.claimPlaybackSourceRefresh
import uniffi.native_anime_core.planPlaybackRecovery
import uniffi.native_anime_core.recordPlaybackMpvSwitch
import uniffi.native_anime_core.resetPlaybackRecovery
import uniffi.native_anime_core.selectPlaybackCandidate
import uniffi.native_anime_core.PlaybackEpisodeIdentity
import uniffi.native_anime_core.PlaybackLoad
import uniffi.native_anime_core.PlaybackLoadEvent
import uniffi.native_anime_core.beginPlaybackLoad
import uniffi.native_anime_core.completePlaybackLoad
import uniffi.native_anime_core.createPlaybackSession
import uniffi.native_anime_core.nextConsecutivePlaybackEpisode
import uniffi.native_anime_core.releasePlaybackSession
import uniffi.native_anime_core.reportPlaybackLoadEvent
import uniffi.native_anime_core.retirePlaybackLoad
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
        lateinit var result: Deferred<List<ExtensionSourceOption>>
    }
    private var prefetch: Prefetch? = null
    private var recentResolutionMs = 4_000L
    private var startupTrace: StartupLatency.Trace? = null
    var prefetchedEpisodeKey by mutableStateOf<String?>(null)
        private set
    @Volatile private var subtitleDelayUs = 0L
    private val nativeStart = checkNotNull(createPlaybackSession(
        request.episodes.map { PlaybackEpisodeIdentity(it.key, it.number) },
        request.initialIndex.coerceAtLeast(0).toUInt(),
        restored?.getString("episode"),
    ))
    private var loadGeneration = nativeStart.load
    private var closed = false
    private var playbackPrefs = StillPlaybackPreferences()
    private var configured = false
    private var isInForeground by mutableStateOf(false)
    private var cachedEpisode: PlayableEpisode? = null
    private var forceSourceRefresh = false
    private var manualEngine = restored?.getBoolean("manualEngine") ?: false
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
    var index by mutableIntStateOf(nativeStart.episodeIndex.toInt())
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
    var latestCueGroup by mutableStateOf(CueGroup.EMPTY_TIME_ZERO)
        private set
    var subtitleOverlayDiagnostics: (() -> String)? = null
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
        scope.launch {
            snapshotFlow {
                val active = activeTransport
                val snap = active.snapshot
                val ep = request.episodes.getOrNull(index)
                if (ep == null) null else {
                    uniffi.native_anime_core.DiscordPlaybackInput(
                        animeTitle = request.animeTitle,
                        episodeNumber = ep.number.takeIf { it > 0 }?.toUInt(),
                        episodeTitle = ep.title,
                        artworkUrl = ep.thumbnailUrl?.takeIf { it.isNotBlank() }
                            ?: DiscordPresenceHost.resolvedCoverFor(request.animeId),
                        phase = mapPlaybackPhaseForDiscord(snap),
                        playIntent = playIntent,
                        positionMs = active.positionMs.longValue.coerceAtLeast(0L),
                        durationMs = snap.durationMs.coerceAtLeast(ep.durationMs ?: 0L).coerceAtLeast(0L),
                        speed = speed,
                        pid = android.os.Process.myPid().toUInt(),
                    )
                }
            }.collect { input ->
                if (!closed) {
                    DiscordPresenceHost.updatePlayback(input)
                }
            }
        }
        media3Transport.onSpeedChanged = {
            speed = it
            persist()
        }
        media3Transport.onTrackPreferencesChanged = ::setTrackPreferences
        media3Transport.onQualityPreferenceChanged = { quality ->
            val normalized = uniffi.native_anime_core.normalizePlaybackQuality(quality)
            val current = playbackPrefs
            if (current.qualityPreference != normalized) {
                playbackPrefs = current.copy(qualityPreference = normalized)
                StillPreferencesStore.get(context).setQualityPreference(normalized)
            }
        }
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
        val shouldPrefetch = uniffi.native_anime_core.shouldPrefetchNextEpisode(
            positionMs = position,
            durationMs = duration,
            speed = speed,
            recentResolutionMs = recentResolutionMs.coerceAtLeast(0L).toULong(),
            hasExpiry = cachedEpisode?.expiresAtMs != null,
        )
        if (!shouldPrefetch) {
            if (prefetch?.result?.isActive == true) clearPrefetch()
            return
        }
        val remaining = ((duration - position).coerceAtLeast(0) / speed.coerceAtLeast(0.25f)).toLong()
        val nextIndex = nextConsecutivePlaybackEpisode(loadGeneration)?.toInt() ?: return
        val next = request.episodes[nextIndex]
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
            if (!withContext(Dispatchers.IO) { allowsSpeculativeProviderNetwork(context) }) return@async emptyList()
            val result = ProviderCatalog.discoverEpisodeSources(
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
            if (prefetch === pending && result.any {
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
            // ForwardingRenderer applies subtitleDelayUs live without stalling playback or dropping overrides.
            renderSubtitleCues?.invoke(latestCueGroup.cues)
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
        val initialLoad = loadGeneration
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
            val ready = MpvEngineBridge.awaitAvailability()
            if (loadGeneration != initialLoad || closed) return@launch
            mpvAvailable = ready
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
        if (closed || nextIndex !in request.episodes.indices || nextIndex == index) return
        saveProgress()
        val next = request.episodes[nextIndex]
        val preferred = next.requiredExtensionEpisodeId?.let { next.extensionProviderId }
            ?: providerPreference ?: next.extensionProviderId
        val adoptPrefetch = prefetch?.key == prefetchKey(next, preferred)
        if (!retire(nextIndex = nextIndex, keepPrefetch = adoptPrefetch)) return
        index = nextIndex
        requestedPosition = null
        cachedEpisode = null
        availableSources = emptyList()
        selectedSourceId = null
        sourceOutcomes = emptyMap()
        explicitProviderId = null
        forceSourceRefresh = false
        userPlayIntent = true
        open()
        persist()
    }

    fun selectSource(chosen: ExtensionSourceOption, automatic: Boolean = false) {
        if (PlaybackHeaderPolicy.isSourceExpired(chosen.expiresAtMs)) {
            providerPreference = chosen.providerId
            if (automatic) {
                if (claimPlaybackRediscovery(loadGeneration)) rediscoverSources()
                else showFeedback("Source expired. Retry playback.")
            } else {
                retryResolution()
            }
            return
        }
        if (chosen.id == selectedSourceId) return
        prepareTransition()
        if (!automatic) {
            resetPlaybackRecovery(loadGeneration, resetEngine = false)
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
        resetPlaybackRecovery(loadGeneration, resetEngine = true)
        rediscoverSources()
    }

    private fun rediscoverSources() {
        prepareTransition()
        cachedEpisode = null
        availableSources = emptyList()
        selectedSourceId = null
        sourceOutcomes = emptyMap()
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
            val load = loadGeneration
            scope.launch {
                val ready = MpvEngineBridge.awaitAvailability()
                if (loadGeneration != load || closed) return@launch
                mpvAvailable = ready
                if (ready) switchEngine(PlayerEngineKind.LibMpv, isAutoFallback)
                else showFeedback("Native libmpv is unavailable")
            }
            return
        }
        if (isAutoFallback) recordPlaybackMpvSwitch(loadGeneration) else manualEngine = true
        prepareTransition()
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
            putBoolean("manualEngine", manualEngine)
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
        if (closed) return
        saveProgress()
        closed = true
        retire()
        releasePlaybackSession(loadGeneration)
        mpvTransport.destroy()
        scope.cancel()
        StillExtensionController.setActivePlaybackIfInitialized(false)
        DiscordPresenceHost.clearPlayback()
    }

    private fun retire(nextIndex: Int? = null, keepPrefetch: Boolean = false): Boolean {
        loadGeneration = retirePlaybackLoad(loadGeneration, nextIndex?.toUInt()) ?: return false
        openJob?.cancel()
        openJob = null
        discoveryJob?.cancel()
        discoveryJob = null
        if (!keepPrefetch) clearPrefetch()
        prefetchedEpisodeKey = null
        findingSources = false
        latestCueGroup = CueGroup.EMPTY_TIME_ZERO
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
            if (!closed) mpvTransport = newMpvTransport()
        }
        return true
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
    }

    private fun onEpisodeCompleted(load: PlaybackLoad, episode: PlayableEpisode, duration: Long) {
        val completion = completePlaybackLoad(load, playbackPrefs.autoNext) ?: return
        database.markCompletedAsync(
            episode.key,
            durationMs = duration,
            animeId = episode.animeId,
            title = episode.title,
        )
        completion.nextEpisodeIndex?.let { next ->
            // Allow the engine's callback to return before releasing its player.
            scope.launch(Dispatchers.Main) {
                if (loadGeneration == load) selectEpisode(next.toInt())
            }
        }
    }

    private suspend fun resolveProgressively(episode: PlayableEpisode, generation: PlaybackLoad): PlayableEpisode {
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
            val chosen = selectCandidate(generation, usable, requiredProvider, preferred, skewMs = 2_000uL)
                ?: return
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
                        accept(fresh(pending.result.await()))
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
                val resolved = ProviderCatalog.discoverEpisodeSources(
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
                accept(resolved)
                if (!first.isCompleted) {
                    val outcome = requiredProvider?.let { sourceOutcomes[it] }
                    if (outcome != null) {
                        diagnosticBuffer.record(
                            PlaybackDiagnosticEvent(
                                timestampMs = System.currentTimeMillis(),
                                stage = "required-provider-no-source",
                                resourceType = "provider",
                                detail = "provider=${outcome.providerId} errorKind=${outcome.errorKind ?: "none"} " +
                                    "message=${PlaybackDiagnosticBuffer.redactText(outcome.errorMessage.orEmpty()).take(180)}",
                            ),
                        )
                    }
                    val (errKind, errMsg) = when (outcome?.errorKind) {
                        "RateLimited", "NetworkTimeout" -> PlayerErrorKind.Network to
                            "Could not reach ${outcome.providerName}. Try again shortly."
                        "PermissionViolation", "Untrusted" -> PlayerErrorKind.Unauthorized to
                            "${outcome.providerName} rejected access."
                        "ExpiredStream" -> PlayerErrorKind.Expired to
                            "The source from ${outcome.providerName} expired. Retry to refresh."
                        "UnsupportedMedia" -> PlayerErrorKind.UnsupportedFormat to
                            "${outcome.providerName} returned an unsupported format."
                        "ProviderUnavailable", "Timeout", "Internal" -> PlayerErrorKind.ProviderUnavailable to
                            "${outcome.providerName} is temporarily unavailable."
                        else -> PlayerErrorKind.NoSource to
                            "The selected provider has no compatible source for this episode."
                    }
                    first.completeExceptionally(ExtensionPlaybackException(errMsg, errKind))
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
            recentResolutionMs = uniffi.native_anime_core.updateResolutionEwmaMs(
                previousMs = recentResolutionMs.coerceAtLeast(0L).toULong(),
                elapsedMs = elapsed.coerceAtLeast(0L).toULong(),
            ).toLong()
        }
    }

    private fun selectCandidate(
        load: PlaybackLoad,
        sources: List<ExtensionSourceOption>,
        requiredProvider: String?,
        preferredProvider: String?,
        skewMs: ULong = 0uL,
    ): ExtensionSourceOption? {
        val index = selectPlaybackCandidate(
            load,
            sources.map(ExtensionSourceOption::toPlaybackCandidate),
            requiredProvider,
            preferredProvider,
            System.currentTimeMillis().coerceAtLeast(0L).toULong(),
            skewMs,
        )
        return index?.let { sources[it.toInt()] }
    }

    private fun tracePlayback(stage: String) {
        if (context.packageName.endsWith(".smoke")) {
            Log.i("StillPlayback", "$stage elapsedMs=${android.os.SystemClock.elapsedRealtime()}")
        }
    }

    private fun open() {
        val episode = currentEpisode
        if (closed) return
        val generation = beginPlaybackLoad(loadGeneration) ?: return
        loadGeneration = generation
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
                    val alternative = selectCandidate(generation, availableSources, required, providerPreference)
                    if (alternative != null) {
                        selectedSourceId = alternative.id
                        providerPreference = alternative.providerId
                        usableCached = ProviderCatalog.applySourceOption(episode, alternative, availableSources)
                    } else if (usableCached.canRefresh &&
                        expiredOption != null &&
                        claimPlaybackSourceRefresh(generation, expiredOption.id)
                    ) {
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
                                reportPlaybackLoadEvent(generation, PlaybackLoadEvent.FAILED)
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
                        reportPlaybackLoadEvent(generation, PlaybackLoadEvent.FAILED)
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
                    if (!reportPlaybackLoadEvent(generation, PlaybackLoadEvent.PREPARING)) return@launch
                    mpvTransport.onFileLoaded = {
                        reportPlaybackLoadEvent(generation, PlaybackLoadEvent.READY)
                    }
                    mpvTransport.onEpisodeCompleted = { duration ->
                        onEpisodeCompleted(generation, episode, duration)
                    }
                    launch {
                        snapshotFlow {
                            with(mpvTransport.snapshot) { Triple(state, isPlaying, errorKind) }
                        }.collect { (state, playing, error) ->
                            when {
                                error != PlayerErrorKind.None -> PlaybackLoadEvent.FAILED
                                state == PlayerPlaybackState.Buffering -> PlaybackLoadEvent.BUFFERING
                                state == PlayerPlaybackState.Ready && playing -> PlaybackLoadEvent.PLAYING
                                state == PlayerPlaybackState.Ready -> PlaybackLoadEvent.PAUSED
                                else -> null
                            }?.let { reportPlaybackLoadEvent(generation, it) }
                        }
                    }
                    trace.mark("mpv-engine-prepare")
                    if (!mpvTransport.prepareEngine(context, mpvDir, playbackPrefs.subtitleStyle)) {
                        reportPlaybackLoadEvent(generation, PlaybackLoadEvent.FAILED)
                        return@launch
                    }
                    if (generation != loadGeneration) return@launch
                    mpvTransport.loadMedia(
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
                        val result = snapshotFlow { mpvTransport.snapshot }
                            .first { it.videoOutputReady || it.errorKind != PlayerErrorKind.None }
                        if (generation == loadGeneration && result.videoOutputReady) {
                            trace.mark("mpv-video-output-ready")
                        }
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
                                super.render((positionUs - subtitleDelayUs).coerceAtLeast(0L), elapsedRealtimeUs)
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
                        if (media3Player !== engine || loadGeneration != generation) return
                        latestCueGroup = cueGroup
                        renderSubtitleCues?.invoke(cueGroup.cues)
                        val count = cueGroup.cues.size
                        if (count > 0) {
                            val firstCue = !media3Transport.snapshot.captionReceived
                            media3Transport.updateCaptionReceived()
                            if (firstCue || count != lastLoggedCueCount) {
                                lastLoggedCueCount = count
                                val bounds = subtitleOverlayDiagnostics?.invoke() ?: "attached=false"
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
                        when (playbackState) {
                            Player.STATE_BUFFERING -> reportPlaybackLoadEvent(generation, PlaybackLoadEvent.BUFFERING)
                            Player.STATE_READY -> reportPlaybackLoadEvent(generation, PlaybackLoadEvent.READY)
                            Player.STATE_ENDED -> onEpisodeCompleted(generation, episode, engine.duration.coerceAtLeast(0L))
                        }
                    }

                    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                        if (media3Player === engine) media3Transport.updatePlayRequest(playWhenReady)
                    }

                    override fun onIsPlayingChanged(isPlaying: Boolean) {
                        if (media3Player !== engine) return
                        media3Transport.updatePlaying(isPlaying)
                        if (engine.playbackState == Player.STATE_READY) {
                            val event = if (isPlaying) PlaybackLoadEvent.PLAYING else PlaybackLoadEvent.PAUSED
                            reportPlaybackLoadEvent(generation, event)
                        }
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
                        if (media3Player !== engine || !claimPlaybackFailure(generation)) return
                        val httpStatus = PlaybackErrorPolicy.httpStatus(failure)
                        val causeTypes = generateSequence(failure as Throwable) { it.cause }
                            .take(8).joinToString("/") { it.javaClass.simpleName }
                        Log.w("StillPlayback", "Media3 ${failure.errorCodeName} status=${httpStatus ?: -1} causes=$causeTypes")
                        val kind = PlaybackErrorPolicy.classifyErrorKind(failure.errorCode, httpStatus)
                        val currentId = selectedSourceId
                            ?: availableSources.firstOrNull { it.url == resolvedEpisode.uri.toString() }?.id
                        val currentOption = availableSources.firstOrNull { it.id == currentId }
                        val candidates = availableSources
                        val input = PlaybackFailure(
                            sourceId = currentId,
                            httpStatus = httpStatus?.toUShort(),
                            extensionSource = resolvedEpisode.extensionProviderId != null,
                            canRefresh = resolvedEpisode.canRefresh && currentOption != null,
                            sourceExpired = PlaybackHeaderPolicy.isSourceExpired(resolvedEpisode.expiresAtMs),
                            protectedMedia = kind == PlayerErrorKind.ProtectedMedia || kind == PlayerErrorKind.Unauthorized,
                            mpvCompatibleError = MpvFallbackPolicy.isDecoderOrFormatError(failure.errorCode),
                            mpvEligibleTarget = MpvEngineBridge.isUriEligible(resolvedEpisode.uri) &&
                                !PlaybackHeaderPolicy.requiresOriginScopedClient(resolvedEpisode.headers),
                            mpvCapability = MpvEngineBridge.availabilityState.value.toRustCapability(),
                            automaticEngine = !manualEngine && request.enginePreference == PlayerEnginePreference.Auto,
                            requiredProvider = episode.requiredExtensionEpisodeId?.let { episode.extensionProviderId }
                                ?: explicitProviderId,
                        )
                        val domainCandidates = candidates.map(ExtensionSourceOption::toPlaybackCandidate)
                        scope.launch(Dispatchers.Main) {
                            if (media3Player !== engine || loadGeneration != generation) return@launch
                            val now = System.currentTimeMillis().coerceAtLeast(0L).toULong()
                            var action = planPlaybackRecovery(generation, input, domainCandidates, now)
                            if (action == PlaybackRecovery.ProbeMpv) {
                                mpvAvailable = MpvEngineBridge.awaitAvailability()
                                if (media3Player !== engine || loadGeneration != generation) return@launch
                                action = planPlaybackRecovery(
                                    generation,
                                    input.copy(mpvCapability = MpvEngineBridge.availabilityState.value.toRustCapability()),
                                    domainCandidates,
                                    System.currentTimeMillis().coerceAtLeast(0L).toULong(),
                                )
                            }
                            when (action) {
                                PlaybackRecovery.RefreshSource -> {
                                    val fresh = currentOption?.let {
                                        StillExtensionController.refreshSource(context, it).getOrNull()
                                    }
                                    if (media3Player !== engine || loadGeneration != generation) return@launch
                                    if (fresh != null) {
                                        prepareTransition()
                                        selectedSourceId = fresh.id
                                        availableSources = (availableSources.filterNot { it.id == currentId } + fresh)
                                            .distinctBy(ExtensionSourceOption::id)
                                        cachedEpisode = ProviderCatalog.applySourceOption(episode, fresh, availableSources)
                                        open()
                                        return@launch
                                    }
                                    if (claimPlaybackRediscovery(generation)) {
                                        rediscoverSources()
                                        return@launch
                                    }
                                }
                                PlaybackRecovery.RediscoverSources -> {
                                    rediscoverSources()
                                    return@launch
                                }
                                is PlaybackRecovery.SwitchSource -> {
                                    selectSource(candidates[action.index.toInt()], automatic = true)
                                    return@launch
                                }
                                PlaybackRecovery.SwitchToMpv -> {
                                    mpvAvailable = true
                                    switchEngine(PlayerEngineKind.LibMpv, true)
                                    return@launch
                                }
                                PlaybackRecovery.Ignore -> return@launch
                                else -> Unit
                            }
                            val fallbackEligible = action == PlaybackRecovery.OfferMpv
                            if (fallbackEligible) mpvAvailable = true
                            val errorMessage = PlaybackErrorPolicy.classifyErrorMessage(
                                errorCode = failure.errorCode,
                                httpStatus = httpStatus,
                                fallbackAvailable = fallbackEligible,
                            )
                            val report = diagnosticBuffer.formatReport(
                                engine = activeEngineKind,
                                errorKind = kind,
                                errorCodeName = failure.errorCodeName,
                                httpStatus = httpStatus,
                                message = errorMessage,
                                providerId = resolvedEpisode.extensionProviderId,
                                sourceExpiresAtMs = resolvedEpisode.expiresAtMs,
                                canRefresh = resolvedEpisode.canRefresh,
                            )
                            reportPlaybackLoadEvent(generation, PlaybackLoadEvent.FAILED)
                            media3Transport.updateError(
                                message = errorMessage,
                                errorKind = kind,
                                fallbackAvailable = fallbackEligible,
                                fallbackEligible = fallbackEligible,
                                diagnosticReport = report,
                            )
                        }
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
                val pairedSubs = subtitles.zip(batch.formats)
                pairedSubs.forEach { (track, resolution) ->
                    if (resolution.mimeType == null) {
                        diagnosticBuffer.record(
                            PlaybackDiagnosticEvent(
                                timestampMs = System.currentTimeMillis(),
                                stage = "subtitle-dropped",
                                resourceType = "subtitle",
                                redactedUrl = PlaybackDiagnosticBuffer.redactUrl(track.uri.toString()),
                                detail = "source=${resolution.source} lang=${track.language} label=${track.label}",
                            ),
                        )
                    }
                }
                val resolvedSubs = pairedSubs.filter { (_, resolution) ->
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
                if (!reportPlaybackLoadEvent(generation, PlaybackLoadEvent.PREPARING)) return@launch
                engine.setMediaItem(item.build(), resumePositionMs)
                engine.playWhenReady = isInForeground && userPlayIntent
                tracePlayback("PrepareMedia3")
                trace.mark("media3-engine-prepare")
                engine.prepare()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (generation != loadGeneration) return@launch
                reportPlaybackLoadEvent(generation, PlaybackLoadEvent.FAILED)
                Log.w("StillPlayback", "Preparation failed (${error.javaClass.simpleName})")
                val message = "Could not prepare this video."
                if (activeEngineKind == PlayerEngineKind.LibMpv) mpvTransport.showSourceError(message, PlayerErrorKind.Unknown)
                else media3Transport.updateError(message, PlayerErrorKind.Unknown)
            }
        }
    }

    fun buildDiagnosticsReport(): String {
        val snap = activeTransport.snapshot
        val subViewInfo = subtitleOverlayDiagnostics?.invoke() ?: "attached=false"
        val stockSubView = videoView?.subtitleView
        val stockSubInfo = stockSubView?.let {
            "visible=${it.visibility == android.view.View.VISIBLE} size=${it.width}x${it.height}"
        } ?: "attached=false"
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
            appendLine("textDisabled=$textDisabled cueReceived=${snap.captionReceived} overlayView=($subViewInfo) stockPlayerSubtitleView=($stockSubInfo)")
            snap.subtitleEngineState?.let { st ->
                appendLine(
                    "subtitleEngine=${st.engine.label} override=${st.overrideMode} font=${st.fontFamily} " +
                        "scale=${st.fontScale} color=${st.colorHex} outline=${st.outlineSize} shadow=${st.shadowOffset} " +
                        "borderStyle=${st.borderStyle} backColor=${st.backColorHex} subPos=${st.subPos} delayMs=${st.delayMs} " +
                        "verified=${st.verified} rejected=${st.rejectedProperties.joinToString(",")}",
                )
            }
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


private fun ExtensionSourceOption.toPlaybackCandidate() = PlaybackCandidate(id, providerId, expiresAtMs)

private fun MpvAvailabilityState.toRustCapability() = when (this) {
    MpvAvailabilityState.Unknown -> PlaybackMpvCapability.UNKNOWN
    MpvAvailabilityState.Probing -> PlaybackMpvCapability.PROBING
    MpvAvailabilityState.Available -> PlaybackMpvCapability.AVAILABLE
    MpvAvailabilityState.Unavailable -> PlaybackMpvCapability.UNAVAILABLE
}
