package dev.nativeanime.alpha.ui.motion

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf

/**
 * User-configurable animation style for STILL.
 * Matches Material 3 Expressive vs calm Standard vs Reduced accessibility mode.
 */
internal enum class StillMotionPreference(val key: String, val label: String, val description: String) {
    Expressive("expressive", "Expressive", "Tactile springs, playful morphing and fluid transitions"),
    Standard("standard", "Standard", "Calm, crisp Material motion with minimal bounce"),
    Reduced("reduced", "Reduced", "Simple crossfades without spatial movement or loops"),
}

@Immutable
internal data class StillMotionSettings(
    val preference: StillMotionPreference = StillMotionPreference.Expressive,
    val hapticsEnabled: Boolean = true,
)

internal val LocalStillMotionSettings = staticCompositionLocalOf { StillMotionSettings() }
internal val LocalStillReducedMotion = staticCompositionLocalOf { false }
