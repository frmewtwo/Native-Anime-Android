package dev.nativeanime.alpha.ui.motion

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos

/**
 * Hybrid frame pacer inspired by PixelPlayer's rendering strategy:
 * - Touch/interactive motion always runs at native display refresh rate (up to 120 Hz).
 * - Continuous decorative loops (such as the wavy playback timeline) are paced at ~60 FPS
 *   and automatically suspended when hidden, paused, backgrounded, or under reduced motion.
 */
internal object StillFramePacer {
    /** Minimum interval between decorative animation frames (~60 FPS). */
    const val DECORATIVE_MIN_FRAME_NS: Long = 16_000_000L

    /**
     * Drives a continuous phase value (radians/sec) paced at ~60 FPS while [active] is true.
     * Suspends cleanly with zero frame callbacks when [active] is false.
     */
    @Composable
    fun rememberPacedPhase(
        active: Boolean,
        speedRadiansPerSecond: Float = 2.8f,
    ): State<Float> {
        val phase = remember { mutableFloatStateOf(0f) }
        val reduced = rememberStillReduceMotion()
        val effectiveActive = active && !reduced
        LaunchedEffect(effectiveActive, speedRadiansPerSecond) {
            if (!effectiveActive) return@LaunchedEffect
            var lastFrameNs = 0L
            while (true) {
                withFrameNanos { frameNs ->
                    if (lastFrameNs == 0L) {
                        lastFrameNs = frameNs
                    } else {
                        val deltaNs = frameNs - lastFrameNs
                        if (deltaNs >= DECORATIVE_MIN_FRAME_NS) {
                            val dt = (deltaNs / 1_000_000_000f).coerceIn(0f, 0.05f)
                            phase.floatValue += speedRadiansPerSecond * dt
                            lastFrameNs = frameNs
                        }
                    }
                }
            }
        }
        return phase
    }
}
