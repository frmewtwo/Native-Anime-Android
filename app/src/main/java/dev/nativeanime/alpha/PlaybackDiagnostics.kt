package dev.nativeanime.alpha

import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import java.util.Locale

internal data class MpvSafeHeaderProperties(
    val userAgent: String? = null,
    val referrer: String? = null,
    val extraHeaderFields: String = "",
)

/**
 * Pure, JVM-testable HTTP header security and source-expiration policy shared by
 * Media3 and libmpv transports.
 */
internal object PlaybackHeaderPolicy {
    private val httpHeaderName = Regex("[!#$%&'*+.^_`|~0-9A-Za-z-]+")

    private val forbiddenTransportHeaders = setOf(
        "host",
        "connection",
        "content-length",
        "transfer-encoding",
        "proxy-authorization",
        "range",
    )

    private val exactSensitiveHeaders = setOf(
        "authorization",
        "proxy-authorization",
        "cookie",
        "set-cookie",
        "x-api-key",
        "x-auth-token",
        "x-access-token",
        "x-csrf-token",
        "x-xsrf-token",
        "x-session-token",
    )

    private val sensitiveNameTokens = listOf(
        "auth",
        "token",
        "cookie",
        "secret",
        "api-key",
        "apikey",
        "session",
        "credential",
    )

    /**
     * Non-credential playback context headers that may be forwarded on HTTPS
     * cross-origin media manifest/segment/redirect requests when authorized by
     * the source contract.
     */
    private val safeCrossOriginPlaybackHeaders = setOf(
        "referer",
        "origin",
        "user-agent",
        "accept",
        "accept-language",
    )

    fun isForbiddenTransportHeader(name: String): Boolean =
        name.trim().lowercase(Locale.US) in forbiddenTransportHeaders

    fun isSensitiveHeader(name: String): Boolean {
        val lower = name.trim().lowercase(Locale.US)
        if (lower in exactSensitiveHeaders) return true
        return sensitiveNameTokens.any { lower.contains(it) }
    }

    fun isSafeCrossOriginPlaybackHeader(name: String): Boolean =
        name.trim().lowercase(Locale.US) in safeCrossOriginPlaybackHeaders

    fun isValidHeaderPair(name: String, value: String): Boolean {
        val trimmedName = name.trim()
        if (trimmedName.isEmpty() || !trimmedName.matches(httpHeaderName)) return false
        if (isForbiddenTransportHeader(trimmedName)) return false
        if (value.any { it.code !in 32..126 && it != '\t' }) return false
        return true
    }

    fun sanitizeHeaders(headers: Map<String, String>): Map<String, String> =
        headers.entries
            .filter { (k, v) -> isValidHeaderPair(k, v) }
            .associate { (k, v) -> k.trim() to v.trim() }

    /**
     * Returns true when [headers] contain sensitive/origin-scoped credentials or
     * non-allowlisted custom headers that libmpv cannot strictly scope to the
     * original media origin across redirects/segments/subtitles.
     */
    fun requiresOriginScopedClient(headers: Map<String, String>): Boolean =
        sanitizeHeaders(headers).keys.any { name ->
            isSensitiveHeader(name) || !isSafeCrossOriginPlaybackHeader(name)
        }

    fun isSameOrigin(
        requestScheme: String,
        requestHost: String,
        requestPort: Int,
        mediaScheme: String,
        mediaHost: String,
        mediaPort: Int,
    ): Boolean = requestScheme.equals(mediaScheme, ignoreCase = true) &&
        requestHost.equals(mediaHost, ignoreCase = true) &&
        requestPort == mediaPort

    /**
     * Decides whether a single authorized header may be attached to an outgoing request.
     *
     * Rules:
     * 1. Never attach invalid or forbidden transport headers.
     * 2. Never forward headers over cleartext HTTP when the media origin is HTTPS.
     * 3. Same-origin requests receive all valid authorized headers.
     * 4. Cross-origin requests NEVER receive sensitive/credential headers.
     * 5. Cross-origin external subtitle requests receive no media headers.
     * 6. Cross-origin HTTPS media/segment/redirect requests may receive only
     *    non-credential playback context headers (Referer, Origin, User-Agent, Accept, Accept-Language).
     */
    fun shouldAttachHeader(
        headerName: String,
        headerValue: String,
        requestScheme: String,
        requestHost: String,
        requestPort: Int,
        mediaScheme: String,
        mediaHost: String,
        mediaPort: Int,
        isExternalSubtitle: Boolean = false,
        isAuthorizedSubtitleHeader: Boolean = false,
    ): Boolean {
        if (!isValidHeaderPair(headerName, headerValue)) return false
        if (mediaScheme.equals("https", ignoreCase = true) &&
            !requestScheme.equals("https", ignoreCase = true)
        ) {
            return false
        }
        val sameOrigin = isSameOrigin(
            requestScheme, requestHost, requestPort,
            mediaScheme, mediaHost, mediaPort,
        )
        if (sameOrigin) return true
        if (isExternalSubtitle) {
            return isAuthorizedSubtitleHeader &&
                !isSensitiveHeader(headerName) &&
                requestScheme.equals("https", ignoreCase = true) &&
                isSafeCrossOriginPlaybackHeader(headerName)
        }
        if (isSensitiveHeader(headerName)) return false
        return requestScheme.equals("https", ignoreCase = true) &&
            isSafeCrossOriginPlaybackHeader(headerName)
    }

    /**
     * Extracts libmpv-safe header properties using dedicated `user-agent` and
     * `referrer` properties (avoiding comma-splitting bugs) and omitting all
     * sensitive or non-allowlisted headers.
     */
    fun mpvSafeHeaderProperties(headers: Map<String, String>): MpvSafeHeaderProperties {
        val clean = sanitizeHeaders(headers)
        var userAgent: String? = null
        var referrer: String? = null
        val extras = ArrayList<String>()
        for ((name, value) in clean) {
            if (isSensitiveHeader(name) || !isSafeCrossOriginPlaybackHeader(name)) continue
            when (name.lowercase(Locale.US)) {
                "user-agent" -> userAgent = value
                "referer" -> referrer = value
                else -> {
                    // mpv http-header-fields is comma-delimited; skip values containing commas.
                    if (',' !in value) {
                        extras += "$name: $value"
                    }
                }
            }
        }
        return MpvSafeHeaderProperties(
            userAgent = userAgent,
            referrer = referrer,
            extraHeaderFields = extras.joinToString(","),
        )
    }

    fun isSourceExpired(
        expiresAtMs: ULong?,
        nowMs: Long = System.currentTimeMillis(),
        skewMs: Long = 0L,
    ): Boolean {
        val exp = expiresAtMs ?: return false
        val effectiveNow = nowMs.coerceAtLeast(0L).toULong() + skewMs.coerceAtLeast(0L).toULong()
        return exp <= effectiveNow
    }
}

internal fun isPrefetchedSourceFresh(
    expiresAtMs: ULong?,
    ageMs: Long,
    requiredValidityMs: Long = 0,
    wallNowMs: Long = System.currentTimeMillis(),
): Boolean {
    if (ageMs < 0L || ageMs >= 120_000L) return false
    return if (expiresAtMs == null) {
        ageMs + requiredValidityMs.coerceIn(0L, 120_000L) < 15_000L
    } else {
        !PlaybackHeaderPolicy.isSourceExpired(expiresAtMs, wallNowMs, requiredValidityMs)
    }
}

internal data class PlaybackDiagnosticEvent(
    val timestampMs: Long,
    val stage: String,
    val resourceType: String,
    val httpStatus: Int? = null,
    val redactedUrl: String? = null,
    val crossOrigin: Boolean = false,
    val detail: String = "",
)

/**
 * Thread-safe bounded ring buffer holding redacted playback transport diagnostics.
 * Never stores query strings, tokens, cookies, Authorization headers, or refresh tokens.
 */
internal class PlaybackDiagnosticBuffer(private val maxEntries: Int = 20) {
    private val events = ArrayDeque<PlaybackDiagnosticEvent>(maxEntries)

    @Synchronized
    fun clear() {
        events.clear()
    }

    @Synchronized
    fun record(event: PlaybackDiagnosticEvent) {
        if (events.size >= maxEntries) events.removeFirst()
        events.addLast(event)
    }

    @Synchronized
    fun snapshot(): List<PlaybackDiagnosticEvent> = events.toList()

    fun formatReport(
        engine: PlayerEngineKind,
        errorKind: PlayerErrorKind,
        errorCodeName: String? = null,
        httpStatus: Int? = null,
        message: String? = null,
        providerId: String? = null,
        sourceExpiresAtMs: ULong? = null,
        canRefresh: Boolean? = null,
    ): String {
        val recorded = snapshot()
        return buildString {
            appendLine("STILL Playback Diagnostics (redacted)")
            appendLine("engine=${engine.name}")
            appendLine("errorKind=${errorKind.name}")
            if (!errorCodeName.isNullOrBlank()) appendLine("errorCode=$errorCodeName")
            if (httpStatus != null) appendLine("httpStatus=$httpStatus")
            if (!providerId.isNullOrBlank()) appendLine("provider=$providerId")
            if (sourceExpiresAtMs != null) {
                val expired = PlaybackHeaderPolicy.isSourceExpired(sourceExpiresAtMs)
                appendLine("sourceExpired=$expired")
            }
            if (canRefresh != null) appendLine("canRefresh=$canRefresh")
            if (!message.isNullOrBlank()) appendLine("message=${redactText(message)}")
            if (recorded.isNotEmpty()) {
                appendLine("events:")
                for (ev in recorded) {
                    append("- ")
                    append(ev.stage)
                    append(" type=").append(ev.resourceType)
                    if (ev.httpStatus != null) append(" status=").append(ev.httpStatus)
                    if (ev.crossOrigin) append(" crossOrigin=true")
                    if (!ev.redactedUrl.isNullOrBlank()) append(" url=").append(ev.redactedUrl)
                    if (ev.detail.isNotBlank()) append(" detail=").append(redactText(ev.detail))
                    appendLine()
                }
            }
        }.trimEnd()
    }

    companion object {
        private val tokenSegmentRegex = Regex("^[A-Za-z0-9._-]{24,}$")
        private val bearerRegex = Regex("(?i)(bearer\\s+)[A-Za-z0-9._~+/=-]+")
        private val secretHeaderRegex = Regex("(?i)(authorization|cookie|proxy-authorization|x-api-key|x-auth-token)\\s*[:=]\\s*[^\\s,;]+")
        private val querySecretRegex = Regex("(?i)([?&](?:token|sig|signature|key|auth|expires|policy|hdnts|cookie)=)[^&\\s]+")

        @androidx.annotation.OptIn(UnstableApi::class)
        fun classifyResourceType(dataType: Int, trackType: Int): String = when {
            trackType == C.TRACK_TYPE_TEXT -> "subtitle"
            dataType == C.DATA_TYPE_MANIFEST -> "manifest"
            dataType == C.DATA_TYPE_MEDIA_INITIALIZATION -> "init-segment"
            dataType == C.DATA_TYPE_MEDIA -> "segment"
            dataType == C.DATA_TYPE_DRM -> "drm"
            dataType == C.DATA_TYPE_MEDIA_PROGRESSIVE_LIVE -> "media"
            else -> "other"
        }

        /**
         * Strips userinfo, query parameters, fragments, and token-like path segments.
         */
        fun redactUrl(rawUrl: String?): String {
            val trimmed = rawUrl?.trim().orEmpty()
            if (trimmed.isEmpty()) return ""
            val withoutFragment = trimmed.substringBefore('#')
            val withoutQuery = withoutFragment.substringBefore('?')
            val schemeSep = withoutQuery.indexOf("://")
            if (schemeSep <= 0) return redactText(withoutQuery)
            val scheme = withoutQuery.substring(0, schemeSep).lowercase(Locale.US)
            val rest = withoutQuery.substring(schemeSep + 3)
            val slashIdx = rest.indexOf('/')
            val rawAuthority = if (slashIdx >= 0) rest.substring(0, slashIdx) else rest
            val authority = rawAuthority.substringAfter('@')
            val rawPath = if (slashIdx >= 0) rest.substring(slashIdx) else ""
            val safePath = rawPath.split('/').joinToString("/") { segment ->
                if (segment.length >= 24 && tokenSegmentRegex.matches(segment) &&
                    segment.any(Char::isDigit) && segment.any(Char::isLetter)
                ) {
                    "<redacted>"
                } else {
                    segment
                }
            }
            val querySuffix = if ('?' in withoutFragment) "?<redacted>" else ""
            return "$scheme://$authority$safePath$querySuffix"
        }

        fun redactText(input: String): String = input
            .replace(bearerRegex, "$1<redacted>")
            .replace(secretHeaderRegex, "$1: <redacted>")
            .replace(querySecretRegex, "$1<redacted>")
            .take(300)
    }
}
