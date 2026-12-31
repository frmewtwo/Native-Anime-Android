package dev.nativeanime.alpha.ui.motion

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp

/**
 * GPU-only motion modifiers for STILL. All animated state reads happen inside
 * [graphicsLayer] so animations never trigger unnecessary composition or layout passes.
 */
internal object StillMotionKit {

    fun Modifier.stillMotionLayer(
        scaleX: () -> Float = { 1f },
        scaleY: () -> Float = { 1f },
        translationX: () -> Float = { 0f },
        translationY: () -> Float = { 0f },
        rotationZ: () -> Float = { 0f },
        alpha: () -> Float = { 1f },
        clip: Boolean = false,
        shape: Shape = RectangleShape,
    ): Modifier = this.graphicsLayer {
        this.scaleX = scaleX()
        this.scaleY = scaleY()
        this.translationX = translationX()
        this.translationY = translationY()
        this.rotationZ = rotationZ()
        this.alpha = alpha()
        this.clip = clip
        this.shape = shape
    }

    /** Shrinks, nudges, and rounds a full-screen panel as predictive back progresses. */
    fun Modifier.stillPredictiveBack(progress: Float, cornerRadius: Dp = 28.dp): Modifier =
        graphicsLayer {
            val p = progress.coerceIn(0f, 1f)
            val scale = 1f - 0.08f * p
            scaleX = scale
            scaleY = scale
            translationX = 10.dp.toPx() * p
            shape = RoundedCornerShape(lerp(0.dp, cornerRadius, p))
            clip = p > 0f
        }
}

/** Tactile spring press scale read inside graphicsLayer. */
@Composable
internal fun Modifier.stillPressScale(
    pressed: Boolean,
    targetScale: Float = StillSpring.PRESS_SCALE_BUTTON,
): Modifier {
    val reduced = rememberStillReduceMotion()
    val scale by animateFloatAsState(
        targetValue = if (pressed && !reduced) targetScale else 1f,
        animationSpec = StillSpring.buttonPress(),
        label = "stillPressScale",
    )
    return graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}

/** Short squash-and-settle whenever [key] changes (skipped on initial composition). */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun Modifier.stillStatePulse(key: Any?, squash: Float = 0.95f): Modifier {
    val scale = remember { Animatable(1f) }
    val reduced = rememberStillReduceMotion()
    val spec = MaterialTheme.motionScheme.defaultSpatialSpec<Float>()
    val first = remember { mutableStateOf(true) }
    LaunchedEffect(key) {
        if (first.value) {
            first.value = false
            return@LaunchedEffect
        }
        if (reduced) return@LaunchedEffect
        scale.snapTo(squash)
        scale.animateTo(1f, spec)
    }
    return graphicsLayer {
        scaleX = scale.value
        scaleY = scale.value
    }
}

internal enum class StillIconMotionKind { Wiggle, Flip, Spin }

/** Plays a subtle one-shot semantic motion on an icon whenever [trigger] increments. */
@Composable
internal fun Modifier.stillIconMotion(trigger: Int, kind: StillIconMotionKind): Modifier {
    val rotation = remember { Animatable(0f) }
    val reduced = rememberStillReduceMotion()
    LaunchedEffect(trigger) {
        if (trigger == 0 || reduced) return@LaunchedEffect
        rotation.snapTo(0f)
        when (kind) {
            StillIconMotionKind.Wiggle -> {
                for (angle in listOf(-8f, 8f, -4f, 0f)) {
                    rotation.animateTo(angle, tween(durationMillis = 65, easing = LinearEasing))
                }
            }
            StillIconMotionKind.Flip -> rotation.animateTo(180f, StillSpring.buttonPress())
            StillIconMotionKind.Spin -> rotation.animateTo(360f, StillSpring.playfulMorph())
        }
        rotation.snapTo(0f)
    }
    return graphicsLayer { rotationZ = rotation.value }
}
