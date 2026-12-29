package dev.nativeanime.alpha

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.mutableStateMapOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import uniffi.native_anime_core.CatalogException
import uniffi.native_anime_core.TitleLogoResult
import uniffi.native_anime_core.loadTitleLogo

internal enum class TitleArtworkMode(val key: String, val label: String) {
    TextOnly("text", "Text only"),
    WhereverAppropriate("wherever_appropriate", "Automatic"),
    HomeAndDetails("home_details", "Heroes only");

    fun usesLogo(surface: TitleArtworkSurface): Boolean = when (this) {
            TextOnly -> false
            WhereverAppropriate -> surface != TitleArtworkSurface.Compact
            HomeAndDetails -> surface == TitleArtworkSurface.Hero
    }

    fun logoFor(surface: TitleArtworkSurface, verifiedLogo: String?): String? =
        verifiedLogo?.takeIf { usesLogo(surface) && it.isNotBlank() }
}

internal enum class TitleArtworkSurface { Hero, Featured, Compact }

internal enum class HeroArtworkKind { TmdbBackdrop, AniListBanner, TmdbPoster, AniListCover }

internal data class HeroArtworkCandidate(val kind: HeroArtworkKind, val url: String)

internal fun heroArtworkCandidates(
    backdrop: String?, banner: String?, poster: String?, cover: String?,
): List<HeroArtworkCandidate> = listOf(
    HeroArtworkKind.TmdbBackdrop to backdrop,
    HeroArtworkKind.AniListBanner to banner,
    HeroArtworkKind.TmdbPoster to poster,
    HeroArtworkKind.AniListCover to cover,
).mapNotNull { (kind, url) ->
    url?.takeIf { it.startsWith("https://") }?.let { HeroArtworkCandidate(kind, it) }
}.distinctBy(HeroArtworkCandidate::url)

/**
 * Validates that a candidate logo URL is a genuine transparent title-logo asset
 * (SVG/PNG/WebP over HTTPS) and not an ordinary poster, cover, banner, backdrop, or episode still.
 */
internal fun isLikelyTitleLogoUrl(
    url: String?,
    excludedSeriesUrls: Collection<String> = emptyList(),
): Boolean {
    val clean = url?.trim()?.takeIf { it.startsWith("https://") } ?: return false
    if (excludedSeriesUrls.any { it.equals(clean, ignoreCase = true) }) return false
    val path = clean.substringBefore('?').substringBefore('#').lowercase(java.util.Locale.US)
    if (path.contains("/poster/") || path.contains("/cover/") || path.contains("/banner/") ||
        path.contains("/backdrop/") || path.contains("/episode/") || path.contains("cover/large") ||
        path.contains("cover/medium") || path.contains("cover/extra")
    ) {
        return false
    }
    return path.endsWith(".svg") || path.endsWith(".png") || path.endsWith(".webp")
}

internal val LocalTitleLogos = compositionLocalOf<TitleLogoRepository?> { null }

internal class TitleLogoRepository(
    private val token: String,
    private val credentialScope: String,
    private val scope: CoroutineScope,
    private val onUnauthorized: () -> Unit,
) {
    private data class Entry(val url: String?, val expires: Long, val retry: Boolean = false)
    private class Request(val result: Deferred<Entry>, var readers: Int = 0)

    private val entries = mutableStateMapOf<UInt, Entry>()
    private val inFlight = mutableMapOf<UInt, Request>()
    private val slots = Semaphore(2)
    private fun now() = android.os.SystemClock.elapsedRealtime()

    fun close() {
        inFlight.values.forEach { it.result.cancel() }
        inFlight.clear()
        entries.clear()
    }

    @Composable
    fun visible(animeId: Long): String? {
        if (animeId !in 1L..UInt.MAX_VALUE.toLong()) return null
        val id = animeId.toUInt()
        LaunchedEffect(this, id) {
            val result = lookup(id)
            if (result.retry) {
                delay((result.expires - now()).coerceAtLeast(0))
                lookup(id)
            }
        }
        return entries[id]?.takeIf { it.expires > now() }?.url
    }

    private suspend fun lookup(id: UInt): Entry {
        entries[id]?.takeIf { it.expires > now() }?.let { return it }
        val request = inFlight.getOrPut(id) {
            Request(scope.async(start = CoroutineStart.LAZY) {
                val entry = slots.withPermit {
                    try {
                        val result = withContext(Dispatchers.IO) { loadTitleLogo(id, token, credentialScope) }
                        android.util.Log.d("StillTitleLogo", "lookup: ${result.javaClass.simpleName}")
                        when (result) {
                            is TitleLogoResult.Available -> Entry(result.url, now() + 3_600_000L)
                            else -> Entry(null, now() + 1_800_000L)
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: CatalogException) {
                        val retry = error is CatalogException.Offline ||
                            error is CatalogException.RateLimited || error is CatalogException.Unavailable
                        if (error is CatalogException.Unauthorized && token.isNotBlank()) onUnauthorized()
                        android.util.Log.d("StillTitleLogo", "lookup failed: ${error.javaClass.simpleName}")
                        val backoff = if (error is CatalogException.RateLimited) 120_000L else 30_000L
                        Entry(null, now() + backoff, retry)
                    }
                }
                if (entries.size >= 64 && id !in entries) entries.keys.firstOrNull()?.let(entries::remove)
                entries[id] = entry
                entry
            })
        }
        request.readers++
        try {
            return request.result.await()
        } finally {
            if (--request.readers == 0 && inFlight[id] === request) {
                inFlight.remove(id)
                request.result.cancel()
            }
        }
    }
}
