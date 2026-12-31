package dev.nativeanime.alpha.ui.motion

import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MotionScheme

/**
 * Scaled MotionScheme wrapper that adapts Material 3 Expressive springs to user motion preference
 * (Expressive / Standard / Reduced) and keeps all springs interruptible.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
internal object StillMotionSchemeFactory {
    fun create(preference: StillMotionPreference, systemAnimationsEnabled: Boolean): MotionScheme {
        if (!systemAnimationsEnabled || preference == StillMotionPreference.Reduced) {
            return ReducedMotionScheme
        }
        return when (preference) {
            StillMotionPreference.Expressive -> MotionScheme.expressive()
            StillMotionPreference.Standard -> MotionScheme.standard()
            StillMotionPreference.Reduced -> ReducedMotionScheme
        }
    }

    private object ReducedMotionScheme : MotionScheme {
        private fun <T> instant(): FiniteAnimationSpec<T> = spring(
            dampingRatio = Spring.DampingRatioNoBouncy,
            stiffness = 10_000f,
        )

        override fun <T> defaultSpatialSpec(): FiniteAnimationSpec<T> = instant()
        override fun <T> fastSpatialSpec(): FiniteAnimationSpec<T> = instant()
        override fun <T> slowSpatialSpec(): FiniteAnimationSpec<T> = instant()
        override fun <T> defaultEffectsSpec(): FiniteAnimationSpec<T> = StillSpring.crossfade(110)
        override fun <T> fastEffectsSpec(): FiniteAnimationSpec<T> = StillSpring.crossfade(80)
        override fun <T> slowEffectsSpec(): FiniteAnimationSpec<T> = StillSpring.crossfade(150)
    }
}
