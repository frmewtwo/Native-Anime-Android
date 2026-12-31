package dev.nativeanime.alpha.ui.motion

import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.View
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Semantic haptic events for STILL, inspired by Petal's PetalHapticEngine.
 * Uses throttling so rapid scroll/scrub ticks never buzz continuously.
 */
internal enum class StillHapticKind(val throttleMs: Long = 0L) {
    Tick(throttleMs = 28L),
    Tap(throttleMs = 0L),
    Confirm(throttleMs = 60L),
    Reject(throttleMs = 80L),
    LongPress(throttleMs = 0L),
    Start(throttleMs = 40L),
    Stop(throttleMs = 40L),
}

internal object StillHaptics {
    private val lastPlayedMs = ConcurrentHashMap<StillHapticKind, AtomicLong>()

    fun play(view: View, kind: StillHapticKind, enabled: Boolean) {
        if (!enabled) return
        if (kind.throttleMs > 0L) {
            val now = System.currentTimeMillis()
            val slot = lastPlayedMs.getOrPut(kind) { AtomicLong(0L) }
            val prev = slot.get()
            if (now - prev < kind.throttleMs) return
            slot.set(now)
        }
        val api30 = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
        val constant = when (kind) {
            StillHapticKind.Tick -> HapticFeedbackConstants.CLOCK_TICK
            StillHapticKind.Tap -> HapticFeedbackConstants.KEYBOARD_TAP
            StillHapticKind.LongPress -> HapticFeedbackConstants.LONG_PRESS
            StillHapticKind.Confirm -> if (api30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.LONG_PRESS
            StillHapticKind.Reject -> if (api30) HapticFeedbackConstants.REJECT else HapticFeedbackConstants.LONG_PRESS
            StillHapticKind.Start -> if (api30) HapticFeedbackConstants.GESTURE_START else HapticFeedbackConstants.KEYBOARD_TAP
            StillHapticKind.Stop -> if (api30) HapticFeedbackConstants.GESTURE_END else HapticFeedbackConstants.KEYBOARD_TAP
        }
        view.performHapticFeedback(constant)
    }
}
