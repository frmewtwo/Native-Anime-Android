package dev.nativeanime.alpha

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

internal fun playerSheetWidth(screenWidth: Dp): Dp = (screenWidth * 0.48f).coerceIn(300.dp, 410.dp)

/**
 * In-composition adaptive player overlay sheet delegating to the unified [StillSheet].
 * Prevents competing window focus, immersive system-bar loops, and horizontal jumping.
 * - Landscape: stable right-side panel (300–410dp wide), full height; child owns scrolling.
 * - Portrait: compact bottom sheet (<= 85% screen height), 28dp rounded top corners; child owns scrolling.
 */
@Composable
internal fun PlayerSheet(
    onDismiss: () -> Unit,
    portraitHeightFraction: Float = 0.85f,
    scrimAlpha: Float = 0.42f,
    eyebrow: String? = null,
    title: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    StillSheet(
        onDismiss = onDismiss,
        eyebrow = eyebrow,
        title = title,
        portraitHeightFraction = portraitHeightFraction,
        scrimAlpha = scrimAlpha,
        content = content,
    )
}
