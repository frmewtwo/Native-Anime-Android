package dev.nativeanime.alpha

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import uniffi.native_anime_core.Details
import uniffi.native_anime_core.EpisodeLookupHint
import uniffi.native_anime_core.ExtensionEpisode
import uniffi.native_anime_core.ExtensionException
import uniffi.native_anime_core.ProviderDiscoveryOutcome
import uniffi.native_anime_core.TaskPriority

internal class ExtensionPlaybackException(
    override val message: String,
    val errorKind: PlayerErrorKind,
    val availableSources: List<ExtensionSourceOption> = emptyList(),
) : Exception(message)

internal object ProviderCatalog {
    // Strictly above Rust's coordinated 12s EPISODE_LOOKUP_BUDGET so Rust enforces the
    // end-to-end deadline with exact stage diagnostics while Kotlin guards against hung FFI.
    internal const val EPISODE_LOOKUP_TIMEOUT_MS = 13_500L
    private const val EPISODE_CACHE_MAX_AGE_MS = 7 * 24 * 60 * 60 * 1_000L
    internal const val NO_EXTENSIONS_ENABLED_MESSAGE =
        "No playback extensions are enabled. Add and trust an extension in Settings → Extensions."

    /**
     * Primary extension-backed episode & provider discovery interface.
     */
    internal interface ExtensionGateway {
        suspend fun listEnabledProviders(): List<Pair<String, String>>
        suspend fun loadEpisodes(providerId: String, anime: Details): Result<List<ExtensionEpisode>>
        fun catalogReference(providerId: String): ULong? = null
        fun cancelProvider(providerId: String) {}
    }

    internal fun episodeRequestKey(baseKey: String, providerId: String): String =
        "$baseKey|$providerId"

    internal fun initFailureAvailability(
        detail: String,
        isMovieOrSingle: Boolean,
    ): ProviderAnimeAvailability = ProviderAnimeAvailability(
        status = PlaybackAvailabilityStatus.RetryableError,
        statusMessage = detail.ifBlank { "Extension runtime failed to initialize." },
        isMovieOrSingle = isMovieOrSingle,
        hasEnabledExtensions = true,
        errorTitle = "Extension runtime failed to start",
        errorKind = "InitFailed",
        canRetry = true,
        openExtensionsSettings = true,
    )

    private class UniFfiExtensionGateway(
        private val context: Context,
        private val refresh: Boolean,
        private val traceId: ULong,
        private val work: AvailabilityRequest,
    ) : ExtensionGateway {
        private val catalogReferences = java.util.concurrent.ConcurrentHashMap<String, ULong>()
        override fun catalogReference(providerId: String) = catalogReferences[providerId]

        override fun cancelProvider(providerId: String) {
            work.requestKey?.let { base ->
                StillExtensionController.cancelDiscovery(episodeRequestKey(base, providerId))
            }
        }

        override suspend fun listEnabledProviders(): List<Pair<String, String>> =
            StillExtensionController.getEnabledExtensionSummaries(context)

        override suspend fun loadEpisodes(
            providerId: String,
            anime: Details,
        ): Result<List<ExtensionEpisode>> = StillExtensionController.loadEpisodesForProvider(
            context = context,
            providerId = providerId,
            anilistId = anime.id,
            title = anime.title.english?.trim()?.takeIf { it.isNotEmpty() }
                ?: anime.title.romaji?.trim()?.takeIf { it.isNotEmpty() }
                ?: anime.title.native?.trim()?.takeIf { it.isNotEmpty() }
                ?: "Untitled",
            titleHints = buildTitleHints(anime),
            season = inferCanonicalSeason(anime),
            format = anime.format,
            releaseYear = anime.seasonYear ?: anime.startDate.year,
            priority = if (work.foreground) TaskPriority.HIGH else TaskPriority.LOW,
            requestKey = work.requestKey?.let { episodeRequestKey(it, providerId) },
            forceRefresh = refresh,
            traceId = traceId,
        ).map { catalog ->
            catalog.reference?.let { catalogReferences[providerId] = it }
            catalog.episodes
        }
    }

    private data class AvailabilityEntry(
        val result: ProviderAnimeAvailability,
        val freshUntil: Long,
        val displayUntil: Long,
    )

    private data class AvailabilityKey(val id: UInt, val preferredProvider: String?)

    private class AvailabilityRequest(
        val refresh: Boolean,
        val speculative: Boolean,
        val requestKey: String?,
    ) {
        @Volatile var foreground = !speculative
        @Volatile var remainingProviders: List<Pair<String, String>> = emptyList()
        @Volatile var expansionLaunched = false
        val expansion = CompletableDeferred<List<Pair<String, String>>>()
        val result = CompletableDeferred<ProviderAnimeAvailability>()
        lateinit var job: Job
        var observers = 0

        fun expandToFullRoster() {
            foreground = true
            if (speculative && !expansion.isCompleted) {
                expansion.complete(remainingProviders)
            }
        }
    }

    private data class EpisodeWrite(
        val context: Context,
        val key: String,
        val result: ProviderAnimeAvailability?,
        val generation: Long,
    )

    private val availabilityLock = Any()
    private val availabilityScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val availabilityCache = LinkedHashMap<AvailabilityKey, AvailabilityEntry>(48, 0.75f, true)
    private val availabilityRequests = mutableMapOf<AvailabilityKey, AvailabilityRequest>()
    private var availabilityGeneration = 0L
    private val episodeWrites = Channel<EpisodeWrite>(48, BufferOverflow.DROP_OLDEST)
    private val episodeWriter by lazy {
        availabilityScope.launch {
            for (write in episodeWrites) {
                runCatching {
                    StillDatabase.get(write.context).writeEpisodeCatalog(
                        write.key, System.currentTimeMillis(), write.result?.let(::encodeEpisodeCatalog),
                    ) {
                        synchronized(availabilityLock) { write.generation == availabilityGeneration }
                    }
                }
            }
        }
    }

    fun cachedAvailability(animeId: UInt): ProviderAnimeAvailability? = synchronized(availabilityLock) {
        availabilityCache[AvailabilityKey(animeId, null)]?.takeIf {
            it.displayUntil > SystemClock.elapsedRealtime()
        }?.result
    }

    fun currentAvailabilityGeneration(): Long = synchronized(availabilityLock) { availabilityGeneration }

    fun invalidateAvailability() = synchronized(availabilityLock) {
        availabilityGeneration++
        availabilityCache.clear()
        availabilityRequests.values.forEach {
            it.requestKey?.let(StillExtensionController::cancelDiscovery)
            it.job.cancel()
            it.result.cancel()
        }
        availabilityRequests.clear()
    }

    internal fun preserveStaleEpisodes(
        current: ProviderAnimeAvailability,
        refreshed: ProviderAnimeAvailability,
    ): ProviderAnimeAvailability =
        if (refreshed.status == PlaybackAvailabilityStatus.RetryableError && current.episodes.isNotEmpty()) current
        else refreshed

    private fun persistentAvailabilityKey(
        animeId: UInt,
        preferredProviderId: String?,
        providerSnapshotKey: String,
    ): String = JSONArray().put(animeId.toLong()).put(preferredProviderId.orEmpty())
        .put(providerSnapshotKey).toString()

    suspend fun cachedEpisodeCatalog(
        context: Context,
        animeId: UInt,
        foreground: Boolean = true,
        allowStale: Boolean = false,
    ): ProviderAnimeAvailability? =
        withContext(Dispatchers.IO) {
            val generation = currentAvailabilityGeneration()
            val snapshot = StillExtensionController.getEpisodeProviderSnapshot(context, foreground)
            if (snapshot.initError != null || snapshot.providers.isEmpty()) return@withContext null
            val key = persistentAvailabilityKey(animeId, null, snapshot.cacheKey)
            val earliest = if (allowStale) 0L else System.currentTimeMillis() - EPISODE_CACHE_MAX_AGE_MS
            runCatching {
                StillDatabase.get(context).readEpisodeCatalog(key, earliest)
                    ?.let { decodeEpisodeCatalog(it, snapshot.providers) }
            }.getOrNull()?.takeIf { generation == currentAvailabilityGeneration() }
        }

    internal fun encodeEpisodeCatalog(result: ProviderAnimeAvailability): String = JSONObject()
        .put("provider", result.activeProviderId)
        .put("single", result.isMovieOrSingle)
        .put("episodes", JSONArray(result.episodes.map {
            JSONObject().put("key", it.key).put("id", it.extensionEpisodeId).put("number", it.number)
                .put("title", it.title).put("thumbnail", it.thumbnailUrl).put("duration", it.durationMs)
                .put("release", it.releaseLabel).put("sub", it.hasSub).put("dub", it.hasDub)
        })).toString()

    internal fun decodeEpisodeCatalog(
        payload: String,
        providers: List<Pair<String, String>>,
    ): ProviderAnimeAvailability? {
        val item = JSONObject(payload)
        val providerId = item.optString("provider").takeIf(String::isNotBlank) ?: return null
        val providerName = providers.firstOrNull { it.first == providerId }?.second ?: return null
        val array = item.optJSONArray("episodes")?.takeIf { it.length() > 0 } ?: return null
        val episodes = List(array.length()) { index ->
            val row = array.optJSONObject(index) ?: return null
            val episodeId = row.optString("id").takeIf(String::isNotBlank) ?: return null
            ProviderEpisodeItem(
                key = row.getString("key"),
                number = row.getInt("number"),
                title = row.getString("title"),
                thumbnailUrl = row.optString("thumbnail").takeIf(String::isNotBlank),
                durationMs = row.optLong("duration").takeIf { it > 0L },
                releaseLabel = row.optString("release").takeIf(String::isNotBlank),
                hasSub = row.optBoolean("sub"),
                hasDub = row.optBoolean("dub"),
                isPlayableNatively = true,
                extensionProviderId = providerId,
                extensionProviderName = providerName,
                extensionEpisodeId = episodeId,
            )
        }
        return ProviderAnimeAvailability(
            PlaybackAvailabilityStatus.Available, "${episodes.size} episode(s) ready via $providerName",
            episodes = episodes, isMovieOrSingle = item.getBoolean("single"),
            activeProviderId = providerId, activeProviderName = providerName,
            hasEnabledExtensions = true, availableProviders = providers.map { it.second },
        )
    }

    suspend fun loadAnimeAvailability(
        context: Context,
        anime: Details,
        preferredProviderId: String? = null,
        refresh: Boolean = false,
        traceId: ULong = 0uL,
        speculative: Boolean = false,
    ): ProviderAnimeAvailability {
        val key = AvailabilityKey(anime.id, preferredProviderId)
        val trace = StartupLatency.traceById(traceId.toLong())
        val lookupStarted = SystemClock.elapsedRealtime()
        val request = synchronized(availabilityLock) {
            val cached = availabilityCache[key]
            if (!refresh && cached != null && cached.freshUntil > SystemClock.elapsedRealtime()) {
                return cached.result
            }

            val generation = availabilityGeneration
            val existing = availabilityRequests[key]
            val current = if (existing != null && (!refresh || existing.refresh)) existing else {
                val baseKey = if (speculative) {
                    "episode-prefetch:$traceId:${anime.id}"
                } else {
                    "episode:$traceId:${anime.id}"
                }
                val work = AvailabilityRequest(refresh, speculative, baseKey)
                if (!speculative) work.expansion.complete(emptyList())
                if (refresh) availabilityCache.remove(key)
                work.job = availabilityScope.launch(start = CoroutineStart.LAZY) {
                    try {
                        val app = context.applicationContext
                        val gateway = UniFfiExtensionGateway(app, refresh, traceId, work)
                        val snapStarted = SystemClock.elapsedRealtime()
                        val snapshot = StillExtensionController.getEpisodeProviderSnapshot(app, work.foreground)
                        trace?.span("episode-snapshot", snapStarted)
                        if (snapshot.initError != null) {
                            val initErr = initFailureAvailability(snapshot.initError, isMovieOrSingleFormat(anime))
                            synchronized(availabilityLock) {
                                if (generation == availabilityGeneration && availabilityRequests[key] === work) {
                                    availabilityRequests.remove(key)
                                    work.result.complete(initErr)
                                } else {
                                    work.result.cancel()
                                }
                            }
                            return@launch
                        }
                        val ordered = if (!preferredProviderId.isNullOrBlank()) {
                            snapshot.providers.filter { it.first == preferredProviderId } +
                                snapshot.providers.filter { it.first != preferredProviderId }
                        } else {
                            snapshot.providers
                        }
                        val initialProviders = if (work.speculative) {
                            work.remainingProviders = ordered.drop(1)
                            if (work.foreground && !work.expansion.isCompleted) {
                                work.expansion.complete(work.remainingProviders)
                            }
                            ordered.take(1)
                        } else {
                            ordered
                        }
                        fun publish(result: ProviderAnimeAvailability) {
                            synchronized(availabilityLock) {
                                if (generation != availabilityGeneration || availabilityRequests[key] !== work) {
                                    work.result.cancel()
                                    return
                                }
                                if (work.speculative && !work.foreground && result.episodes.isEmpty()) {
                                    availabilityRequests.remove(key)
                                    work.result.complete(result)
                                    return
                                }
                                val cacheable = result.status != PlaybackAvailabilityStatus.RetryableError &&
                                    result.status != PlaybackAvailabilityStatus.Loading &&
                                    !result.isInitializing &&
                                    result.hasEnabledExtensions &&
                                    result.errorKind == null
                                if (cacheable) {
                                    val now = SystemClock.elapsedRealtime()
                                    val hasEpisodes = result.episodes.isNotEmpty()
                                    availabilityCache[key] = AvailabilityEntry(
                                        result,
                                        freshUntil = now + if (hasEpisodes) 90_000L else 15_000L,
                                        displayUntil = now + if (hasEpisodes) 300_000L else 15_000L,
                                    )
                                    while (availabilityCache.size > 48) {
                                        availabilityCache.remove(availabilityCache.keys.first())
                                    }
                                }
                                val persist = result.episodes.isNotEmpty()
                                if (work.result.complete(result) && (
                                        persist || (refresh && cacheable)
                                    )
                                ) {
                                    episodeWriter
                                    episodeWrites.trySend(EpisodeWrite(
                                        app, persistentAvailabilityKey(anime.id, preferredProviderId, snapshot.cacheKey),
                                        result.takeIf { persist }, generation,
                                    ))
                                }
                            }
                        }
                        fun publishWithRoster(result: ProviderAnimeAvailability) {
                            publish(if (work.speculative) result.copy(
                                availableProviders = snapshot.providers.map { it.second },
                            ) else result)
                        }
                        val expansionSignal = if (work.speculative && work.remainingProviders.isNotEmpty()) {
                            work.expansion
                        } else {
                            null
                        }
                        val result = loadAnimeAvailability(
                            anime = anime,
                            extensionGateway = gateway,
                            preferredProviderId = preferredProviderId,
                            providers = initialProviders,
                            onFirstEpisodes = ::publishWithRoster,
                            expansionProviders = expansionSignal,
                            allProviderNames = snapshot.providers.map { it.second },
                            onExpanded = { work.expansionLaunched = true },
                        )
                        if (!work.result.isCompleted) publishWithRoster(result)
                    } catch (error: CancellationException) {
                        work.requestKey?.let(StillExtensionController::cancelDiscovery)
                        work.result.cancel(error)
                        throw error
                    } catch (error: Exception) {
                        work.result.completeExceptionally(error)
                    } finally {
                        trace?.span("episode-lookup-total", lookupStarted)
                    }
                }
                availabilityRequests[key] = work
                if (existing != null) {
                    // Prevent a superseded lookup from publishing after the explicit refresh.
                    existing.requestKey?.let(StillExtensionController::cancelDiscovery)
                    existing.job.cancel()
                    existing.result.cancel()
                }
                work.job.start()
                work
            }
            current.observers++
            if (!speculative) {
                if (current.speculative && !current.foreground) {
                    StartupLatency.incrementCounter("speculative-episode-promoted")
                    trace?.increment("speculative-episode-promoted")
                }
                current.expandToFullRoster()
            }
            current
        }
        val result = try {
            if (!speculative && request.speculative) {
                request.requestKey?.let { key ->
                    withContext(Dispatchers.IO) { StillExtensionController.promoteDiscovery(key) }
                }
            }
            request.result.await()
        } finally {
            synchronized(availabilityLock) {
                request.observers--
                if (request.observers == 0) {
                    if (availabilityRequests[key] === request) availabilityRequests.remove(key)
                    if (!request.result.isCompleted) {
                        request.requestKey?.let(StillExtensionController::cancelDiscovery)
                        StartupLatency.incrementCounter("episode-cancelled")
                    }
                    request.job.cancel()
                    request.result.cancel()
                }
            }
        }
        // Only fall back to a fresh foreground lookup if the speculative attempt had already
        // finished empty before expansion launched the remaining eligible providers.
        return if (!speculative && request.speculative && result.episodes.isEmpty() &&
            !request.expansionLaunched
        ) {
            loadAnimeAvailability(context, anime, preferredProviderId, refresh, traceId)
        } else result
    }

    internal suspend fun loadAnimeAvailability(
        anime: Details,
        extensionGateway: ExtensionGateway,
        preferredProviderId: String? = null,
        providers: List<Pair<String, String>>? = null,
        onFirstEpisodes: (ProviderAnimeAvailability) -> Unit = {},
        expansionProviders: CompletableDeferred<List<Pair<String, String>>>? = null,
        allProviderNames: List<String>? = null,
        onExpanded: () -> Unit = {},
    ): ProviderAnimeAvailability {
        val singleFormat = isMovieOrSingleFormat(anime)
        val statusUpper = anime.status?.trim()?.uppercase().orEmpty()
        if (statusUpper == "NOT_YET_RELEASED") {
            val dateLabel = formatReleaseDate(anime)
            val msg = if (dateLabel != null) {
                "Not yet aired ($dateLabel)."
            } else {
                "This title has not aired yet."
            }
            return ProviderAnimeAvailability(
                status = PlaybackAvailabilityStatus.NotYetAired,
                statusMessage = msg,
                isMovieOrSingle = singleFormat,
            )
        }

        val enabledProviders = providers ?: extensionGateway.listEnabledProviders()
        if (enabledProviders.isEmpty()) {
            return ProviderAnimeAvailability(
                status = PlaybackAvailabilityStatus.Unavailable,
                statusMessage = NO_EXTENSIONS_ENABLED_MESSAGE,
                isMovieOrSingle = singleFormat,
                hasEnabledExtensions = false,
            )
        }

        val orderedProviders = if (!preferredProviderId.isNullOrBlank()) {
            val preferred = enabledProviders.filter { it.first == preferredProviderId }
            val rest = enabledProviders.filter { it.first != preferredProviderId }
            preferred + rest
        } else {
            enabledProviders
        }

        val providerNames = allProviderNames ?: enabledProviders.map { it.second }
        var retryableError: String? = null
        var nonRetryableError: ClassifiedExtensionError? = null
        var matchedProviderWithoutEpisodes: String? = null

        val available = coroutineScope {
            val completed = Channel<Pair<Pair<String, String>, Result<List<ExtensionEpisode>>>>(Channel.UNLIMITED)
            val launchLock = Any()
            var pendingCount = 0
            var expanded = expansionProviders == null
            val seenIds = HashSet<String>()
            val lookups = ArrayList<Job>()

            fun launchProvider(provider: Pair<String, String>) {
                if (!seenIds.add(provider.first)) return
                synchronized(launchLock) { pendingCount++ }
                lookups += async {
                    try {
                        val result = try {
                            withTimeoutOrNull(EPISODE_LOOKUP_TIMEOUT_MS) {
                                extensionGateway.loadEpisodes(provider.first, anime)
                            } ?: run {
                                extensionGateway.cancelProvider(provider.first)
                                StartupLatency.incrementCounter("episode-timeout-host")
                                Result.failure(ExtensionException.Timeout("Episode lookup timed out"))
                            }
                        } catch (cancelled: CancellationException) {
                            extensionGateway.cancelProvider(provider.first)
                            throw cancelled
                        } catch (error: Exception) {
                            Result.failure(error)
                        }
                        // Gateways may return cancellation as Result.failure.
                        (result.exceptionOrNull() as? CancellationException)?.let {
                            extensionGateway.cancelProvider(provider.first)
                            throw it
                        }
                        completed.send(provider to result)
                    } catch (cancelled: CancellationException) {
                        completed.close(cancelled)
                        throw cancelled
                    } finally {
                        val shouldClose = synchronized(launchLock) {
                            pendingCount--
                            pendingCount == 0 && (expanded || expansionProviders?.isCompleted != true)
                        }
                        if (shouldClose) completed.close()
                    }
                }
            }

            orderedProviders.forEach(::launchProvider)
            val expandWatcher = expansionProviders?.let { signal ->
                launch {
                    val extras = signal.await()
                    extras.forEach(::launchProvider)
                    onExpanded()
                    val shouldClose = synchronized(launchLock) {
                        expanded = true
                        pendingCount == 0
                    }
                    if (shouldClose) completed.close()
                }
            }

            try {
                for ((provider, result) in completed) {
                    val (providerId, providerName) = provider
                    val rawEpisodes = result.getOrNull().orEmpty()
                    if (rawEpisodes.isNotEmpty()) {
                        val mapped = mapExtensionEpisodes(anime, providerId, providerName, rawEpisodes, providerNames)
                        if (mapped.episodes.isNotEmpty()) {
                            val reference = extensionGateway.catalogReference(providerId)
                            val verified = if (reference == null) mapped else mapped.copy(
                                episodes = mapped.episodes.map { item ->
                                    item.copy(extensionCatalogReference = reference)
                                },
                            )
                            onFirstEpisodes(verified)
                            return@coroutineScope verified
                        }
                    }
                    if (result.isSuccess) {
                        matchedProviderWithoutEpisodes = providerName
                    } else {
                        val error = result.exceptionOrNull()
                        if (isRetryableExtensionError(error)) {
                            retryableError = ExtensionSourcePolicy.formatExtensionError(error ?: Exception("Network error"))
                        } else {
                            classifyNonRetryableError(providerName, error)?.let { classified ->
                                if (nonRetryableError == null) nonRetryableError = classified
                            }
                        }
                    }
                }
                null
            } finally {
                expandWatcher?.cancel()
                lookups.forEach { it.cancel() }
                completed.cancel()
            }
        }
        if (available != null) return available

        if (retryableError != null) {
            return ProviderAnimeAvailability(
                status = PlaybackAvailabilityStatus.RetryableError,
                statusMessage = retryableError,
                isMovieOrSingle = singleFormat,
                hasEnabledExtensions = true,
                availableProviders = providerNames,
                errorTitle = "Temporary provider error",
                canRetry = true,
            )
        }

        nonRetryableError?.let { classified ->
            return ProviderAnimeAvailability(
                status = PlaybackAvailabilityStatus.Unavailable,
                statusMessage = classified.message,
                isMovieOrSingle = singleFormat,
                hasEnabledExtensions = true,
                availableProviders = providerNames,
                errorTitle = classified.title,
                errorKind = classified.kind,
                canRetry = classified.canRetry,
                openExtensionsSettings = classified.openSettings,
            )
        }

        val emptyMessage = when {
            matchedProviderWithoutEpisodes != null ->
                "Matched on $matchedProviderWithoutEpisodes, but no episodes are published yet."
            statusUpper == "RELEASING" && anime.nextAiringEpisode != null ->
                "Not yet available from enabled extensions. Episode ${anime.nextAiringEpisode!!.episode} airs soon."
            else ->
                "No enabled extension matched this title."
        }
        return ProviderAnimeAvailability(
            status = PlaybackAvailabilityStatus.Unavailable,
            statusMessage = emptyMessage,
            isMovieOrSingle = singleFormat,
            hasEnabledExtensions = true,
            availableProviders = providerNames,
        )
    }

    internal fun mapExtensionEpisodes(
        anime: Details,
        providerId: String,
        providerName: String,
        rawEpisodes: List<ExtensionEpisode>,
        availableProviders: List<String> = listOf(providerName),
    ): ProviderAnimeAvailability {
        val isSingle = isMovieOrSingleFormat(anime)
        val durationMs = anime.duration?.toLong()?.takeIf { it > 0L }?.times(60_000L)
        val numberCounts = rawEpisodes.groupingBy { it.number }.eachCount()
        val mappedEpisodes = rawEpisodes
            .sortedWith(compareBy({ it.number }, { it.id }))
            .mapNotNull { ep ->
                val epNum = ep.number.toInt().let {
                    if (it == 0 && isSingle && rawEpisodes.size == 1) 1 else it
                }
                if (epNum <= 0 || ep.id.isBlank()) return@mapNotNull null
                val baseKey = "al-${anime.id}-ep-$epNum"
                val uniqueKey = if (numberCounts[ep.number] == 1) baseKey else "$baseKey-${ep.id}"
                val cleanTitle = ep.title?.trim()?.takeIf { it.isNotEmpty() }
                    ?: if (isSingle) anime.title.english ?: anime.title.romaji ?: "Movie"
                    else "Episode $epNum"
                ProviderEpisodeItem(
                    key = uniqueKey,
                    number = epNum,
                    title = cleanTitle,
                    thumbnailUrl = ep.thumbnailUrl?.trim()?.takeIf { it.startsWith("https://") },
                    durationMs = durationMs,
                    releaseLabel = ep.releaseInfo?.trim()?.takeIf { it.isNotEmpty() },
                    hasSub = ep.hasSub,
                    hasDub = ep.hasDub,
                    isPlayableNatively = true,
                    extensionProviderId = providerId,
                    extensionProviderName = providerName,
                    extensionEpisodeId = ep.id,
                )
            }

        if (mappedEpisodes.isEmpty()) {
            return ProviderAnimeAvailability(
                status = PlaybackAvailabilityStatus.Unavailable,
                statusMessage = "No playable episodes returned by $providerName.",
                isMovieOrSingle = isSingle,
                hasEnabledExtensions = true,
                availableProviders = availableProviders,
            )
        }

        return ProviderAnimeAvailability(
            status = PlaybackAvailabilityStatus.Available,
            statusMessage = "${mappedEpisodes.size} episode(s) ready via $providerName",
            episodes = mappedEpisodes,
            isMovieOrSingle = isSingle,
            activeProviderId = providerId,
            activeProviderName = providerName,
            hasEnabledExtensions = true,
            availableProviders = availableProviders,
        )
    }

    private data class ClassifiedExtensionError(
        val kind: String,
        val title: String,
        val message: String,
        val canRetry: Boolean,
        val openSettings: Boolean,
    )

    private fun classifyNonRetryableError(providerName: String, error: Throwable?): ClassifiedExtensionError? =
        when (error) {
            is ExtensionException.InitFailed -> ClassifiedExtensionError(
                kind = "InitFailed",
                title = "Extension failed to initialize",
                message = "$providerName failed to start: ${error.detail}. Update or reinstall it in Settings → Extensions.",
                canRetry = false,
                openSettings = true,
            )
            is ExtensionException.PermissionViolation -> ClassifiedExtensionError(
                kind = "PermissionViolation",
                title = "Permission denied",
                message = "$providerName attempted an unauthorized request: ${error.detail}.",
                canRetry = false,
                openSettings = true,
            )
            is ExtensionException.InvalidManifest -> ClassifiedExtensionError(
                kind = "InvalidManifest",
                title = "Invalid extension manifest",
                message = "$providerName has an invalid manifest: ${error.detail}.",
                canRetry = false,
                openSettings = true,
            )
            is ExtensionException.IncompatibleSdk -> ClassifiedExtensionError(
                kind = "IncompatibleSdk",
                title = "Incompatible extension SDK",
                message = "$providerName requires a different SDK version: ${error.detail}.",
                canRetry = false,
                openSettings = true,
            )
            is ExtensionException.Untrusted -> ClassifiedExtensionError(
                kind = "Untrusted",
                title = "Extension not trusted",
                message = "$providerName is untrusted and disabled. Trust its repository in Settings → Extensions.",
                canRetry = false,
                openSettings = true,
            )
            is ExtensionException.MemoryLimit -> ClassifiedExtensionError(
                kind = "MemoryLimit",
                title = "Extension memory limit exceeded",
                message = "$providerName exceeded the runtime memory limit.",
                canRetry = true,
                openSettings = true,
            )
            is ExtensionException.IntegrityMismatch -> ClassifiedExtensionError(
                kind = "IntegrityMismatch",
                title = "Extension integrity check failed",
                message = "$providerName failed checksum verification: ${error.detail}. Reinstall it in Settings → Extensions.",
                canRetry = false,
                openSettings = true,
            )
            is ExtensionException.Internal -> ClassifiedExtensionError(
                kind = "Internal",
                title = "Internal extension error",
                message = "$providerName hit an internal error: ${error.detail}.",
                canRetry = true,
                openSettings = false,
            )
            is ExtensionException.AnimeNotFound,
            is ExtensionException.EpisodeUnavailable,
            is ExtensionException.AudioUnavailable,
            is ExtensionException.Cancelled,
            null -> null
            else -> ClassifiedExtensionError(
                kind = error::class.simpleName ?: "Unknown",
                title = "Extension error",
                message = ExtensionSourcePolicy.formatExtensionError(error),
                canRetry = true,
                openSettings = false,
            )
        }

    private fun isRetryableExtensionError(error: Throwable?): Boolean = when (error) {
        is ExtensionException.NetworkTimeout,
        is ExtensionException.Timeout,
        is ExtensionException.RateLimited,
        is ExtensionException.QueueFull,
        is ExtensionException.ProviderUnavailable,
        -> true
        else -> false
    }

    internal fun selectPlayableItems(availability: ProviderAnimeAvailability): List<ProviderEpisodeItem> =
        availability.episodes.filter { it.isPlayableNatively }

    fun toPlayableEpisodes(
        anime: Details,
        availability: ProviderAnimeAvailability,
    ): List<PlayableEpisode> = selectPlayableItems(availability).map { ep ->
        PlayableEpisode(
            key = ep.key,
            title = ep.title,
            uri = Uri.EMPTY,
            animeId = anime.id.toLong(),
            number = ep.number,
            jpTitle = ep.jpTitle,
            thumbnailUrl = ep.thumbnailUrl,
            durationMs = ep.durationMs,
            releaseLabel = ep.releaseLabel,
            hasSub = ep.hasSub,
            hasDub = ep.hasDub,
            extensionProviderId = ep.extensionProviderId,
            episodeLookupHint = ep.extensionCatalogReference?.let { reference ->
                ep.extensionEpisodeId?.let { EpisodeLookupHint(reference, it) }
            },
            requiredExtensionEpisodeId = ep.extensionEpisodeId?.takeIf {
                ep.key != "al-${anime.id}-ep-${ep.number}"
            },
        )
    }

    internal fun episodeIndex(keys: List<String>, requestedKey: String?): Int? {
        if (requestedKey == null) return 0.takeIf { keys.isNotEmpty() }
        return keys.indexOf(requestedKey).takeIf { it >= 0 && it == keys.lastIndexOf(requestedKey) }
    }

    /**
     * Resolves an extension-backed episode progressively across all enabled extensions,
     * preferring [preferredProviderId] or [episode.extensionProviderId] with automatic fallback.
     */
    fun resolutionRequestKey(episodeKey: String, priority: TaskPriority, traceId: ULong): String {
        val lane = if (priority == TaskPriority.NORMAL) "prefetch" else "play"
        return "startup/$traceId/$lane:$episodeKey"
    }

    suspend fun resolveExtensionEpisode(
        context: Context,
        request: PlaybackSessionRequest,
        episode: PlayableEpisode,
        audioPreference: String?,
        preferredQuality: String? = null,
        preferredProviderId: String? = null,
        onSources: ((ProviderDiscoveryOutcome, List<ExtensionSourceOption>) -> Unit)? = null,
        forceRefresh: Boolean = false,
        priority: TaskPriority = TaskPriority.CRITICAL,
        traceId: ULong = 0uL,
    ): PlayableEpisode {
        val result = StillExtensionController.discoverSourcesForEpisode(
            context = context,
            requestKey = resolutionRequestKey(episode.key, priority, traceId),
            anilistId = episode.animeId?.takeIf { it > 0L }?.toUInt(),
            title = request.animeTitle,
            titleHints = request.titleHints,
            season = request.season ?: inferCanonicalSeason(request.animeTitle, request.titleHints, request.format),
            format = request.format,
            releaseYear = request.releaseYear,
            episodeNumber = episode.number.coerceAtLeast(1).toUInt(),
            audioPreference = audioPreference,
            preferredQuality = preferredQuality?.takeIf { it != "auto" },
            preferredProviderId = if (episode.requiredExtensionEpisodeId != null) {
                episode.extensionProviderId
            } else {
                preferredProviderId ?: episode.extensionProviderId
            },
            requiredEpisodeId = episode.requiredExtensionEpisodeId,
            episodeHint = episode.episodeLookupHint,
            forceRefresh = forceRefresh,
            priority = priority,
            onUpdate = onSources?.let { deliver ->
                { update ->
                    val sources = update.sources.mapNotNull(ExtensionSourcePolicy::mapPlaybackSource)
                    deliver(update.outcome, sources)
                }
            },
        ) ?: throw ExtensionPlaybackException(
            message = NO_EXTENSIONS_ENABLED_MESSAGE,
            errorKind = PlayerErrorKind.NoSource,
        )

        val validSources = result.sources.mapNotNull(ExtensionSourcePolicy::mapPlaybackSource)
        if (validSources.isEmpty()) {
            val firstErr = result.outcomes.firstOrNull { !it.succeeded && !it.errorMessage.isNullOrBlank() }
            val kind = when (firstErr?.errorKind) {
                "RateLimited", "NetworkTimeout" -> PlayerErrorKind.Network
                "PermissionViolation", "Untrusted" -> PlayerErrorKind.Unauthorized
                "ExpiredStream" -> PlayerErrorKind.Expired
                "UnsupportedMedia" -> PlayerErrorKind.UnsupportedFormat
                "AnimeNotFound", "EpisodeUnavailable", "AudioUnavailable", null -> PlayerErrorKind.NoSource
                else -> PlayerErrorKind.ProviderUnavailable
            }
            val msg = when {
                firstErr != null && kind == PlayerErrorKind.Unauthorized -> "${firstErr.providerName} rejected access."
                firstErr != null && kind == PlayerErrorKind.Network -> "Could not reach ${firstErr.providerName}. Try again shortly."
                firstErr != null && kind == PlayerErrorKind.ProviderUnavailable -> "${firstErr.providerName} is unavailable."
                result.outcomes.isEmpty() -> NO_EXTENSIONS_ENABLED_MESSAGE
                else -> "No playable native source found for episode ${episode.number}."
            }
            throw ExtensionPlaybackException(message = msg, errorKind = kind)
        }

        val chosen = if (!preferredProviderId.isNullOrBlank()) {
            validSources.firstOrNull { it.providerId == preferredProviderId } ?: validSources.first()
        } else {
            validSources.first()
        }
        return applySourceOption(episode, chosen, validSources)
    }

    internal fun applySourceOption(
        episode: PlayableEpisode,
        source: ExtensionSourceOption,
        allSources: List<ExtensionSourceOption>,
    ): PlayableEpisode = episode.copy(
        uri = Uri.parse(source.url),
        mimeType = source.mimeType,
        providerAudio = source.audioLabel.lowercase(),
        headers = source.headers,
        externalSubtitles = source.subtitles,
        extensionProviderId = source.providerId,
        availableSources = allSources,
        expiresAtMs = source.expiresAtMs,
        canRefresh = source.canRefresh,
        refreshToken = source.refreshToken,
    )

    internal fun buildTitleHints(anime: Details): List<String> {
        val seen = LinkedHashSet<String>()
        listOfNotNull(
            anime.title.english,
            anime.title.romaji,
            anime.title.native,
        ).plus(anime.synonyms)
            .forEach { raw ->
                val trimmed = raw.trim()
                if (trimmed.isNotEmpty()) seen.add(trimmed)
            }
        return seen.toList()
    }

    private val explicitSeasonRegex = Regex(
        """(?:\bseason\s*(\d{1,2})\b|\bs(\d{1,2})\b|\b(\d{1,2})(?:st|nd|rd|th)\s+season\b|\b(ii|iii|iv|vi|vii|viii|ix)\b)""",
        RegexOption.IGNORE_CASE,
    )

    internal fun inferCanonicalSeason(anime: Details): UInt? {
        val primary = anime.title.english ?: anime.title.romaji ?: anime.title.native.orEmpty()
        return inferCanonicalSeason(primary, buildTitleHints(anime), anime.format)
    }

    internal fun inferCanonicalSeason(
        title: String,
        titleHints: List<String> = emptyList(),
        format: String? = null,
    ): UInt? {
        val fmt = format?.trim()?.uppercase()
        if (fmt == "MOVIE") return null
        val candidates = sequenceOf(title) + titleHints.asSequence()
        for (raw in candidates) {
            val match = explicitSeasonRegex.find(raw) ?: continue
            val numeric = match.groupValues[1].ifEmpty {
                match.groupValues[2].ifEmpty { match.groupValues[3] }
            }
            if (numeric.isNotEmpty()) {
                val parsed = numeric.toUIntOrNull()
                if (parsed != null && parsed in 1u..30u) return parsed
            }
            val roman = match.groupValues[4].lowercase()
            val mapped = when (roman) {
                "ii" -> 2u
                "iii" -> 3u
                "iv" -> 4u
                "vi" -> 6u
                "vii" -> 7u
                "viii" -> 8u
                "ix" -> 9u
                else -> null
            }
            if (mapped != null) return mapped
        }
        return null
    }

    internal fun isMovieOrSingleFormat(anime: Details): Boolean {
        val fmt = anime.format?.trim()?.uppercase()
        if (fmt == "MOVIE") return true
        if ((fmt == "OVA" || fmt == "SPECIAL" || fmt == "ONA") && anime.episodes == 1u) return true
        return false
    }

    private fun formatReleaseDate(anime: Details): String? {
        val y = anime.startDate.year ?: return null
        val m = anime.startDate.month
        val d = anime.startDate.day
        return when {
            m != null && d != null -> "%04d-%02d-%02d".format(y.toInt(), m.toInt(), d.toInt())
            m != null -> "%04d-%02d".format(y.toInt(), m.toInt())
            else -> y.toString()
        }
    }
}
