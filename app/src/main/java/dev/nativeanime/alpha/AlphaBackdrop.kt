package dev.nativeanime.alpha

import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.blur.HazeBlurStyle
import dev.chrisbanes.haze.blur.HazeColorEffect

internal fun isHazeBlurSupported(blur: Boolean): Boolean =
    blur && Build.VERSION.SDK_INT >= 31

@Composable
internal fun rememberStillNavigationBlurStyle(blurSupported: Boolean): HazeBlurStyle =
    remember(blurSupported) {
        HazeBlurStyle {
            blurEnabled(blurSupported)
            blurRadius(26.dp)
            noiseFactor(0.03f)
            backgroundColor(Color(0xFF0E1518))
            colorEffects(listOf(HazeColorEffect.tint(Color(0xB2121A1D), BlendMode.SrcOver)))
            fallbackColorEffect(HazeColorEffect.tint(Color(0xEC121A1D), BlendMode.SrcOver))
        }
    }
