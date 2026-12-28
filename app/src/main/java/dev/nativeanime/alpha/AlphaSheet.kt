package dev.nativeanime.alpha

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf

internal val LocalAlphaSheetDismiss = compositionLocalOf<(() -> Unit)?> { null }

@Composable
internal fun AlphaSheet(
    onDismiss: () -> Unit,
    @Suppress("UNUSED_PARAMETER") blur: Boolean = LocalStillThemeConfig.current.blurEnabled,
    eyebrow: String? = null,
    title: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    StillSheet(
        onDismiss = onDismiss,
        eyebrow = eyebrow,
        title = title,
    ) {
        CompositionLocalProvider(LocalAlphaSheetDismiss provides onDismiss) {
            content()
        }
    }
}
