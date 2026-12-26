package dev.nativeanime.alpha

import android.os.Build
import android.view.View
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalView
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.collectLatest

private val LocalFrameRate = staticCompositionLocalOf<ScrollFrameRate?> { null }

@Composable
internal fun CatalogFrameRate(content: @Composable () -> Unit) {
    val view = LocalView.current
    val votes = remember(view) { ScrollFrameRate(view) }
    CompositionLocalProvider(LocalFrameRate provides votes, content = content)
}

@Composable
internal fun HintDuringScroll(state: LazyListState) {
    val votes = LocalFrameRate.current ?: return
    LaunchedEffect(state, votes) {
        snapshotFlow { state.isScrollInProgress }.collectLatest { scrolling ->
            if (scrolling) votes.whileScrolling()
        }
    }
}

private class ScrollFrameRate(private val view: View) {
    private var active = 0
    private var previous = 0f

    suspend fun whileScrolling() {
        if (Build.VERSION.SDK_INT < 36) return
        if (active++ == 0) {
            previous = view.requestedFrameRate
            view.requestedFrameRate = View.REQUESTED_FRAME_RATE_CATEGORY_HIGH
        }
        try {
            awaitCancellation()
        } finally {
            if (--active == 0) view.requestedFrameRate = previous
        }
    }
}
