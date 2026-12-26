package dev.nativeanime.alpha

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.MutableLongState
import java.util.Locale

internal val PLAYBACK_SPEEDS = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f)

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
)

internal enum class PlayerPlaybackState {
    Idle,
    Buffering,
    Ready,
    Ended,
}

@Immutable
internal data class PlayerPlaybackSnapshot(
    val state: PlayerPlaybackState = PlayerPlaybackState.Idle,
    val isPlaying: Boolean = false,
    val firstFrameRendered: Boolean = false,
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
) {
    val audioTracks: List<PlayerTrackOption>
        get() = tracks.filter { it.kind == PlayerTrackKind.Audio }

    val textTracks: List<PlayerTrackOption>
        get() = tracks.filter { it.kind == PlayerTrackKind.Text }
}

/**
 * Engine-independent playback transport consumed by the shared Alpha 09 player controls.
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
    fun retry()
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
    val label = when {
        speed == 0.5f -> "0.5"
        speed == 0.75f -> "0.75"
        speed == 1f -> "1"
        speed == 1.25f -> "1.25"
        speed == 1.5f -> "1.5"
        speed == 2f -> "2"
        else -> speed.toString().trimEnd('0').trimEnd('.')
    }
    return "$label×"
}
