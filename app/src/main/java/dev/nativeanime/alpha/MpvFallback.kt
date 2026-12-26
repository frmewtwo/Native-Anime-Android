package dev.nativeanime.alpha

import android.net.Uri
import android.util.Log
import androidx.annotation.Keep
import androidx.media3.common.PlaybackException
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

internal enum class PlayerEngineKind(val label: String) {
    Media3("Media3 ExoPlayer"),
    LibMpv("libmpv (compatibility)"),
}

/**
 * Lazy native bridge probe for the optional Phase 5 libmpv compatibility engine.
 *
 * Guarantees per PLAN.md §7 & §9:
 * - No libmpv shared library is loaded during startup or ordinary Media3 playback.
 * - Calling [isAvailable] or [isUserSelectable] never throws [UnsatisfiedLinkError] into Compose or Media3.
 * - Full native libmpv playback activates only when the reviewed LGPL `mpv_still`
 *   JNI library is packaged for the current ABI AND its JNI playback symbols resolve cleanly.
 */
internal object MpvEngineBridge {
    private const val TAG = "StillMpv"
    private const val LIBRARY_NAME = "mpv_still"

    private val probed = AtomicBoolean(false)

    @Volatile
    private var loaded: Boolean = false

    @Volatile
    private var symbolsVerified: Boolean = false

    val isAvailable: Boolean
        get() {
            if (!probed.get()) {
                probe()
            }
            return loaded && symbolsVerified
        }

    val isPlayable: Boolean
        get() = isAvailable

    val isUserSelectable: Boolean
        get() = isAvailable

    fun probe(): Boolean {
        if (probed.compareAndSet(false, true)) {
            val libraryLoaded = try {
                System.loadLibrary(LIBRARY_NAME)
                true
            } catch (_: UnsatisfiedLinkError) {
                logInfo("Optional native libmpv library not packaged; staying on Media3.")
                false
            } catch (error: SecurityException) {
                logWarn("Blocked loading optional libmpv library", error)
                false
            }
            val verified = if (libraryLoaded) {
                try {
                    nativeProtocolVersion() > 0 && nativeHasPlaybackSymbols()
                } catch (_: UnsatisfiedLinkError) {
                    logWarn("Native libmpv library loaded without required JNI playback symbols.", null)
                    false
                } catch (_: LinkageError) {
                    logWarn("Native libmpv JNI linkage check failed.", null)
                    false
                }
            } else {
                false
            }
            loaded = libraryLoaded
            symbolsVerified = verified
        }
        return loaded && symbolsVerified
    }

    @Keep
    @JvmStatic
    private external fun nativeProtocolVersion(): Int

    @Keep
    @JvmStatic
    private external fun nativeHasPlaybackSymbols(): Boolean

    /**
     * Checks whether [uri] is eligible for the libmpv transport policy in PLAN.md §7:
     * local QA fixtures and authorized direct HTTPS media only.
     */
    fun isUriEligible(uri: Uri): Boolean =
        isEligibleTarget(uri.scheme, uri.host, uri.path, uri.userInfo)

    internal fun isEligibleTarget(
        scheme: String?,
        host: String?,
        path: String?,
        userInfo: String? = null,
    ): Boolean {
        val normalized = scheme?.lowercase(Locale.US) ?: return false
        return when (normalized) {
            "https" -> !host.isNullOrBlank() && userInfo.isNullOrEmpty()
            "asset", "file", "content" -> !path.isNullOrBlank()
            else -> false
        }
    }

    private fun logInfo(message: String) {
        try {
            Log.i(TAG, message)
        } catch (_: RuntimeException) {
            // Android Log stub is unmocked under plain JVM unit tests.
        }
    }

    private fun logWarn(message: String, error: Throwable?) {
        try {
            if (error != null) Log.w(TAG, message, error) else Log.w(TAG, message)
        } catch (_: RuntimeException) {
            // Android Log stub is unmocked under plain JVM unit tests.
        }
    }
}

/**
 * Decides whether a Media3 failure qualifies for a single compatibility fallback to libmpv.
 *
 * Never triggers an automatic loop and excludes DRM, access-denied, TLS, and network errors.
 */
internal object MpvFallbackPolicy {
    fun shouldOfferFallback(
        currentEngine: PlayerEngineKind,
        alreadyAttempted: Boolean,
        errorCode: Int,
        uri: Uri,
    ): Boolean = shouldOfferFallbackForTarget(
        currentEngine = currentEngine,
        alreadyAttempted = alreadyAttempted,
        errorCode = errorCode,
        scheme = uri.scheme,
        host = uri.host,
        path = uri.path,
        userInfo = uri.userInfo,
        bridgeAvailable = MpvEngineBridge.isAvailable,
    )

    internal fun isDecoderOrFormatError(errorCode: Int): Boolean = when (errorCode) {
        PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
        PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED,
        -> true
        else -> false
    }

    internal fun shouldOfferFallbackForTarget(
        currentEngine: PlayerEngineKind,
        alreadyAttempted: Boolean,
        errorCode: Int,
        scheme: String?,
        host: String?,
        path: String?,
        userInfo: String? = null,
        bridgeAvailable: Boolean,
    ): Boolean {
        if (!bridgeAvailable) return false
        if (currentEngine != PlayerEngineKind.Media3) return false
        if (alreadyAttempted) return false
        if (!MpvEngineBridge.isEligibleTarget(scheme, host, path, userInfo)) return false
        return isDecoderOrFormatError(errorCode)
    }
}
