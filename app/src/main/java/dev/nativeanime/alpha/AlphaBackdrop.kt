package dev.nativeanime.alpha

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.HazePerformanceMode
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.blur.HazeBlurStyle
import dev.chrisbanes.haze.blur.HazeColorEffect
import dev.chrisbanes.haze.blur.hazeBlur

internal fun isHazeBlurSupported(blur: Boolean): Boolean =
    blur && Build.VERSION.SDK_INT >= 31

@Composable
internal fun rememberStillNavigationBlurStyle(
    blurSupported: Boolean,
    palette: StillPalette = LocalStillPalette.current,
    intensity: Float = LocalStillThemeConfig.current.blurIntensity,
): HazeBlurStyle {
    val safeIntensity = intensity.coerceIn(0.25f, 1.5f)
    return remember(blurSupported, palette, safeIntensity) {
        HazeBlurStyle {
            blurEnabled(blurSupported)
            blurRadius((24f * safeIntensity).dp)
            noiseFactor(if (palette.isDark) 0.025f else 0.015f)
            backgroundColor(palette.background)
            colorEffects(listOf(HazeColorEffect.tint(palette.navCapsuleBg, BlendMode.SrcOver)))
            fallbackColorEffect(HazeColorEffect.tint(palette.navCapsuleFallbackBg, BlendMode.SrcOver))
        }
    }
}

@Composable
internal fun rememberStillSurfaceBlurStyle(
    blurSupported: Boolean,
    palette: StillPalette = LocalStillPalette.current,
    intensity: Float = LocalStillThemeConfig.current.blurIntensity,
): HazeBlurStyle {
    val safeIntensity = intensity.coerceIn(0.25f, 1.5f)
    return remember(blurSupported, palette, safeIntensity) {
        HazeBlurStyle {
            blurEnabled(blurSupported)
            blurRadius((20f * safeIntensity).dp)
            noiseFactor(if (palette.isDark) 0.02f else 0.012f)
            backgroundColor(palette.background)
            colorEffects(
                listOf(
                    HazeColorEffect.tint(
                        palette.background.copy(alpha = if (palette.isDark) 0.78f else 0.84f),
                        BlendMode.SrcOver,
                    ),
                ),
            )
            fallbackColorEffect(
                HazeColorEffect.tint(palette.background.copy(alpha = 0.95f), BlendMode.SrcOver),
            )
        }
    }
}

@Composable
internal fun Modifier.stillBackdropBlur(
    hazeState: HazeState?,
    blurEnabled: Boolean,
    blurStyle: HazeBlurStyle,
    fallbackColor: Color,
    shape: Shape,
): Modifier {
    val supported = isHazeBlurSupported(blurEnabled) && hazeState != null
    return if (supported && hazeState != null) {
        this.hazeBlur(
            input = HazeInput.Backdrop(hazeState),
            style = blurStyle,
            performanceMode = HazePerformanceMode.Adaptive,
        )
    } else {
        this.background(fallbackColor, shape)
    }
}
