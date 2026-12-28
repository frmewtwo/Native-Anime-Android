package dev.nativeanime.alpha

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import androidx.media3.common.MimeTypes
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
import uniffi.native_anime_core.AnikotoEpisodeInfo
import uniffi.native_anime_core.AnikotoSeriesEpisodes
import uniffi.native_anime_core.AnikotoSeriesMatch
import uniffi.native_anime_core.AnikotoStreamKind
import uniffi.native_anime_core.CatalogException
import uniffi.native_anime_core.Details
import uniffi.native_anime_core.EpisodeLookupHint
import uniffi.native_anime_core.ExtensionEpisode
import uniffi.native_anime_core.ExtensionException
import uniffi.native_anime_core.ProviderDiscoveryOutcome
import uniffi.native_anime_core.TaskPriority
import uniffi.native_anime_core.loadAnikotoEpisodes
import uniffi.native_anime_core.lookupAnikotoSeries
import uniffi.native_anime_core.resolveAnikotoStream

internal class ExtensionPlaybackException(
    override val message: String,
    val errorKind: PlayerErrorKind,
    val availableSources: List<ExtensionSourceOption> = emptyList(),
) : Exception(message)

internal object ProviderCatalog {
    private const val EPISODE_LOOKUP_TIMEOUT_MS = 8_000L
    private const val EPISODE_CACHE_MAX_AGE_MS = 7 * 24 * 60 * 60 * 1_000L
    private val httpHeaderName = Regex("[!#$%&'*+.^_`|~0-9A-Za-z-]+")
    private val transportHeaders = setOf(
        "host", "connection", "content-length", "transfer-encoding", "proxy-authorization", "range",
    )

    internal const val EMBED_ONLY_MESSAGE =
        "This source only provides web embeds; a direct native stream extension is required for playback."

    internal const val NO_EXTENSIONS_ENABLED_MESSAGE =
        "No playback extensions are enabled. Add and trust an extension in Settings → Extensions."

    /**
     * Primary extension-backed episode & provider discovery interface.
     */
    internal interface ExtensionGateway {
        suspend fun listEnabledProviders(): List<Pair<String, String>>
        suspend fun loadEpisodes(providerId: String, anime: Details): Result<List<ExtensionEpisode>>
        fun catalogReference(providerId: String): ULong? = null
    }

    /**
     * Legacy catalog gateway retained strictly as a compatibility adapter for unit tests
     * and optional non-primary lookup.
     */
    internal interface Gateway {
        suspend fun lookupSeries(
            anilistId: UInt,
            titleHints: List<String>,
            seasonYear: UShort?,
            format: String?,
        ): AnikotoSeriesMatch?

        suspend fun loadEpisodes(seriesId: UInt): AnikotoSeriesEpisodes
    }

    private class UniFfiExtensionGateway(
        private val context: Context,
        private val refresh: Boolean,
        private val traceId: ULong,
    ) : ExtensionGateway {
        private val catalogReferences = java.util.concurrent.ConcurrentHashMap<String, ULong>()
        override fun catalogReference(providerId: String) = catalogReferences[providerId]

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
            season = null,
            format = anime.format,
            releaseYear = anime.seasonYear ?: anime.startDate.year,
            priority = TaskPriority.HIGH,
            forceRefresh = refresh,
            traceId = traceId,
        ).map { catalog ->
            catalog.reference?.let { catalogReferences[providerId] = it }
            catalog.episodes
        }
    }

    private object UniFfiGateway : Gateway {
        override suspend fun lookupSeries(
            anilistId: UInt,
            titleHints: List<String>,
            seasonYear: UShort?,
            format: String?,
        ): AnikotoSeriesMatch? = withContext(Dispatchers.IO) {
            val result = withTimeoutOrNull(10_000) {
                Result.success(lookupAnikotoSeries(anilistId, titleHints, seasonYear, format))
            } ?: throw CatalogException.Offline()
            result.getOrThrow()
        }

        override suspend fun loadEpisodes(seriesId: UInt): AnikotoSeriesEpisodes =
            withContext(Dispatchers.IO) {
                loadAnikotoEpisodes(seriesId)
            }
    }

    private data class AvailabilityEntry(
        val result: ProviderAnimeAvailability,
        val freshUntil: Long,
        val displayUntil: Long,
    )

    private data class AvailabilityKey(val id: UInt, val preferredProvider: String?)

    private class AvailabilityRequest(val refresh: Boolean) {
        val result = CompletableDeferred<ProviderAnimeAvailability>()
        lateinit var job: Job
        var observers = 0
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

    suspend fun cachedEpisodeCatalog(context: Context, animeId: UInt): ProviderAnimeAvailability? =
        withContext(Dispatchers.IO) {
            val generation = currentAvailabilityGeneration()
            val snapshot = StillExtensionController.getEpisodeProviderSnapshot(context)
            if (snapshot.providers.isEmpty()) return@withContext null
            val key = persistentAvailabilityKey(animeId, null, snapshot.cacheKey)
            runCatching {
                StillDatabase.get(context).readEpisodeCatalog(key, System.currentTimeMillis() - EPISODE_CACHE_MAX_AGE_MS)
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
        val providerId = item.getString("provider")
        val providerName = providers.firstOrNull { it.first == providerId }?.second ?: return null
        val array = item.getJSONArray("episodes")
        val episodes = List(array.length()) { index ->
            val row = array.getJSONObject(index)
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
                extensionEpisodeId = row.getString("id"),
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
    ): ProviderAnimeAvailability {
        val key = AvailabilityKey(anime.id, preferredProviderId)
        val request = synchronized(availabilityLock) {
            val cached = availabilityCache[key]
            if (!refresh && cached != null && cached.freshUntil > SystemClock.elapsedRealtime()) {
                return cached.result
            }

            val generation = availabilityGeneration
            val existing = availabilityRequests[key]
            val current = if (existing != null && (!refresh || existing.refresh)) existing else {
                val work = AvailabilityRequest(refresh)
                if (refresh) availabilityCache.remove(key)
                work.job = availabilityScope.launch(start = CoroutineStart.LAZY) {
                    try {
                        val app = context.applicationContext
                        val gateway = UniFfiExtensionGateway(app, refresh, traceId)
                        val snapshot = StillExtensionController.getEpisodeProviderSnapshot(app)
                        fun publish(result: ProviderAnimeAvailability) {
                            synchronized(availabilityLock) {
                                if (generation != availabilityGeneration || availabilityRequests[key] !== work) {
                                    work.result.cancel()
                                    return
                                }
                                if (result.status != PlaybackAvailabilityStatus.RetryableError) {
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
                                        persist || (refresh && result.status != PlaybackAvailabilityStatus.RetryableError)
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
                        val result = loadAnimeAvailability(
                            anime, gateway, preferredProviderId, snapshot.providers, ::publish,
                        )
                        if (!work.result.isCompleted) publish(result)
                    } catch (error: CancellationException) {
                        work.result.cancel(error)
                        throw error
                    } catch (error: Exception) {
                        work.result.completeExceptionally(error)
                    }
                }
                availabilityRequests[key] = work
                if (existing != null) {
                    // Prevent a superseded lookup from publishing after the explicit refresh.
                    existing.job.cancel()
                    existing.result.cancel()
                }
                work.job.start()
                work
            }
            current.observers++
            current
        }
        try {
            return request.result.await()
        } finally {
            synchronized(availabilityLock) {
                request.observers--
                if (request.observers == 0) {
                    if (availabilityRequests[key] === request) availabilityRequests.remove(key)
                    request.job.cancel()
                    request.result.cancel()
                }
            }
        }
    }

    internal suspend fun loadAnimeAvailability(
        anime: Details,
        extensionGateway: ExtensionGateway,
        preferredProviderId: String? = null,
        providers: List<Pair<String, String>>? = null,
        onFirstEpisodes: (ProviderAnimeAvailability) -> Unit = {},
    ): ProviderAnimeAvailability {
        val singleFormat = isMovieOrSingleFormat(anime, match = null)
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

        val providerNames = enabledProviders.map { it.second }
        var retryableError: String? = null
        var matchedProviderWithoutEpisodes: String? = null

        val available = coroutineScope {
            val completed = Channel<Pair<Pair<String, String>, Result<List<ExtensionEpisode>>>>(orderedProviders.size)
            val lookups = orderedProviders.map { provider ->
                async {
                    try {
                        val result = try {
                            withTimeoutOrNull(EPISODE_LOOKUP_TIMEOUT_MS) {
                                extensionGateway.loadEpisodes(provider.first, anime)
                            } ?: Result.failure(ExtensionException.Timeout("Episode lookup timed out"))
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (error: Exception) {
                            Result.failure(error)
                        }
                        // Gateways may return cancellation as Result.failure.
                        (result.exceptionOrNull() as? CancellationException)?.let { throw it }
                        completed.send(provider to result)
                    } catch (cancelled: CancellationException) {
                        completed.close(cancelled)
                        throw cancelled
                    }
                }
            }
            try {
                repeat(orderedProviders.size) {
                    val (provider, result) = completed.receive()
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
                        }
                    }
                }
                null
            } finally {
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
        val isSingle = isMovieOrSingleFormat(anime, match = null)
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
                    ?: if (isSingle) anime.title.english ?: anime.title.romaji ?: "Full Feature"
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

    private fun isRetryableExtensionError(error: Throwable?): Boolean = when (error) {
        is ExtensionException.NetworkTimeout,
        is ExtensionException.Timeout,
        is ExtensionException.RateLimited,
        is ExtensionException.QueueFull,
        is ExtensionException.ProviderUnavailable,
        -> true
        else -> false
    }

    /**
     * Legacy compatibility overload retained for existing JVM unit tests.
     */
    internal suspend fun loadAnimeAvailability(
        anime: Details,
        gateway: Gateway,
    ): ProviderAnimeAvailability {
        val singleFormat = isMovieOrSingleFormat(anime, match = null)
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
                anikotoMatched = false,
            )
        }

        val hints = buildTitleHints(anime)
        val match = try {
            gateway.lookupSeries(
                anilistId = anime.id,
                titleHints = hints,
                seasonYear = anime.seasonYear ?: anime.startDate.year,
                format = anime.format,
            )
        } catch (error: CatalogException) {
            return mapCatalogException(error, singleFormat)
        }

        if (match == null) {
            val nextEp = anime.nextAiringEpisode
            val msg = if (statusUpper == "RELEASING" && nextEp != null) {
                "Not yet available from the provider. Episode ${nextEp.episode} airs soon."
            } else {
                "No verified match found in available catalog sources."
            }
            return ProviderAnimeAvailability(
                status = PlaybackAvailabilityStatus.Unavailable,
                statusMessage = msg,
                isMovieOrSingle = singleFormat,
                anikotoMatched = false,
            )
        }

        val seriesEpisodes = try {
            gateway.loadEpisodes(match.seriesId)
        } catch (error: CatalogException) {
            return mapCatalogException(
                error = error,
                singleFormat = isMovieOrSingleFormat(anime, match),
                providerSeriesId = match.seriesId.toInt(),
                anikotoMatched = true,
            )
        }

        if (seriesEpisodes.series.seriesId != match.seriesId ||
            seriesEpisodes.series.anilistId?.let { it != anime.id } == true
        ) {
            return mapCatalogException(CatalogException.InvalidResponse(), singleFormat)
        }
        return mapSeriesEpisodes(anime, seriesEpisodes)
    }

    internal fun mapSeriesEpisodes(
        anime: Details,
        seriesEpisodes: AnikotoSeriesEpisodes,
    ): ProviderAnimeAvailability {
        val match = seriesEpisodes.series
        val isSingle = isMovieOrSingleFormat(anime, match)
        val durationMs = anime.duration?.toLong()?.takeIf { it > 0L }?.times(60_000L)
        val numberCounts = seriesEpisodes.episodes.groupingBy { it.number }.eachCount()
        val mappedEpisodes = seriesEpisodes.episodes.mapNotNull { ep ->
            val epNum = ep.number.toInt().let { if (it == 0 && isSingle && seriesEpisodes.episodes.size == 1) 1 else it }
            if (epNum <= 0 || ep.id == 0u) return@mapNotNull null
            val baseKey = "al-${anime.id}-ep-$epNum"
            val uniqueKey = if (numberCounts[ep.number] == 1) baseKey else "$baseKey-${ep.id}"
            val cleanTitle = ep.title.trim().ifBlank {
                if (isSingle) anime.title.english ?: anime.title.romaji ?: "Full Feature"
                else "Episode $epNum"
            }
            ProviderEpisodeItem(
                key = uniqueKey,
                number = epNum,
                title = cleanTitle,
                jpTitle = ep.jpTitle?.trim()?.takeIf { it.isNotEmpty() },
                thumbnailUrl = null,
                durationMs = durationMs,
                releaseLabel = formatUpdatedLabel(ep),
                hasSub = ep.hasSub,
                hasDub = ep.hasDub,
                providerSeriesId = match.seriesId.toInt(),
                providerEpisodeId = ep.id.toInt(),
                isPlayableNatively = ep.hasNativeSource,
            )
        }

        val hasNativePlayable = mappedEpisodes.any { it.isPlayableNatively }
        val hasEmbedOnly = seriesEpisodes.episodes.any { it.hasEmbedOnly }

        val (status, message) = when {
            hasNativePlayable -> {
                PlaybackAvailabilityStatus.Available to "${mappedEpisodes.count { it.isPlayableNatively }} episode(s) with native sources"
            }
            hasEmbedOnly -> {
                PlaybackAvailabilityStatus.EmbedOnlyBlocked to EMBED_ONLY_MESSAGE
            }
            anime.status?.equals("RELEASING", ignoreCase = true) == true && anime.nextAiringEpisode != null -> {
                PlaybackAvailabilityStatus.Unavailable to
                    "Episode ${anime.nextAiringEpisode!!.episode} airs soon."
            }
            else -> {
                PlaybackAvailabilityStatus.Unavailable to "No episodes published yet from this source."
            }
        }

        return ProviderAnimeAvailability(
            status = status,
            statusMessage = message,
            providerSeriesId = match.seriesId.toInt(),
            episodes = mappedEpisodes,
            isMovieOrSingle = isSingle,
            anikotoMatched = true,
        )
    }

    internal fun selectPlayableItems(availability: ProviderAnimeAvailability): List<ProviderEpisodeItem> =
        availability.episodes.filter { it.isPlayableNatively }

    fun toPlayableEpisodes(
        anime: Details,
        availability: ProviderAnimeAvailability,
    ): List<PlayableEpisode> = selectPlayableItems(availability).map { ep ->
        val legacyRef = if (ep.extensionProviderId == null && ep.providerSeriesId != null && ep.providerEpisodeId != null) {
            AniKotoEpisodeRef(
                ep.providerSeriesId.toUInt(),
                ep.providerEpisodeId.toUInt(),
            )
        } else {
            null
        }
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
            providerEpisode = legacyRef,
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

    internal fun audioVariant(preference: String?): String = when (preference?.trim()?.lowercase()) {
        "ja", "jpn", "sub" -> "sub"
        "en", "eng", "dub" -> "dub"
        else -> ""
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
            season = null,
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

    /**
     * Resolves a [PlayableEpisode] through legacy compatibility adapter when [providerEpisode]
     * is present and no extension provider is attached.
     */
    suspend fun resolveEpisode(episode: PlayableEpisode, audioPreference: String?): PlayableEpisode {
        val ref = episode.providerEpisode ?: return episode
        val stream = withTimeoutOrNull(10_000) {
            resolveAnikotoStream(
                ref.seriesId, ref.episodeId, requireNotNull(episode.animeId).toUInt(), audioVariant(audioPreference),
            )
        } ?: throw CatalogException.Offline()
        if (!isValidStreamUri(stream.url) || stream.headers.any { header ->
                !header.name.matches(httpHeaderName) ||
                    header.name.lowercase() in transportHeaders ||
                    header.value.any { it.code !in 32..126 && it != '\t' }
            }
        ) throw CatalogException.InvalidResponse()
        return episode.copy(
            uri = Uri.parse(stream.url),
            mimeType = when (stream.kind) {
                AnikotoStreamKind.HLS -> MimeTypes.APPLICATION_M3U8
                AnikotoStreamKind.MP4 -> MimeTypes.VIDEO_MP4
                AnikotoStreamKind.DASH -> MimeTypes.APPLICATION_MPD
            },
            providerAudio = stream.audio,
            headers = stream.headers.associate { it.name to it.value },
            externalSubtitles = stream.subtitles.map { track ->
                ExternalPlaybackSubtitle(
                    uri = Uri.parse(track.url),
                    language = track.language,
                    label = track.label,
                    isDefault = track.isDefault,
                    format = null,
                )
            },
        )
    }

    private fun mapCatalogException(
        error: CatalogException,
        singleFormat: Boolean,
        providerSeriesId: Int? = null,
        anikotoMatched: Boolean = false,
    ): ProviderAnimeAvailability {
        val (status, message) = when (error) {
            is CatalogException.RateLimited -> {
                PlaybackAvailabilityStatus.RetryableError to "Source rate limit reached. Please retry shortly."
            }
            is CatalogException.Offline -> {
                PlaybackAvailabilityStatus.RetryableError to "Could not reach source. Check your connection."
            }
            is CatalogException.Unavailable -> {
                PlaybackAvailabilityStatus.Unavailable to "Source catalog data is currently unavailable."
            }
            is CatalogException.Unauthorized -> {
                PlaybackAvailabilityStatus.Unavailable to "Source access was rejected."
            }
            is CatalogException.InvalidResponse -> {
                PlaybackAvailabilityStatus.RetryableError to "Received an unexpected response from source."
            }
        }
        return ProviderAnimeAvailability(
            status = status,
            statusMessage = message,
            providerSeriesId = providerSeriesId,
            episodes = emptyList(),
            isMovieOrSingle = singleFormat,
            anikotoMatched = anikotoMatched,
        )
    }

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

    internal fun isMovieOrSingleFormat(anime: Details, match: AnikotoSeriesMatch?): Boolean {
        if (match?.isMovieOrSingle == true) return true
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

    private fun formatUpdatedLabel(ep: AnikotoEpisodeInfo): String? {
        val raw = ep.updatedAt?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return raw.substringBefore(' ').takeIf { it.isNotEmpty() } ?: raw
    }
}
