package dev.nativeanime.alpha.ui.motion

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialShapes
import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asComposePath
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.graphics.shapes.Morph
import androidx.graphics.shapes.RoundedPolygon
import androidx.graphics.shapes.toPath

/**
 * Curated expressive shape catalogue mapping official Material 3 Expressive [MaterialShapes].
 * Provides both static [RoundedPolygon] access and smooth [Morph] interpolation for
 * controls, loading accents, brand marks, and empty states.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
internal enum class StillShapeKind(val key: String) {
    Circle("circle"),
    Pill("pill"),
    Square("square"),
    Squircle("squircle"),
    Cookie4Sided("cookie_4"),
    Cookie6Sided("cookie_6"),
    Cookie7Sided("cookie_7"),
    Cookie9Sided("cookie_9"),
    Cookie12Sided("cookie_12"),
    Clover4Leaf("clover_4"),
    Clover8Leaf("clover_8"),
    Flower("flower"),
    Sunny("sunny"),
    VerySunny("very_sunny"),
    SoftBurst("soft_burst"),
    Burst("burst"),
    Boom("boom"),
    Puffy("puffy"),
    Arch("arch"),
    Diamond("diamond"),
    Oval("oval"),
    Gem("gem"),
    Heart("heart"),
    Triangle("triangle"),
    Pentagon("pentagon");

    fun toPolygon(): RoundedPolygon = when (this) {
        Circle -> MaterialShapes.Circle
        Pill -> MaterialShapes.Pill
        Square -> MaterialShapes.Square
        Squircle -> MaterialShapes.Cookie4Sided
        Cookie4Sided -> MaterialShapes.Cookie4Sided
        Cookie6Sided -> MaterialShapes.Cookie6Sided
        Cookie7Sided -> MaterialShapes.Cookie7Sided
        Cookie9Sided -> MaterialShapes.Cookie9Sided
        Cookie12Sided -> MaterialShapes.Cookie12Sided
        Clover4Leaf -> MaterialShapes.Clover4Leaf
        Clover8Leaf -> MaterialShapes.Clover8Leaf
        Flower -> MaterialShapes.Flower
        Sunny -> MaterialShapes.Sunny
        VerySunny -> MaterialShapes.VerySunny
        SoftBurst -> MaterialShapes.SoftBurst
        Burst -> MaterialShapes.Burst
        Boom -> MaterialShapes.Boom
        Puffy -> MaterialShapes.Puffy
        Arch -> MaterialShapes.Arch
        Diamond -> MaterialShapes.Diamond
        Oval -> MaterialShapes.Oval
        Gem -> MaterialShapes.Gem
        Heart -> MaterialShapes.Heart
        Triangle -> MaterialShapes.Triangle
        Pentagon -> MaterialShapes.Pentagon
    }
}

/**
 * Reusable Compose [Shape] that morphs smoothly between two [RoundedPolygon]s at [progress] (0..1).
 * Caches the underlying [Morph] instance and transforms its path cleanly to the component bounds.
 */
@Immutable
internal class StillMorphShape(
    private val morph: Morph,
    private val progress: Float,
    private val rotationDegrees: Float = 0f,
) : Shape {
    override fun createOutline(
        size: Size,
        layoutDirection: LayoutDirection,
        density: Density,
    ): Outline {
        val path = morph.toPath(progress.coerceIn(0f, 1f)).asComposePath()
        val bounds = path.getBounds()
        val matrix = Matrix()
        if (bounds.width > 0f && bounds.height > 0f) {
            matrix.translate(-bounds.left, -bounds.top)
            matrix.scale(size.width / bounds.width, size.height / bounds.height)
            if (rotationDegrees != 0f) {
                val cx = size.width / 2f
                val cy = size.height / 2f
                matrix.translate(cx, cy)
                matrix.rotateZ(rotationDegrees)
                matrix.translate(-cx, -cy)
            }
            path.transform(matrix)
        }
        return Outline.Generic(path)
    }
}

/**
 * Computes connected button-group corner radii: large outer corners (pill) and tighter inner
 * corners, with the selected item morphing smoothly into a full pill.
 */
internal fun stillConnectedItemShape(
    index: Int,
    count: Int,
    selected: Boolean = false,
    outerCorner: Dp = 24.dp,
    innerCorner: Dp = 8.dp,
): RoundedCornerShape {
    if (count <= 1 || selected) return RoundedCornerShape(outerCorner)
    return when (index) {
        0 -> RoundedCornerShape(
            topStart = outerCorner,
            bottomStart = outerCorner,
            topEnd = innerCorner,
            bottomEnd = innerCorner,
        )
        count - 1 -> RoundedCornerShape(
            topStart = innerCorner,
            bottomStart = innerCorner,
            topEnd = outerCorner,
            bottomEnd = outerCorner,
        )
        else -> RoundedCornerShape(innerCorner)
    }
}

/**
 * Computes grouped-list (segmented settings folder) corner radii: 24dp outer corners on
 * first/last rows and crisp 6dp inner corners between adjacent rows separated by 2dp gaps.
 */
internal fun stillGroupedRowShape(
    index: Int,
    count: Int,
    outerCorner: Dp = 24.dp,
    innerCorner: Dp = 6.dp,
): RoundedCornerShape {
    if (count <= 1) return RoundedCornerShape(outerCorner)
    return when (index) {
        0 -> RoundedCornerShape(
            topStart = outerCorner,
            topEnd = outerCorner,
            bottomStart = innerCorner,
            bottomEnd = innerCorner,
        )
        count - 1 -> RoundedCornerShape(
            topStart = innerCorner,
            topEnd = innerCorner,
            bottomStart = outerCorner,
            bottomEnd = outerCorner,
        )
        else -> RoundedCornerShape(innerCorner)
    }
}
