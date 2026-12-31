package dev.nativeanime.alpha.ui.motion

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import kotlin.math.roundToInt

/**
 * Centralized Material 3 Expressive spring physics and timing tokens for STILL.
 * Inspired by Petal's PetalSpring.kt and Material 3 Expressive motion specs.
 *
 * All interactive controls use velocity-preserving, interruptible springs.
 * Effects (opacity/color) are critically damped (damping = 1.0) so they never overshoot.
 */
internal object StillSpring {
    /** Global user motion duration scale (1.0f = normal, 0f = reduced). */
    @Volatile
    var motionScale: Float = 1f

    // Material 3 Expressive easing curves (for non-spring opacity/fade-through only)
    val EmphasizedDecelerate: Easing = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1.0f)
    val EmphasizedAccelerate: Easing = CubicBezierEasing(0.3f, 0.0f, 0.8f, 0.15f)
    val Emphasized: Easing = CubicBezierEasing(0.2f, 0.0f, 0.0f, 1.0f)

    // Standard tactile press depths
    const val PRESS_SCALE_CARD = 0.97f
    const val PRESS_SCALE_BUTTON = 0.94f
    const val PRESS_SCALE_SMALL = 0.90f

    // Stagger caps for list entrances
    const val STAGGER_MAX_ITEMS = 8
    const val STAGGER_STEP_MS = 28L

    private fun scaledStiffness(base: Float): Float {
        val scale = motionScale.coerceIn(0.25f, 2f)
        // Faster scale -> higher stiffness
        return base / (scale * scale)
    }

    private fun scaledDuration(baseMs: Int): Int {
        if (motionScale <= 0.01f) return 0
        return (baseMs * motionScale.coerceIn(0.25f, 2f)).roundToInt().coerceAtLeast(1)
    }

    // --- Recommended M3E Interaction Springs ---

    /** Container transition (search expansion, card -> detail): damping 1.00, stiffness 520 */
    fun <T> container(): FiniteAnimationSpec<T> = spring(
        dampingRatio = Spring.DampingRatioNoBouncy,
        stiffness = scaledStiffness(520f),
    )

    /** Button press / tactile feedback: damping 0.80, stiffness 400 */
    fun <T> buttonPress(): FiniteAnimationSpec<T> = spring(
        dampingRatio = 0.80f,
        stiffness = scaledStiffness(400f),
    )

    /** Navigation selection pill & indicator: damping 0.85, stiffness 450 */
    fun <T> navigation(): FiniteAnimationSpec<T> = spring(
        dampingRatio = 0.85f,
        stiffness = scaledStiffness(450f),
    )

    /** Bottom sheet settling with release velocity: damping 0.86, stiffness 350 */
    fun <T> sheetSettle(): FiniteAnimationSpec<T> = spring(
        dampingRatio = 0.86f,
        stiffness = scaledStiffness(350f),
    )

    /** Mini-player expand, collapse, and swipe dismiss: damping 0.85, stiffness 340 */
    fun <T> miniPlayer(): FiniteAnimationSpec<T> = spring(
        dampingRatio = 0.85f,
        stiffness = scaledStiffness(340f),
    )

    /** Dialog & menu pop-in: damping 0.82, stiffness 450 */
    fun <T> dialogOpen(): FiniteAnimationSpec<T> = spring(
        dampingRatio = 0.82f,
        stiffness = scaledStiffness(450f),
    )

    /** List item reordering & placement: damping 1.00, stiffness 420 */
    fun <T> listMovement(): FiniteAnimationSpec<T> = spring(
        dampingRatio = Spring.DampingRatioNoBouncy,
        stiffness = scaledStiffness(420f),
    )

    /** Playful shape morphing (play/pause, loading, badges): damping 0.65, stiffness 400 */
    fun <T> playfulMorph(): FiniteAnimationSpec<T> = spring(
        dampingRatio = 0.65f,
        stiffness = scaledStiffness(400f),
    )

    /** Segment / connected button group transitions: critically damped, velocity preserving */
    fun <T> segment(): FiniteAnimationSpec<T> = spring(
        dampingRatio = Spring.DampingRatioNoBouncy,
        stiffness = scaledStiffness(500f),
    )

    // Typed convenience specs
    fun floatSpatialFast(): FiniteAnimationSpec<Float> = buttonPress()
    fun floatSpatialDefault(): FiniteAnimationSpec<Float> = navigation()
    fun dpMorph(): FiniteAnimationSpec<Dp> = playfulMorph()
    fun dpNavigation(): FiniteAnimationSpec<Dp> = navigation()
    fun offsetList(): FiniteAnimationSpec<IntOffset> = listMovement()

    // --- Effects (never overshoot) ---

    fun <T> fadeIn(durationMs: Int = 180): FiniteAnimationSpec<T> = tween(
        durationMillis = scaledDuration(durationMs),
        easing = EmphasizedDecelerate,
    )

    fun <T> fadeOut(durationMs: Int = 120): FiniteAnimationSpec<T> = tween(
        durationMillis = scaledDuration(durationMs),
        easing = EmphasizedAccelerate,
    )

    fun <T> fadeThroughIn(): FiniteAnimationSpec<T> = tween(
        durationMillis = scaledDuration(210),
        delayMillis = scaledDuration(75),
        easing = EmphasizedDecelerate,
    )

    fun <T> fadeThroughOut(): FiniteAnimationSpec<T> = tween(
        durationMillis = scaledDuration(90),
        easing = EmphasizedAccelerate,
    )

    fun <T> crossfade(durationMs: Int = 180): FiniteAnimationSpec<T> = tween(
        durationMillis = scaledDuration(durationMs),
        easing = FastOutSlowInEasing,
    )

    fun <T> menuClose(): FiniteAnimationSpec<T> = tween(
        durationMillis = scaledDuration(110),
        easing = FastOutLinearInEasing,
    )

    fun <T> dialogFadeIn(): FiniteAnimationSpec<T> = tween(
        durationMillis = scaledDuration(180),
        easing = LinearOutSlowInEasing,
    )

    fun <T> dialogFadeOut(): FiniteAnimationSpec<T> = tween(
        durationMillis = scaledDuration(120),
        easing = FastOutLinearInEasing,
    )

    fun <T> FiniteAnimationSpec<T>.orSnap(reducedMotion: Boolean): FiniteAnimationSpec<T> =
        if (reducedMotion || motionScale <= 0.01f) snap() else this
}
