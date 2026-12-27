package dev.nativeanime.alpha

import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import uniffi.native_anime_core.AnikotoEpisodeInfo
import uniffi.native_anime_core.AnikotoSeriesEpisodes
import uniffi.native_anime_core.AnikotoSeriesMatch
import uniffi.native_anime_core.CatalogException
import uniffi.native_anime_core.Details
import uniffi.native_anime_core.loadAnikotoEpisodes
import uniffi.native_anime_core.lookupAnikotoSeries

internal object ProviderCatalog {
    internal const val EMBED_ONLY_MESSAGE =
        "AniKoto returned embed-only links; direct native media stream contract is required for playback"

    internal interface Gateway {
        suspend fun lookupSeries(
            anilistId: UInt,
            titleHints: List<String>,
            seasonYear: UShort?,
            format: String?,
        ): AnikotoSeriesMatch?

        suspend fun loadEpisodes(seriesId: UInt): AnikotoSeriesEpisodes
    }

    private object UniFfiGateway : Gateway {
        override suspend fun lookupSeries(
            anilistId: UInt,
            titleHints: List<String>,
            seasonYear: UShort?,
            format: String?,
        ): AnikotoSeriesMatch? = withContext(Dispatchers.IO) {
            lookupAnikotoSeries(anilistId, titleHints, seasonYear, format)
        }

        override suspend fun loadEpisodes(seriesId: UInt): AnikotoSeriesEpisodes =
            withContext(Dispatchers.IO) {
                loadAnikotoEpisodes(seriesId)
            }
    }

    suspend fun loadAnimeAvailability(anime: Details): ProviderAnimeAvailability =
        loadAnimeAvailability(anime, UniFfiGateway)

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
                "Not yet indexed on AniKoto. Episode ${nextEp.episode} airs soon."
            } else {
                "No matching AniKoto catalog entry found."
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

        return mapSeriesEpisodes(anime, seriesEpisodes)
    }

    internal fun mapSeriesEpisodes(
        anime: Details,
        seriesEpisodes: AnikotoSeriesEpisodes,
    ): ProviderAnimeAvailability {
        val match = seriesEpisodes.series
        val isSingle = isMovieOrSingleFormat(anime, match)
        val durationMs = anime.duration?.toLong()?.takeIf { it > 0L }?.times(60_000L)
        val seenKeys = HashSet<String>(seriesEpisodes.episodes.size)

        val mappedEpisodes = seriesEpisodes.episodes.map { ep ->
            val epNum = ep.number.toInt().let { if (it <= 0 && isSingle) 1 else it }
            val baseKey = "al-${anime.id}-ep-$epNum"
            val uniqueKey = if (seenKeys.add(baseKey)) baseKey else "$baseKey-${ep.id}"
            val cleanTitle = ep.title.trim().ifBlank {
                if (isSingle) anime.title.english ?: anime.title.romaji ?: "Full Feature"
                else "Episode $epNum"
            }
            val directUrl = ep.directStreamUrl?.trim()?.takeIf { isValidStreamUri(it) }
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
                directStreamUrl = directUrl,
                isPlayableNatively = directUrl != null,
            )
        }

        val hasNativePlayable = mappedEpisodes.any { it.isPlayableNatively }
        val hasEmbedOnly = seriesEpisodes.episodes.any { it.hasEmbedOnly && it.directStreamUrl == null } ||
            (mappedEpisodes.isNotEmpty() && !hasNativePlayable)

        val (status, message) = when {
            hasNativePlayable -> {
                PlaybackAvailabilityStatus.Available to "${mappedEpisodes.count { it.isPlayableNatively }} episode(s) ready"
            }
            hasEmbedOnly -> {
                PlaybackAvailabilityStatus.EmbedOnlyBlocked to EMBED_ONLY_MESSAGE
            }
            anime.status?.equals("RELEASING", ignoreCase = true) == true && anime.nextAiringEpisode != null -> {
                PlaybackAvailabilityStatus.Unavailable to
                    "Matched on AniKoto; episode ${anime.nextAiringEpisode!!.episode} airs soon."
            }
            else -> {
                PlaybackAvailabilityStatus.Unavailable to "No episodes published yet on AniKoto."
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
        availability.episodes.filter { ep ->
            ep.isPlayableNatively && isValidStreamUri(ep.directStreamUrl)
        }

    fun toPlayableEpisodes(
        anime: Details,
        availability: ProviderAnimeAvailability,
        audioPreference: String,
    ): List<PlayableEpisode> {
        val preferred = audioPreference.trim().lowercase()
        val playable = selectPlayableItems(availability)
        if (playable.isEmpty()) return emptyList()

        return playable.map { ep ->
            val streamUri = Uri.parse(ep.directStreamUrl!!)
            val title = if (preferred == "dub" && ep.hasDub) {
                ep.title
            } else {
                ep.title
            }
            PlayableEpisode(
                key = ep.key,
                title = title,
                uri = streamUri,
                subtitle = null,
                animeId = anime.id.toLong(),
                number = ep.number,
                jpTitle = ep.jpTitle,
                thumbnailUrl = ep.thumbnailUrl,
                durationMs = ep.durationMs,
                releaseLabel = ep.releaseLabel,
                hasSub = ep.hasSub,
                hasDub = ep.hasDub,
            )
        }
    }

    private fun mapCatalogException(
        error: CatalogException,
        singleFormat: Boolean,
        providerSeriesId: Int? = null,
        anikotoMatched: Boolean = false,
    ): ProviderAnimeAvailability {
        val (status, message) = when (error) {
            is CatalogException.RateLimited -> {
                PlaybackAvailabilityStatus.RetryableError to "AniKoto rate limit reached. Please retry shortly."
            }
            is CatalogException.Offline -> {
                PlaybackAvailabilityStatus.RetryableError to "Could not reach AniKoto. Check your connection."
            }
            is CatalogException.Unavailable -> {
                PlaybackAvailabilityStatus.Unavailable to "AniKoto catalog data is currently unavailable."
            }
            is CatalogException.Unauthorized -> {
                PlaybackAvailabilityStatus.Unavailable to "AniKoto access was rejected."
            }
            is CatalogException.InvalidResponse -> {
                PlaybackAvailabilityStatus.RetryableError to "Received an unexpected response from AniKoto."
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
