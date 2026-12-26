package dev.nativeanime.alpha

import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.unit.IntSize
import kotlin.math.ceil

internal fun Modifier.captureCatalogBackdrop(layer: GraphicsLayer): Modifier = drawWithContent {
    layer.record { this@drawWithContent.drawContent() }
    drawLayer(layer)
}

/** Samples only the navigation capsule and its filter margin into the blur layer. */
internal fun Modifier.drawNavigationBackdrop(
    source: GraphicsLayer,
    filtered: GraphicsLayer,
    sourceOrigin: () -> Offset,
    navigationOrigin: () -> Offset,
    radiusPx: Float,
): Modifier = drawWithCache {
    val mask = Path().apply {
        addRoundRect(RoundRect(Rect(Offset.Zero, size), CornerRadius(size.height / 2)))
    }
    val margin = ceil(radiusPx * 2.5f).toInt().coerceAtLeast(1)
    val width = ceil(size.width).toInt() + margin * 2
    val height = ceil(size.height).toInt() + margin * 2
    onDrawBehind {
        if (source.size == IntSize.Zero || size.isEmpty()) return@onDrawBehind
        val delta = navigationOrigin() - sourceOrigin()
        if (!delta.x.isFinite() || !delta.y.isFinite()) return@onDrawBehind
        filtered.record(size = IntSize(width, height)) {
            translate(margin - delta.x, margin - delta.y) {
                drawLayer(source)
            }
        }
        clipPath(mask) {
            translate(-margin.toFloat(), -margin.toFloat()) {
                drawLayer(filtered)
            }
        }
    }
}
