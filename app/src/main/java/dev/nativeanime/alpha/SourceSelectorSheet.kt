package dev.nativeanime.alpha

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Compact native source picker rendered with STILL's existing AlphaSheet when multiple
 * extension-provided playback sources are available.
 */
@Composable
internal fun SourceSelectorSheet(
    sources: List<ExtensionSourceOption>,
    selectedId: String?,
    blurEnabled: Boolean,
    onSelect: (ExtensionSourceOption) -> Unit,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = LocalStillPalette.current
    AlphaSheet(onDismiss = onDismiss, blur = blurEnabled) {
        Column(
            Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BasicText(
                    "Playback sources",
                    style = TextStyle(color = palette.ink, fontSize = 20.sp, fontWeight = FontWeight.SemiBold),
                )
                StillChip(label = "Retry", selected = false, onClick = onRetry)
            }
            if (sources.isEmpty()) {
                BasicText(
                    "No alternative native sources available.",
                    style = TextStyle(color = palette.muted, fontSize = 13.sp),
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    sources.forEach { source ->
                        val active = source.id == selectedId
                        val meta = buildString {
                            append(source.audioLabel)
                            append(" · ")
                            append(source.transportLabel)
                            if (!source.qualityLabel.isNullOrBlank()) {
                                append(" · ")
                                append(source.qualityLabel)
                            }
                            if (!source.serverLabel.isNullOrBlank()) {
                                append(" · ")
                                append(source.serverLabel)
                            }
                        }
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 54.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(if (active) palette.accentDim else palette.surfaceHigh)
                                .border(1.dp, if (active) palette.accent else palette.border, RoundedCornerShape(14.dp))
                                .clickable(role = Role.Button) { onSelect(source) }
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                BasicText(
                                    source.providerName,
                                    style = TextStyle(
                                        color = if (active) palette.accent else palette.ink,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    ),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                BasicText(
                                    meta,
                                    style = TextStyle(color = palette.muted, fontSize = 12.sp),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (active) {
                                StillIcon(AlphaIcon.Check, palette.accent, Modifier.size(18.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}
