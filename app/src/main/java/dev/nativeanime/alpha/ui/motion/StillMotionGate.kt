package dev.nativeanime.alpha.ui.motion

import android.app.ActivityManager
import android.content.Context
import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Central motion lifecycle coordinator inspired by Petal's MotionGate.
 *
 * Tracks active transitions, player coverage (to stop decorative animations underneath),
 * reduced motion preferences, and low-end device detection.
 */
internal object StillMotionGate {
    private val activeTransitionCount = mutableIntStateOf(0)
    private val rawCounter = AtomicInteger(0)
    private val playerCoveringScreen = AtomicBoolean(false)
    private val playerCoveringState = mutableStateOf(false)

    val isAnimating: State<Boolean> = derivedStateOf { activeTransitionCount.intValue > 0 }
    val isPlayerCoveringScreen: State<Boolean> get() = playerCoveringState

    val isRunning: Boolean get() = rawCounter.get() > 0

    fun interface TransitionHandle {
        fun release()
    }

    fun startTransition(): TransitionHandle {
        rawCounter.incrementAndGet()
        activeTransitionCount.intValue++
        var released = false
        return TransitionHandle {
            if (!released) {
                released = true
                endTransition()
            }
        }
    }

    fun endTransition() {
        if (rawCounter.get() > 0) rawCounter.decrementAndGet()
        if (activeTransitionCount.intValue > 0) activeTransitionCount.intValue--
    }

    fun setPlayerCoveringScreen(covering: Boolean) {
        if (playerCoveringScreen.getAndSet(covering) != covering) {
            playerCoveringState.value = covering
        }
    }

    inline fun <T> withMotion(block: () -> T): T {
        val handle = startTransition()
        return try {
            block()
        } finally {
            handle.release()
        }
    }

    fun isReduceMotion(context: Context): Boolean = runCatching {
        Settings.Global.getFloat(
            context.contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            1f,
        ) == 0f
    }.getOrDefault(false)

    fun isLowEndDevice(context: Context): Boolean = runCatching {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        am?.isLowRamDevice == true
    }.getOrDefault(false)
}

@Composable
internal fun rememberStillReduceMotion(): Boolean {
    val context = LocalContext.current
    val localReduced = LocalStillReducedMotion.current
    val systemReduced = remember(context) { StillMotionGate.isReduceMotion(context) }
    return localReduced || systemReduced
}

@Composable
internal fun rememberStillDecorativeAnimationActive(): Boolean {
    val reduced = rememberStillReduceMotion()
    val playerCovering = StillMotionGate.isPlayerCoveringScreen.value
    if (reduced || playerCovering) return false

    val lifecycleOwner = LocalLifecycleOwner.current
    val active = remember(lifecycleOwner) {
        mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
    }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, _ ->
            active.value = lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    return active.value
}
