package dev.nativeanime.alpha

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.MutableLongState
import java.util.Locale

internal val PLAYBACK_SPEEDS = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f)
internal const val MIN_PLAYBACK_SPEED = 0.25f
internal const val MAX_PLAYBACK_SPEED = 4.0f

internal enum class PlayerFitMode(val label: String) {
    Fit("Fit"),
    Crop("Crop"),
    Stretch("Stretch"),
}

internal enum class PlayerTrackKind(val label: String) {
    Audio("Audio"),
    Text("Subtitles"),
}

@Immutable
internal data class PlayerTrackOption(
    val id: String,
    val kind: PlayerTrackKind,
    val label: String,
    val language: String?,
    val selected: Boolean,
    val subtitleRole: SubtitleTrackRole = SubtitleTrackRole.Standard,
    val isDefault: Boolean = false,
    val mimeType: String? = null,
    val isAss: Boolean = false,
)

internal enum class PlayerPlaybackState {
    Idle,
    Buffering,
    Ready,
    Ended,
}

@Immutable
internal data class SubtitleEngineAppliedState(
    val engine: PlayerEngineKind,
    val overrideMode: String,
    val fontFamily: String,
    val fontScale: Float,
    val colorHex: String,
    val outlineSize: Double,
    val shadowOffset: Double,
    val borderStyle: String,
    val backColorHex: String,
    val subPos: Int,
    val delayMs: Int,
    val verified: Boolean,
    val rejectedProperties: List<String> = emptyList(),
)

@Immutable
internal data class PlayerPlaybackSnapshot(
    val state: PlayerPlaybackState = PlayerPlaybackState.Idle,
    val isPlaying: Boolean = false,
    val firstFrameRendered: Boolean = false,
    val videoOutputReady: Boolean = false,
    val captionReceived: Boolean = false,
    val decoderName: String? = null,
    val errorMessage: String? = null,
    val durationMs: Long = 0L,
    val seekable: Boolean = false,
    val speed: Float = 1f,
    val tracks: List<PlayerTrackOption> = emptyList(),
    val textDisabled: Boolean = false,
    val engine: PlayerEngineKind = PlayerEngineKind.Media3,
    val fallbackAvailable: Boolean = false,
    val qualityOptions: List<PlayerQualityOption> = emptyList(),
    val activeQualityLabel: String? = null,
    val errorKind: PlayerErrorKind = PlayerErrorKind.None,
    val loadingStage: String? = null,
    val isFallbackEligible: Boolean = false,
    val playRequested: Boolean = false,
    val diagnosticReport: String? = null,
    val videoCodec: String? = null,
    val videoHeightPx: Int = 0,
    val subtitleEngineState: SubtitleEngineAppliedState? = null,
) {
    val audioTracks: List<PlayerTrackOption>
        get() = tracks.filter { it.kind == PlayerTrackKind.Audio }

    val textTracks: List<PlayerTrackOption>
        get() = tracks.filter { it.kind == PlayerTrackKind.Text }
}

internal enum class PlayerCenterState {
    Resolving, Preparing, Ready, Rebuffering, Error, Ended;

    val showsTransport: Boolean
        get() = this == Ready || this == Rebuffering || this == Ended
}

internal fun PlayerPlaybackSnapshot.centerState(): PlayerCenterState = when {
    errorMessage != null -> PlayerCenterState.Error
    state == PlayerPlaybackState.Ended -> PlayerCenterState.Ended
    !firstFrameRendered && !videoOutputReady -> {
        if (state == PlayerPlaybackState.Idle || loadingStage == "Finding source") {
            PlayerCenterState.Resolving
        } else {
            PlayerCenterState.Preparing
        }
    }
    state == PlayerPlaybackState.Buffering -> PlayerCenterState.Rebuffering
    else -> PlayerCenterState.Ready
}

/**
 * Engine-independent playback transport consumed by the shared player controls.
 *
 * [positionMs] is intentionally kept separate from [snapshot] so 4 Hz position polling
 * only recomposes the timeline/time readouts instead of the whole player overlay.
 */
internal interface PlayerTransport {
    val snapshot: PlayerPlaybackSnapshot
    val positionMs: MutableLongState
    val bufferedPositionMs: MutableLongState

    fun play()
    fun pause()
    fun togglePlayPause()
    fun seekTo(positionMs: Long)
    fun seekBy(deltaMs: Long)
    fun setSpeed(speed: Float)
    fun selectTrack(option: PlayerTrackOption)
    fun disableTextTracks()
    fun selectQuality(option: PlayerQualityOption)
    fun selectAutoQuality()
    fun retry()
}

internal fun sanitizePlaybackSpeed(speed: Float): Float {
    if (!speed.isFinite() || speed <= 0f) return 1f
    return speed.coerceIn(MIN_PLAYBACK_SPEED, MAX_PLAYBACK_SPEED)
}

internal fun clampSeekPosition(positionMs: Long, durationMs: Long): Long =
    if (durationMs > 0L) {
        positionMs.coerceIn(0L, durationMs)
    } else {
        positionMs.coerceAtLeast(0L)
    }

internal fun computeResumePosition(positionMs: Long, durationMs: Long, completed: Boolean): Long =
    uniffi.native_anime_core.playbackResumePosition(positionMs, durationMs, completed)

internal fun isValidStreamUri(uriString: String?): Boolean {
    val trimmed = uriString?.trim().orEmpty()
    if (trimmed.isEmpty()) return false
    val schemeEnd = trimmed.indexOf("://")
    if (schemeEnd <= 0) return false
    val scheme = trimmed.substring(0, schemeEnd).lowercase(Locale.US)
    val remainder = trimmed.substring(schemeEnd + 3)
    return when (scheme) {
        "https" -> {
            val authority = remainder.substringBefore('/').substringBefore('?').substringBefore('#')
            authority.isNotBlank() && !authority.contains('@')
        }
        "asset", "file", "content" -> remainder.isNotBlank()
        else -> false
    }
}

internal fun formatPlayerTime(positionMs: Long): String {
    val totalSeconds = positionMs.coerceAtLeast(0L) / 1000L
    val hours = totalSeconds / 3600L
    val minutes = (totalSeconds % 3600L) / 60L
    val seconds = totalSeconds % 60L
    return if (hours > 0L) {
        String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
    } else {
        String.format(Locale.US, "%d:%02d", minutes, seconds)
    }
}

internal fun formatPlaybackSpeed(speed: Float): String {
    val safe = sanitizePlaybackSpeed(speed)
    val label = when {
        safe == 0.5f -> "0.5"
        safe == 0.75f -> "0.75"
        safe == 1f -> "1"
        safe == 1.25f -> "1.25"
        safe == 1.5f -> "1.5"
        safe == 2f -> "2"
        else -> {
            val raw = safe.toString()
            if ('.' in raw) raw.trimEnd('0').trimEnd('.') else raw
        }
    }
    return "$label×"
}
