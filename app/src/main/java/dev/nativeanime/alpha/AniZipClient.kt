package dev.nativeanime.alpha

import android.content.Context
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

internal data class AniZipEpisodeMeta(
    val number: Int,
    val absoluteEpisodeNumber: Int?,
    val title: String?,
    val image: String?,
    val overview: String?,
    val runtimeMinutes: Int?,
)

internal data class AniZipMapping(
    val anilistId: Long,
    val malId: Int?,
    val tvdbId: Int?,
    val tmdbId: Int?,
    val episodes: Map<Int, AniZipEpisodeMeta>,
    val specials: Map<String, AniZipEpisodeMeta> = emptyMap(),
)

/**
 * Single-flight, non-fabricating AniZip metadata enrichment client.
 * Stores enriched episode titles/thumbnails/absolute numbering in memory LRU + StillDatabase (WAL).
 * Never creates playable episodes that a provider did not return.
 */
internal object AniZipClient {
    private const val TIMEOUT_MS = 6_000
    private const val CACHE_MAX_AGE_MS = 24 * 60 * 60 * 1_000L
    private const val MEMORY_CACHE_LIMIT = 64
    private data class CachedEntry(val mapping: AniZipMapping, val fresh: Boolean)
    private val inFlight = ConcurrentHashMap<Long, CompletableDeferred<AniZipMapping?>>()
    private val memoryLock = Any()
    private val memoryCache = object : LinkedHashMap<Long, CachedEntry>(MEMORY_CACHE_LIMIT, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, CachedEntry>?): Boolean =
            size > MEMORY_CACHE_LIMIT
    }

    fun getMemoryCached(anilistId: Long): AniZipMapping? =
        synchronized(memoryLock) { memoryCache[anilistId]?.mapping }

    private fun getFreshMemoryCached(anilistId: Long): AniZipMapping? =
        synchronized(memoryLock) { memoryCache[anilistId]?.takeIf { it.fresh }?.mapping }

    private fun putMemoryCached(anilistId: Long, mapping: AniZipMapping, fresh: Boolean) {
        synchronized(memoryLock) { memoryCache[anilistId] = CachedEntry(mapping, fresh) }
    }

    suspend fun readCachedMapping(
        context: Context,
        anilistId: Long,
        allowStale: Boolean = true,
    ): AniZipMapping? = withContext(Dispatchers.IO) {
        if (anilistId <= 0L) return@withContext null
        getFreshMemoryCached(anilistId)?.let { return@withContext it }
        if (allowStale) {
            getMemoryCached(anilistId)?.let { return@withContext it }
        }
        val db = StillDatabase.get(context)
        val freshCutoff = System.currentTimeMillis() - CACHE_MAX_AGE_MS
        db.readAniZipMetadata(anilistId, freshCutoff)?.let { cached ->
            parseMappingJson(anilistId, cached)?.let {
                putMemoryCached(anilistId, it, fresh = true)
                return@withContext it
            }
        }
        if (!allowStale) return@withContext null
        db.readAniZipMetadata(anilistId, 0L)?.let { cached ->
            parseMappingJson(anilistId, cached)?.also {
                putMemoryCached(anilistId, it, fresh = false)
            }
        }
    }

    suspend fun fetchMapping(context: Context, anilistId: Long): AniZipMapping? = withContext(Dispatchers.IO) {
        if (anilistId <= 0L) return@withContext null
        getFreshMemoryCached(anilistId)?.let { return@withContext it }
        val db = StillDatabase.get(context)
        val freshCutoff = System.currentTimeMillis() - CACHE_MAX_AGE_MS
        db.readAniZipMetadata(anilistId, freshCutoff)?.let { cached ->
            parseMappingJson(anilistId, cached)?.let {
                putMemoryCached(anilistId, it, fresh = true)
                return@withContext it
            }
        }

        val deferred = CompletableDeferred<AniZipMapping?>()
        val existing = inFlight.putIfAbsent(anilistId, deferred)
        if (existing != null) return@withContext existing.await()

        try {
            val url = URL("https://api.ani.zip/mappings?anilist_id=$anilistId")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = TIMEOUT_MS
                readTimeout = TIMEOUT_MS
                requestMethod = "GET"
                setRequestProperty("Accept", "application/json")
            }
            val body = try {
                if (conn.responseCode in 200..299) {
                    conn.inputStream.bufferedReader().use { it.readText() }
                } else {
                    null
                }
            } finally {
                conn.disconnect()
            }
            val parsed = body?.let { parseMappingJson(anilistId, it) }
            if (body != null && parsed != null) {
                db.writeAniZipMetadata(anilistId, System.currentTimeMillis(), body)
                putMemoryCached(anilistId, parsed, fresh = true)
                deferred.complete(parsed)
                parsed
            } else {
                // Offline/transient fallback: reuse any persisted stale mapping rather than losing episode art/titles.
                val stale = db.readAniZipMetadata(anilistId, 0L)?.let { parseMappingJson(anilistId, it) }
                if (stale != null) putMemoryCached(anilistId, stale, fresh = false)
                deferred.complete(stale)
                stale
            }
        } catch (_: Exception) {
            val stale = db.readAniZipMetadata(anilistId, 0L)?.let { parseMappingJson(anilistId, it) }
            if (stale != null) putMemoryCached(anilistId, stale, fresh = false)
            deferred.complete(stale)
            stale
        } finally {
            inFlight.remove(anilistId, deferred)
        }
    }

    internal fun shouldIncludeEpisode(epNum: Int, seasonNum: Int): Boolean =
        epNum > 0 && seasonNum != 0

    internal fun parseMappingJson(anilistId: Long, rawJson: String): AniZipMapping? = runCatching {
        val root = JSONObject(rawJson)
        val mappings = root.optJSONObject("mappings")
        val malId = mappings?.optInt("mal_id")?.takeIf { it > 0 }
        val tvdbId = mappings?.optInt("thetvdb_id")?.takeIf { it > 0 }
        val tmdbId = mappings?.optInt("themoviedb_id")?.takeIf { it > 0 }

        val episodesObj = root.optJSONObject("episodes")
        val episodes = LinkedHashMap<Int, AniZipEpisodeMeta>()
        val specials = LinkedHashMap<String, AniZipEpisodeMeta>()
        if (episodesObj != null) {
            val keys = episodesObj.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val row = episodesObj.optJSONObject(key) ?: continue
                val seasonNum = row.optInt("seasonNumber", -1)
                val titleObj = row.optJSONObject("title")
                val title = titleObj?.optString("en")?.trim()?.takeIf(String::isNotBlank)
                    ?: titleObj?.optString("x-jat")?.trim()?.takeIf(String::isNotBlank)
                    ?: row.optString("title").trim().takeIf { it.isNotBlank() && !it.startsWith("{") }
                val absNum = row.optInt("absoluteEpisodeNumber", -1).takeIf { it > 0 }
                val image = row.optString("image").trim().takeIf { it.startsWith("https://") }
                val overview = row.optString("overview").trim().takeIf(String::isNotBlank)
                val runtime = row.optInt("runtime", -1).takeIf { it > 0 }

                val epNum = key.toIntOrNull()
                if (epNum != null) {
                    if (!shouldIncludeEpisode(epNum, seasonNum)) continue // Keep regular episodes separate from specials / season 0.
                    episodes[epNum] = AniZipEpisodeMeta(
                        number = epNum,
                        absoluteEpisodeNumber = absNum,
                        title = title,
                        image = image,
                        overview = overview,
                        runtimeMinutes = runtime,
                    )
                } else {
                    val normalizedSpecial = key.trim().uppercase(Locale.US)
                    if (normalizedSpecial.startsWith("S") && normalizedSpecial.drop(1).toIntOrNull() != null) {
                        specials[normalizedSpecial] = AniZipEpisodeMeta(
                            number = normalizedSpecial.drop(1).toInt(),
                            absoluteEpisodeNumber = absNum,
                            title = title,
                            image = image,
                            overview = overview,
                            runtimeMinutes = runtime,
                        )
                    }
                }
            }
        }
        AniZipMapping(
            anilistId = anilistId,
            malId = malId,
            tvdbId = tvdbId,
            tmdbId = tmdbId,
            episodes = episodes,
            specials = specials,
        )
    }.getOrNull()
}

internal data class ParsedEpisodeKey(
    val animeId: Long?,
    val episodeNumber: Int?,
    val specialCode: String?,
    val isSpecial: Boolean,
    val providerEpisodeId: String?,
)

internal enum class EpisodeArtworkSource {
    AniZip,
    ProviderCatalog,
    TmdbEpisode,
    Backdrop,
    Poster,
    None,
}

internal data class ResolvedEpisodeArtwork(
    val url: String?,
    val isEpisodeSpecific: Boolean,
    val isLandscapeFallback: Boolean,
    val source: EpisodeArtworkSource,
)

internal data class ContinueWatchingLabels(
    val primaryTitle: String,
    val secondaryTitle: String,
    val supportingMeta: String,
    val badgeLabel: String?,
)

internal data class PlayerHeaderLabels(
    val primaryTitle: String,
    val secondaryTitle: String,
)

/**
 * Pure, JVM-testable resolution for canonical episode identity, artwork priority,
 * Continue Watching typography, and player header typography.
 */
internal object EpisodeDisplayResolver {
    private val genericEpisodePattern = Regex("""^(?:episode|ep\.?)\s*\d+$""", RegexOption.IGNORE_CASE)
    private val rawKeyPattern = Regex("""^al-\d+-ep-""", RegexOption.IGNORE_CASE)
    private val specialSuffixPattern = Regex("""^(?:s\d+|sp\d+|special|ova\d*|ona\d*)$""", RegexOption.IGNORE_CASE)

    fun parseEpisodeKey(episodeKey: String, animeId: Long?): ParsedEpisodeKey {
        val clean = episodeKey.trim()
        val id = animeId?.takeIf { it > 0L }
            ?: clean.removePrefix("al-").substringBefore("-ep-").toLongOrNull()?.takeIf { it > 0L }
        val prefix = id?.let { "al-$it-ep-" }
        if (prefix == null || !clean.startsWith(prefix)) {
            return ParsedEpisodeKey(id, null, null, isSpecial = false, providerEpisodeId = null)
        }
        val suffix = clean.removePrefix(prefix)
        val firstToken = suffix.substringBefore('-')
        val remainder = suffix.substringAfter('-', "").takeIf { it.isNotBlank() }
        val num = firstToken.toIntOrNull()
        if (num == null) {
            val normalized = firstToken.uppercase(Locale.US)
            val isSp = normalized.startsWith("S") && normalized.drop(1).toIntOrNull() != null
            return ParsedEpisodeKey(
                animeId = id,
                episodeNumber = null,
                specialCode = if (isSp) normalized else null,
                isSpecial = isSp,
                providerEpisodeId = remainder,
            )
        }
        val remUpper = remainder?.uppercase(Locale.US)
        val remIsSpecial = num == 0 || (remUpper != null && (
            specialSuffixPattern.matches(remUpper) ||
                remUpper.contains("-SP") ||
                remUpper.contains("SPECIAL") ||
                remUpper.contains("OVA")
            ))
        val specialCode = when {
            !remIsSpecial -> null
            remUpper != null && remUpper.startsWith("S") && remUpper.drop(1).toIntOrNull() != null -> remUpper
            else -> null
        }
        return ParsedEpisodeKey(
            animeId = id,
            episodeNumber = if (remIsSpecial) null else num.takeIf { it > 0 },
            specialCode = specialCode,
            isSpecial = remIsSpecial,
            providerEpisodeId = remainder,
        )
    }

    fun isGenericEpisodeTitle(
        raw: String?,
        animeTitle: String? = null,
        isMovie: Boolean = false,
    ): Boolean {
        val clean = raw?.trim().orEmpty()
        if (clean.isEmpty()) return true
        if (rawKeyPattern.containsMatchIn(clean)) return true
        if (genericEpisodePattern.matches(clean)) return true
        val lower = clean.lowercase(Locale.US)
        if (lower == "full" || lower == "full feature" || lower == "full movie" || lower == "movie") return true
        if (isMovie && (lower == "feature" || lower == "part 1")) return true
        if (!animeTitle.isNullOrBlank() && clean.equals(animeTitle.trim(), ignoreCase = true)) return true
        return false
    }

    fun findAniZipMeta(mapping: AniZipMapping?, parsed: ParsedEpisodeKey): AniZipEpisodeMeta? {
        if (mapping == null) return null
        return if (parsed.isSpecial) {
            parsed.specialCode?.let { mapping.specials[it.uppercase(Locale.US)] }
        } else {
            parsed.episodeNumber?.let { mapping.episodes[it] }
        }
    }

    /**
     * Strict priority:
     * 1. Canonical AniZip episode thumbnail
     * 2. Provider catalog episode thumbnail (matching exact episode key)
     * 3. Cached TMDB / reviewed episode still (for matching regular episode)
     * 4. Series backdrop / banner fallback
     * 5. Series poster fallback
     */
    fun resolveEpisodeArtwork(
        aniZipImageUrl: String?,
        providerEpisodeThumbUrl: String?,
        tmdbEpisodeStillUrl: String?,
        backdropUrl: String?,
        posterUrl: String?,
    ): ResolvedEpisodeArtwork {
        val seriesUrls = listOfNotNull(backdropUrl, posterUrl)
            .map { it.trim() }
            .filter { it.startsWith("https://") }
            .toSet()

        fun validEpisodeImage(raw: String?): String? =
            raw?.trim()
                ?.takeIf { it.startsWith("https://") && !seriesUrls.any { s -> s.equals(it, ignoreCase = true) } }

        validEpisodeImage(aniZipImageUrl)?.let {
            return ResolvedEpisodeArtwork(it, isEpisodeSpecific = true, isLandscapeFallback = false, source = EpisodeArtworkSource.AniZip)
        }
        validEpisodeImage(providerEpisodeThumbUrl)?.let {
            return ResolvedEpisodeArtwork(it, isEpisodeSpecific = true, isLandscapeFallback = false, source = EpisodeArtworkSource.ProviderCatalog)
        }
        validEpisodeImage(tmdbEpisodeStillUrl)?.let {
            return ResolvedEpisodeArtwork(it, isEpisodeSpecific = true, isLandscapeFallback = false, source = EpisodeArtworkSource.TmdbEpisode)
        }
        backdropUrl?.trim()?.takeIf { it.startsWith("https://") }?.let {
            return ResolvedEpisodeArtwork(it, isEpisodeSpecific = false, isLandscapeFallback = true, source = EpisodeArtworkSource.Backdrop)
        }
        posterUrl?.trim()?.takeIf { it.startsWith("https://") }?.let {
            return ResolvedEpisodeArtwork(it, isEpisodeSpecific = false, isLandscapeFallback = false, source = EpisodeArtworkSource.Poster)
        }
        return ResolvedEpisodeArtwork(null, isEpisodeSpecific = false, isLandscapeFallback = false, source = EpisodeArtworkSource.None)
    }

    fun formatRemainingTime(positionMs: Long, durationMs: Long): String {
        if (durationMs <= 0L) return "From ${formatPlayerTime(positionMs.coerceAtLeast(0L))}"
        val remainingMs = (durationMs - positionMs).coerceAtLeast(0L)
        if (remainingMs == 0L) return "Finished"
        if (remainingMs < 60_000L) return "< 1 min left"
        val totalMinutes = ((remainingMs + 30_000L) / 60_000L).coerceAtLeast(1L)
        val hours = totalMinutes / 60L
        val minutes = totalMinutes % 60L
        return when {
            hours > 0L && minutes > 0L -> "$hours hr $minutes min left"
            hours > 0L -> "$hours hr left"
            else -> "$totalMinutes min left"
        }
    }

    fun resolveContinueWatchingLabels(
        savedTitle: String,
        parsed: ParsedEpisodeKey,
        animeTitle: String?,
        aniZipMeta: AniZipEpisodeMeta?,
        providerEpisodeTitle: String?,
        positionMs: Long,
        durationMs: Long,
        isMovie: Boolean,
    ): ContinueWatchingLabels {
        val cleanAnime = animeTitle?.trim()?.takeIf { it.isNotBlank() }
        val cleanEpisode = listOf(aniZipMeta?.title, providerEpisodeTitle, savedTitle)
            .firstOrNull { !isGenericEpisodeTitle(it, animeTitle = cleanAnime, isMovie = isMovie) }
            ?.trim()

        val timeText = formatRemainingTime(positionMs, durationMs)
        val primary: String
        val secondary: String
        val supporting: String
        val badge: String?
        if (isMovie) {
            primary = cleanAnime ?: cleanEpisode ?: "Movie"
            secondary = if (cleanEpisode != null && !cleanEpisode.equals(primary, ignoreCase = true)) {
                cleanEpisode
            } else {
                "Movie"
            }
            supporting = timeText
            badge = "MOVIE"
        } else {
            primary = cleanEpisode
                ?: when {
                    parsed.isSpecial && parsed.specialCode != null -> "Special ${parsed.specialCode.removePrefix("S")}"
                    parsed.episodeNumber != null -> "Episode ${parsed.episodeNumber}"
                    else -> cleanAnime ?: "Episode"
                }
            secondary = cleanAnime ?: "Anime"
            supporting = when {
                parsed.isSpecial && parsed.specialCode != null -> "${parsed.specialCode} · $timeText"
                parsed.episodeNumber != null -> "E${parsed.episodeNumber} · $timeText"
                else -> timeText
            }
            badge = when {
                parsed.isSpecial && parsed.specialCode != null -> parsed.specialCode
                parsed.episodeNumber != null -> "EP ${parsed.episodeNumber}"
                else -> null
            }
        }
        return ContinueWatchingLabels(
            primaryTitle = primary,
            secondaryTitle = secondary,
            supportingMeta = supporting,
            badgeLabel = badge,
        )
    }

    fun resolvePlayerHeaderLabels(
        animeTitle: String,
        episodeNumber: Int,
        episodeTitle: String,
        totalEpisodes: Int,
        isMovie: Boolean,
    ): PlayerHeaderLabels {
        val cleanAnime = animeTitle.trim().takeIf { it.isNotBlank() }
        val cleanEpTitle = episodeTitle.trim()
            .takeIf { !isGenericEpisodeTitle(it, animeTitle = cleanAnime, isMovie = isMovie) }
        val primary = cleanAnime ?: cleanEpTitle ?: if (isMovie) "Movie" else "Episode $episodeNumber"
        val secondary = if (isMovie) {
            if (cleanEpTitle != null && !cleanEpTitle.equals(primary, ignoreCase = true)) {
                "Movie · $cleanEpTitle"
            } else {
                "Movie"
            }
        } else if (cleanEpTitle != null) {
            "Episode $episodeNumber · $cleanEpTitle"
        } else if (totalEpisodes > 1) {
            "Episode $episodeNumber of $totalEpisodes"
        } else {
            "Episode $episodeNumber"
        }
        return PlayerHeaderLabels(primaryTitle = primary, secondaryTitle = secondary)
    }
}
