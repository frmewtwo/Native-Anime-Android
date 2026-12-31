package dev.nativeanime.alpha

import androidx.compose.foundation.background
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.blur.HazeBlurStyle

/**
 * Material 3 Expressive solid tonal surface hierarchy.
 * Liquid Glass, refraction, chromatic aberration, and unnecessary backdrop blur are
 * intentionally disabled in favor of crisp, high-contrast tonal surfaces.
 */
internal fun isHazeBlurSupported(@Suppress("UNUSED_PARAMETER") blur: Boolean): Boolean = false

@Composable
internal fun rememberStillNavigationBlurStyle(
    @Suppress("UNUSED_PARAMETER") blurSupported: Boolean,
    palette: StillPalette = LocalStillPalette.current,
    @Suppress("UNUSED_PARAMETER") intensity: Float = 0f,
): HazeBlurStyle = remember(palette.navCapsuleFallbackBg) {
    HazeBlurStyle {
        blurEnabled(false)
        backgroundColor(palette.navCapsuleFallbackBg)
    }
}

@Composable
internal fun rememberStillSurfaceBlurStyle(
    @Suppress("UNUSED_PARAMETER") blurSupported: Boolean,
    palette: StillPalette = LocalStillPalette.current,
    @Suppress("UNUSED_PARAMETER") intensity: Float = 0f,
): HazeBlurStyle = remember(palette.surfaceHigh) {
    HazeBlurStyle {
        blurEnabled(false)
        backgroundColor(palette.surfaceHigh)
    }
}

@Composable
internal fun Modifier.stillBackdropBlur(
    @Suppress("UNUSED_PARAMETER") hazeState: HazeState?,
    @Suppress("UNUSED_PARAMETER") blurEnabled: Boolean,
    @Suppress("UNUSED_PARAMETER") blurStyle: HazeBlurStyle,
    fallbackColor: Color,
    shape: Shape,
): Modifier = this.background(fallbackColor, shape)
