package dev.nativeanime.alpha

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal val alphaBackground = Color(0xFF12181B)
internal val alphaPanel = Color(0xFF20292D)
internal val alphaInk = Color(0xFFF2F4F1)
internal val alphaMuted = Color(0xFFAEBCBF)
internal val alphaAccent = Color(0xFFC4E7DE)
internal val alphaOnAccent = Color(0xFF173A35)
private val navigationShape = RoundedCornerShape(percent = 50)

internal enum class AlphaIcon(val path: String, val filled: Boolean = false) {
    Brand("M8 3C4 3 2 8 2 13s2 8 5 8 5-4 5-9S12 3 8 3zm9 0c-3 0-5 4-5 9s1 9 5 9 5-5 5-10-2-8-5-8z", true),
    Home("M3 10l9-7 9 7v9a2 2 0 0 1-2 2h-4v-7H9v7H5a2 2 0 0 1-2-2z"),
    Search("M17 10.5a6.5 6.5 0 1 1-13 0 6.5 6.5 0 0 1 13 0ZM16 16l4 4"),
    Settings("M12 8a4 4 0 1 0 0 8 4 4 0 0 0 0-8zM10 2h4l.7 3 2 .9 2.7-1.5 2.5 3-1.8 2.5.4 2.3 1.7 1.4-1.8 3.1-2.5-.4-2.1 1-.7 2.8h-4l-.9-2.9-2.1-.9-2.6 1.5-1.8-3L5.1 14l-.4-2.3-2.5-1.7 1.4-3.8 3 .2 1.8-1.4z"),
    Back("M14 5l-7 7 7 7M7 12h13"),
    Right("M9 6l6 6-6 6"),
    Close("M6 6l12 12M18 6 6 18"),
    Play("M8 5l12 7-12 7z", true),
    Info("M12 3a9 9 0 1 1 0 18 9 9 0 0 1 0-18M12 11v5m0-8h.01"),
    Sliders("M3 6h5m5 0h8M3 12h10m5 0h3M3 18h4m5 0h9M10.5 6a2.5 2.5 0 1 0 0 .01M15.5 12a2.5 2.5 0 1 0 0 .01M9.5 18a2.5 2.5 0 1 0 0 .01"),
    Captions("M4 5h16a2 2 0 0 1 2 2v10a2 2 0 0 1-2 2H4a2 2 0 0 1-2-2V7a2 2 0 0 1 2-2Z M10 10H8a2 2 0 0 0 0 4h2m8-4h-2a2 2 0 0 0 0 4h2"),
    Layers("M12 2 2 7l10 5 10-5-10-5zM2 12l10 5 10-5M2 17l10 5 10-5"),
    Palette("M12 3a9 9 0 1 0 0 18c1 0 2-.5 2-1.5S13 18 13 17s1-2 2-2h3a3 3 0 0 0 3-3 9 9 0 0 0-9-9zM6 11h.01M9 7h.01m5 0h.01M18 10h.01"),
    Storage("M4 4h16v6H4zM4 14h16v6H4zM7 7h.01M7 17h.01"),
    List("M8 6h12M8 12h12M8 18h12M4 6h.01M4 12h.01M4 18h.01"),
}

internal enum class CatalogTab(val label: String, val icon: AlphaIcon) {
    Home("Home", AlphaIcon.Home),
    Search("Search", AlphaIcon.Search),
    Settings("Settings", AlphaIcon.Settings),
}

@Composable
internal fun AlphaGlyph(icon: AlphaIcon, tint: Color, modifier: Modifier = Modifier, stroke: Float = 1.9f) {
    val path = remember(icon) { PathParser().parsePathString(icon.path).toPath() }
    Canvas(modifier) {
        scale(size.minDimension / 24f, size.minDimension / 24f, pivot = androidx.compose.ui.geometry.Offset.Zero) {
            if (icon.filled) {
                drawPath(path, tint)
            } else {
                drawPath(path, tint, style = Stroke(stroke, cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
        }
    }
}

@Composable
internal fun AlphaNavigation(
    selected: CatalogTab,
    select: (CatalogTab) -> Unit,
    modifier: Modifier = Modifier,
    motion: Boolean = true,
    backdrop: Modifier = Modifier,
    frosted: Boolean = false,
) {
    val tallLabels = LocalDensity.current.fontScale > 1.3f
    val glassFill = if (frosted) {
        androidx.compose.ui.graphics.Brush.verticalGradient(
            0f to Color(0x9E1E2B30),
            1f to Color(0xB8141D20),
        )
    } else {
        androidx.compose.ui.graphics.Brush.verticalGradient(
            0f to Color(0xEB222E32),
            1f to Color(0xF51A2428),
        )
    }
    BoxWithConstraints(
        modifier = modifier
            .width(316.dp)
            .heightIn(min = if (tallLabels) 88.dp else 58.dp)
            .then(backdrop)
            .background(glassFill, navigationShape)
            .border(
                width = 1.dp,
                brush = androidx.compose.ui.graphics.Brush.verticalGradient(
                    0f to Color(0x47E6F7F3),
                    0.5f to Color(0x1FD1ECE7),
                    1f to Color(0x12D1ECE7),
                ),
                shape = navigationShape,
            )
            .padding(5.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        val spacing = 3.dp
        val cell = (maxWidth - spacing * 2) / CatalogTab.entries.size
        val position = animateDpAsState(
            targetValue = (cell + spacing) * selected.ordinal,
            animationSpec = if (motion) StillMotion.dpSpatial else tween(0),
            label = "Alpha navigation selection",
        )
        Box(
            Modifier
                .offset { IntOffset(position.value.roundToPx(), 0) }
                .width(cell)
                .height(if (tallLabels) 76.dp else 48.dp)
                .background(StillColors.accent, navigationShape),
        )
        Row(
            Modifier.fillMaxWidth().selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(spacing),
        ) {
            CatalogTab.entries.forEach { tab ->
                val active = selected == tab
                val tint = if (active) StillColors.onAccent else Color(0xFFD0DCE0)
                Row(
                    Modifier
                        .weight(1f)
                        .heightIn(min = if (tallLabels) 64.dp else 48.dp)
                        .selectable(selected = active, role = Role.Tab, onClick = { select(tab) })
                        .padding(horizontal = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (!tallLabels) AlphaGlyph(tab.icon, tint, Modifier.size(19.dp), if (active) 2.4f else 1.9f)
                    BasicText(tab.label, style = TextStyle(
                        color = tint,
                        fontSize = 13.sp,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                    ))
                }
            }
        }
    }
}
