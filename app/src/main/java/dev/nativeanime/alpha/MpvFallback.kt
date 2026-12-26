package dev.nativeanime.alpha

import android.net.Uri
import android.util.Log
import androidx.media3.common.PlaybackException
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
 * - Calling [isAvailable] never throws [UnsatisfiedLinkError] into Compose or Media3.
 * - Full native libmpv playback activates only when the reviewed LGPL `mpv_still`
 *   JNI library is packaged for the current ABI.
 */
internal object MpvEngineBridge {
    private const val TAG = "StillMpv"
    private const val LIBRARY_NAME = "mpv_still"

    private val probed = AtomicBoolean(false)

    @Volatile
    private var loaded: Boolean = false

    val isAvailable: Boolean
        get() {
            if (!probed.get()) {
                probe()
            }
            return loaded
        }

    fun probe(): Boolean {
        if (probed.compareAndSet(false, true)) {
            loaded = try {
                System.loadLibrary(LIBRARY_NAME)
                true
            } catch (_: UnsatisfiedLinkError) {
                Log.i(TAG, "Optional native libmpv library not packaged; staying on Media3.")
                false
            } catch (error: SecurityException) {
                Log.w(TAG, "Blocked loading optional libmpv library", error)
                false
            }
        }
        return loaded
    }

    /**
     * Checks whether [uri] is eligible for the libmpv transport policy in PLAN.md §7:
     * local QA fixtures and authorized direct HTTPS media only.
     */
    fun isUriEligible(uri: Uri): Boolean {
        val scheme = uri.scheme?.lowercase() ?: return false
        return scheme == "https" || scheme == "asset" || scheme == "file" || scheme == "content"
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
    ): Boolean {
        if (currentEngine != PlayerEngineKind.Media3) return false
        if (alreadyAttempted) return false
        if (!MpvEngineBridge.isUriEligible(uri)) return false
        val decoderOrFormatError = when (errorCode) {
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
            PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED,
            -> true
            else -> false
        }
        return decoderOrFormatError && MpvEngineBridge.isAvailable
    }
}
