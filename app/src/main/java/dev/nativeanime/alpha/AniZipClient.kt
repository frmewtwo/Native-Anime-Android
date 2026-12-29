package dev.nativeanime.alpha

import android.content.Context
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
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
)

/**
 * Single-flight, non-fabricating AniZip metadata enrichment client.
 * Stores enriched episode titles/thumbnails/absolute numbering in StillDatabase (WAL).
 * Never creates playable episodes that a provider did not return.
 */
internal object AniZipClient {
    private const val TIMEOUT_MS = 6_000
    private const val CACHE_MAX_AGE_MS = 24 * 60 * 60 * 1_000L
    private val inFlight = ConcurrentHashMap<Long, CompletableDeferred<AniZipMapping?>>()

    suspend fun fetchMapping(context: Context, anilistId: Long): AniZipMapping? = withContext(Dispatchers.IO) {
        if (anilistId <= 0L) return@withContext null
        val db = StillDatabase.get(context)
        db.readAniZipMetadata(anilistId, System.currentTimeMillis() - CACHE_MAX_AGE_MS)?.let { cached ->
            return@withContext parseMappingJson(anilistId, cached)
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
            }
            deferred.complete(parsed)
            parsed
        } catch (_: Exception) {
            deferred.complete(null)
            null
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
        if (episodesObj != null) {
            val keys = episodesObj.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val epNum = key.toIntOrNull() ?: continue
                val row = episodesObj.optJSONObject(key) ?: continue
                val seasonNum = row.optInt("seasonNumber", -1)
                if (!shouldIncludeEpisode(epNum, seasonNum)) continue // Ignore specials / season 0.

                val titleObj = row.optJSONObject("title")
                val title = titleObj?.optString("en")?.takeIf(String::isNotBlank)
                    ?: titleObj?.optString("x-jat")?.takeIf(String::isNotBlank)
                    ?: row.optString("title").takeIf(String::isNotBlank)
                val absNum = row.optInt("absoluteEpisodeNumber", -1).takeIf { it > 0 }
                val image = row.optString("image").takeIf { it.startsWith("https://") }
                val overview = row.optString("overview").takeIf(String::isNotBlank)
                val runtime = row.optInt("runtime", -1).takeIf { it > 0 }

                episodes[epNum] = AniZipEpisodeMeta(
                    number = epNum,
                    absoluteEpisodeNumber = absNum,
                    title = title,
                    image = image,
                    overview = overview,
                    runtimeMinutes = runtime,
                )
            }
        }
        AniZipMapping(
            anilistId = anilistId,
            malId = malId,
            tvdbId = tvdbId,
            tmdbId = tmdbId,
            episodes = episodes,
        )
    }.getOrNull()
}
