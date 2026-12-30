package dev.nativeanime.alpha

import android.os.SystemClock
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import okhttp3.Response

internal object SubtitleProbes {
    // Shared across sessions. A replacement episode cancels both queued and running probes.
    private val permits = Semaphore(3)
    private val client by lazy {
        playbackHttpClient.newBuilder()
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(4, TimeUnit.SECONDS)
            .callTimeout(5, TimeUnit.SECONDS)
            .addNetworkInterceptor { chain ->
                val request = chain.request()
                if (!request.url.isHttps) throw IOException("Subtitle probes require HTTPS")
                val scope = request.tag(ProbeScope::class.java)!!
                val builder = request.newBuilder()
                scope.headers.keys.forEach { builder.removeHeader(it) }
                // Inject headers for each hop. Redirects cannot inherit headers from a prior hop.
                if (sameOrigin(request.url, scope.subtitle)) {
                    scope.headers.forEach { (name, value) -> builder.header(name, value) }
                }
                chain.proceed(builder.build())
            }
            .build()
    }

    private data class ProbeScope(val subtitle: HttpUrl, val headers: Map<String, String>)
    private data class CachedFormat(val mime: String, val until: Long)
    private val cache = LinkedHashMap<ProbeScope, CachedFormat>(64, 0.75f, true)

    data class Batch(
        val formats: List<SubtitleResolution>,
        val requests: Int,
        val cacheHits: Int,
    )

    suspend fun resolve(
        tracks: List<ExternalPlaybackSubtitle>,
        episode: PlayableEpisode,
        preferredLanguage: String?,
        textDisabled: Boolean,
        autoSelectAss: Boolean = false,
    ): Batch {
        val preferred = SubtitlePolicy.selectPreferredIndex(
            tracks,
            preferredLanguage,
            textDisabled,
            autoSelectAss = autoSelectAss,
        )
        val language = preferred?.let { SubtitlePolicy.normalizeLanguage(tracks[it].language) }
        val ordered = tracks.indices.sortedBy { index ->
            val track = tracks[index]
            when {
                index == preferred -> 0
                !textDisabled && SubtitlePolicy.classifyRole(track.label, track.language) == SubtitleTrackRole.Forced &&
                    (language == null || SubtitlePolicy.normalizeLanguage(track.language) == language) -> 1
                else -> 2
            }
        }
        val formats = tracks.map { track ->
            SubtitlePolicy.resolveMimeType(track.format, track.uri.lastPathSegment ?: track.uri.path)
        }
        val pending = ordered.mapNotNull { index ->
            if (formats[index].mimeType != null) null
            else probeScope(tracks[index], episode)?.let { index to it }
        }.toMap()
        val scopes = pending.values.distinct()
        val requests = AtomicInteger()
        val cacheHits = AtomicInteger()
        fun fromCache(scope: ProbeScope) = cached(scope)?.also { cacheHits.incrementAndGet() }
        val byScope = scopes.mapNotNull { scope -> fromCache(scope)?.let { scope to it } }.toMap()
        val missing = scopes.filterNot { it in byScope }
        val probes = runOrderedSubtitleTasks(missing, permits) { scope ->
            fromCache(scope) ?: probe(scope).also { requests.incrementAndGet() }
        }
        val resolved = byScope + missing.zip(probes)
        return Batch(
            formats = formats.mapIndexed { index, original -> pending[index]?.let(resolved::get) ?: original },
            requests = requests.get(),
            cacheHits = cacheHits.get(),
        )
    }

    private fun sameOrigin(left: HttpUrl, right: HttpUrl): Boolean =
        PlaybackHeaderPolicy.isSameOrigin(left.scheme, left.host, left.port, right.scheme, right.host, right.port)

    private fun probeScope(track: ExternalPlaybackSubtitle, episode: PlayableEpisode): ProbeScope? {
        val target = track.uri.toString().toHttpUrlOrNull()?.takeIf(HttpUrl::isHttps) ?: return null
        val media = episode.uri.toString().toHttpUrlOrNull()
        val headers = if (media == null) emptyMap() else PlaybackHeaderPolicy.sanitizeHeaders(episode.headers)
            .filter { (name, value) ->
                PlaybackHeaderPolicy.shouldAttachHeader(
                    name, value, target.scheme, target.host, target.port,
                    media.scheme, media.host, media.port, isExternalSubtitle = true,
                )
            }
        return ProbeScope(target, headers)
    }

    private fun cached(scope: ProbeScope): SubtitleResolution? = synchronized(cache) {
        cache[scope]?.takeIf { it.until > SystemClock.elapsedRealtime() }
            ?.let { SubtitleResolution(it.mime, "probe-cache") }
    }

    private suspend fun probe(scope: ProbeScope): SubtitleResolution = suspendCancellableCoroutine { continuation ->
        val request = Request.Builder().url(scope.subtitle).header("Range", "bytes=0-511")
            .tag(ProbeScope::class.java, scope).build()
        val call = client.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                continuation.resume(SubtitleResolution(null, "probe-error"))
            }

            override fun onResponse(call: Call, response: Response) {
                val result = try {
                    response.use {
                        if (!it.isSuccessful) return@use SubtitleResolution(null, "probe-http-${it.code}")
                        val type = it.header("Content-Type")
                        val declared = SubtitlePolicy.resolveMimeType(contentType = type)
                        val resolution = if (declared.mimeType != null) declared else {
                            val source = it.body?.source()
                            source?.request(512)
                            val available = source?.buffer?.size?.coerceAtMost(512) ?: 0L
                            SubtitlePolicy.resolveMimeType(contentPrefix = source?.readUtf8(available))
                        }
                        if (!call.isCanceled() && !it.cacheControl.noStore) resolution.mimeType?.let { mime ->
                            synchronized(cache) {
                                cache[scope] = CachedFormat(mime, SystemClock.elapsedRealtime() + 300_000)
                                while (cache.size > 64) cache.remove(cache.keys.first())
                            }
                        }
                        resolution.copy(source = "probe-${resolution.source}")
                    }
                } catch (_: IOException) {
                    SubtitleResolution(null, "probe-error")
                }
                continuation.resume(result)
            }
        })
    }
}

internal suspend fun <T, R> runOrderedSubtitleTasks(
    items: List<T>,
    permits: Semaphore,
    task: suspend (T) -> R,
): List<R> = coroutineScope {
    val batchContext = coroutineContext
    items.map { item ->
        async {
            permits.withPermit {
                // A sibling can release its permit before cancellation reaches this child.
                batchContext.ensureActive()
                ensureActive()
                task(item)
            }
        }
    }.awaitAll()
}
