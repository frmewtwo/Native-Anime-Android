package dev.nativeanime.alpha

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import uniffi.native_anime_core.Details
import uniffi.native_anime_core.DiscoveryOperationHandle
import uniffi.native_anime_core.EpisodeAvailabilityStatus
import uniffi.native_anime_core.EpisodeDiscoveryRequest
import uniffi.native_anime_core.EpisodeDiscoverySnapshot
import uniffi.native_anime_core.EpisodeLookupHint
import uniffi.native_anime_core.ExtensionException
import uniffi.native_anime_core.ProviderDiscoveryOutcome
import uniffi.native_anime_core.TaskPriority

internal class ExtensionPlaybackException(
    override val message: String,
    val errorKind: PlayerErrorKind,
    val availableSources: List<ExtensionSourceOption> = emptyList(),
) : Exception(message)

/**
 * Thin Kotlin presentation adapter over Rust's episode discovery, provider racing,
 * domain cache (memory + disk SWR), cancellation, and availability backend.
 */
internal object ProviderCatalog {
    // Emergency native-bridge hang watchdog only: strictly well above cold registry init
    // plus Rust's authoritative 12s EPISODE_LOOKUP_BUDGET so Kotlin never interrupts normal Rust execution.
    internal const val BRIDGE_HANG_WATCHDOG_MS = 25_000L
    internal const val EPISODE_LOOKUP_TIMEOUT_MS = BRIDGE_HANG_WATCHDOG_MS
    internal const val NO_EXTENSIONS_ENABLED_MESSAGE =
        "No playback extensions are enabled. Add and trust an extension in Settings → Extensions."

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

    internal fun mapDiscoverySnapshot(snapshot: EpisodeDiscoverySnapshot): ProviderAnimeAvailability {
        val status = when (snapshot.status) {
            EpisodeAvailabilityStatus.AVAILABLE -> PlaybackAvailabilityStatus.Available
            EpisodeAvailabilityStatus.UNAVAILABLE -> PlaybackAvailabilityStatus.Unavailable
            EpisodeAvailabilityStatus.RETRYABLE_ERROR -> PlaybackAvailabilityStatus.RetryableError
            EpisodeAvailabilityStatus.NOT_YET_AIRED -> PlaybackAvailabilityStatus.NotYetAired
        }
        val episodes = snapshot.episodes.map { ep ->
            ProviderEpisodeItem(
                key = ep.key,
                number = ep.number.toInt(),
                title = ep.title,
                thumbnailUrl = ep.thumbnailUrl,
                durationMs = ep.durationMs?.toLong(),
                releaseLabel = ep.releaseLabel,
                hasSub = ep.hasSub,
                hasDub = ep.hasDub,
                isPlayableNatively = true,
                extensionProviderId = ep.providerId,
                extensionProviderName = ep.providerName,
                extensionEpisodeId = ep.providerEpisodeId,
                extensionCatalogReference = ep.catalogReference,
            )
        }
        return ProviderAnimeAvailability(
            status = status,
            statusMessage = snapshot.statusMessage,
            episodes = episodes,
            isMovieOrSingle = snapshot.isMovieOrSingle,
            activeProviderId = snapshot.activeProviderId,
            activeProviderName = snapshot.activeProviderName,
            hasEnabledExtensions = snapshot.hasEnabledExtensions,
            availableProviders = snapshot.availableProviderNames,
            isInitializing = snapshot.isInitializing,
            errorTitle = snapshot.errorTitle,
            errorKind = snapshot.errorKind,
            canRetry = snapshot.canRetry,
            openExtensionsSettings = snapshot.openExtensionsSettings,
        )
    }

    /** Zero-I/O synchronous memory cache read from Rust (main-thread safe). */
    fun cachedAvailability(animeId: UInt): ProviderAnimeAvailability? =
        StillExtensionController.cachedEpisodeSnapshotMemory(animeId)?.let(::mapDiscoverySnapshot)

    fun currentAvailabilityGeneration(): Long = StillExtensionController.availabilityGeneration()

    fun invalidateAvailability() = StillExtensionController.invalidateEpisodeAvailability()

    internal fun preserveStaleEpisodes(
        current: ProviderAnimeAvailability,
        refreshed: ProviderAnimeAvailability,
    ): ProviderAnimeAvailability =
        if (refreshed.status == PlaybackAvailabilityStatus.RetryableError && current.episodes.isNotEmpty()) current
        else refreshed

    suspend fun cachedEpisodeCatalog(
        context: Context,
        animeId: UInt,
        foreground: Boolean = true,
        allowStale: Boolean = false,
        season: UInt? = null,
        durationMinutes: UInt? = null,
    ): ProviderAnimeAvailability? {
        val snapshot = StillExtensionController.cachedEpisodeSnapshot(
            context = context,
            anilistId = animeId,
            preferredProviderId = null,
            season = season,
            durationMinutes = durationMinutes,
            foreground = foreground,
            allowStale = allowStale,
        ) ?: return null
        return mapDiscoverySnapshot(snapshot)
    }

    suspend fun loadAnimeAvailability(
        context: Context,
        anime: Details,
        preferredProviderId: String? = null,
        refresh: Boolean = false,
        traceId: ULong = 0uL,
        speculative: Boolean = false,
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

        val trace = StartupLatency.traceById(traceId.toLong())
        val lookupStarted = SystemClock.elapsedRealtime()
        val requestKey = if (speculative) {
            "episode-prefetch:$traceId:${anime.id}"
        } else {
            "episode:$traceId:${anime.id}"
        }
        val handle = StillExtensionController.createDiscoveryHandle(requestKey)
        val request = EpisodeDiscoveryRequest(
            requestKey = requestKey,
            query = uniffi.native_anime_core.AnimeQuery(
                anilistId = anime.id,
                title = anime.title.english?.trim()?.takeIf { it.isNotEmpty() }
                    ?: anime.title.romaji?.trim()?.takeIf { it.isNotEmpty() }
                    ?: anime.title.native?.trim()?.takeIf { it.isNotEmpty() }
                    ?: "Untitled",
                titleHints = buildTitleHints(anime),
                season = inferCanonicalSeason(anime),
                format = anime.format,
                releaseYear = anime.seasonYear ?: anime.startDate.year,
            ),
            animeStatus = anime.status,
            nextAiringEpisode = anime.nextAiringEpisode?.episode,
            durationMinutes = anime.duration,
            preferredProviderId = preferredProviderId,
            forceRefresh = refresh,
            speculative = speculative,
            priority = if (speculative) TaskPriority.LOW else TaskPriority.HIGH,
            traceId = traceId,
            subscriberId = handle.subscriberId,
        )
        try {
            val result = withTimeoutOrNull(BRIDGE_HANG_WATCHDOG_MS) {
                StillExtensionController.discoverEpisodes(context.applicationContext, request, handle)
            } ?: run {
                StillExtensionController.cancelDiscoveryOperation(handle)
                StartupLatency.incrementCounter("episode-bridge-watchdog")
                return ProviderAnimeAvailability(
                    status = PlaybackAvailabilityStatus.RetryableError,
                    statusMessage = "Episode lookup timed out waiting for native bridge",
                    isMovieOrSingle = singleFormat,
                    hasEnabledExtensions = true,
                    errorTitle = "Temporary provider error",
                    canRetry = true,
                )
            }
            return result.fold(
                onSuccess = ::mapDiscoverySnapshot,
                onFailure = { error ->
                    if (error is ExtensionException.InitFailed) {
                        initFailureAvailability(error.detail, singleFormat)
                    } else {
                        ProviderAnimeAvailability(
                            status = PlaybackAvailabilityStatus.RetryableError,
                            statusMessage = ExtensionSourcePolicy.formatExtensionError(error),
                            isMovieOrSingle = singleFormat,
                            hasEnabledExtensions = true,
                            errorTitle = "Temporary provider error",
                            canRetry = true,
                        )
                    }
                },
            )
        } catch (cancelled: CancellationException) {
            StillExtensionController.cancelDiscoveryOperation(handle)
            StartupLatency.incrementCounter("episode-cancelled")
            throw cancelled
        } finally {
            trace?.span("episode-lookup-total", lookupStarted)
        }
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

    suspend fun discoverEpisodeSources(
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
    ): List<ExtensionSourceOption> {
        val result = try {
            StillExtensionController.discoverSourcesForEpisode(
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
            )
        } catch (error: ExtensionException) {
            val (kind, message) = when (error) {
                is ExtensionException.NetworkTimeout, is ExtensionException.RateLimited ->
                    PlayerErrorKind.Network to "Could not reach the playback provider. Try again shortly."
                is ExtensionException.PermissionViolation, is ExtensionException.Untrusted ->
                    PlayerErrorKind.Unauthorized to "The playback provider rejected access."
                else ->
                    PlayerErrorKind.ProviderUnavailable to "The playback extension is unavailable. Try again shortly."
            }
            throw ExtensionPlaybackException(message, kind)
        }
        if (result == null) {
            throw ExtensionPlaybackException(
                message = "The playback extension runtime could not initialize. Try again shortly.",
                errorKind = PlayerErrorKind.ProviderUnavailable,
            )
        }

        val validSources = result.sources.mapNotNull(ExtensionSourcePolicy::mapPlaybackSource)
        if (validSources.isEmpty()) {
            val errors = result.outcomes.filter { !it.succeeded && !it.errorMessage.isNullOrBlank() }
            val firstErr = errors.firstOrNull {
                it.errorKind !in setOf("AnimeNotFound", "EpisodeUnavailable", "AudioUnavailable", null)
            } ?: errors.firstOrNull()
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

        return validSources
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
