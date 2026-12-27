package dev.nativeanime.alpha

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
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
import uniffi.native_anime_core.ProviderDiscoveryOutcome

@Composable
internal fun SourceSelectorSheet(
    sources: List<ExtensionSourceOption>,
    selectedId: String?,
    providers: List<Pair<String, String>>,
    outcomes: Map<String, ProviderDiscoveryOutcome>,
    loading: Boolean,
    onSelect: (ExtensionSourceOption) -> Unit,
    onTryProvider: (String) -> Unit,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = LocalStillPalette.current
    val availableProviders = sources.mapTo(HashSet()) { it.providerId }
    val unresolved = providers.filter { it.first !in availableProviders }

    AlphaSheet(onDismiss = onDismiss, blur = false) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(Modifier.weight(1f)) {
                BasicText(
                    "Sources",
                    style = TextStyle(color = palette.ink, fontSize = 22.sp, fontWeight = FontWeight.SemiBold),
                )
                if (loading) {
                    BasicText("Finding sources…", style = TextStyle(color = palette.muted, fontSize = 13.sp))
                }
            }
            StillChip(label = "Retry", selected = false, onClick = onRetry)
            StillChip(label = "Close", selected = false, onClick = onDismiss)
        }

        if (sources.isEmpty() && unresolved.isEmpty() && !loading) {
            BasicText(
                "No compatible source found.",
                style = TextStyle(color = palette.muted, fontSize = 14.sp),
                modifier = Modifier.padding(vertical = 12.dp),
            )
        }

        LazyColumn(
            Modifier.fillMaxWidth().heightIn(max = 360.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            items(sources, key = { "source:${it.id}" }) { source ->
                val selected = source.id == selectedId
                val meta = listOfNotNull(
                    source.serverLabel,
                    source.audioLabel,
                    source.qualityLabel,
                    source.transportLabel.takeIf { source.qualityLabel == null },
                ).joinToString(" · ")
                Row(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 56.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (selected) palette.accentDim else palette.surfaceHigh.copy(alpha = 0.48f))
                        .selectable(selected = selected, role = Role.RadioButton) { onSelect(source) }
                        .padding(horizontal = 14.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    StillIcon(AlphaIcon.Layers, if (selected) palette.accent else palette.muted, Modifier.size(19.dp))
                    SourceRowLabel(source.providerName, meta, Modifier.weight(1f))
                    if (selected) StillIcon(AlphaIcon.Check, palette.accent, Modifier.size(19.dp))
                }
            }
            items(unresolved, key = { "provider:${it.first}" }) { (id, name) ->
                val outcome = outcomes[id]
                val status = when {
                    outcome == null && loading -> "Checking availability…"
                    outcome == null -> "Available to search"
                    outcome.errorKind == "RateLimited" -> "Temporarily rate limited"
                    outcome.errorKind == "NetworkTimeout" -> "Connection timed out"
                    outcome.errorKind in setOf("AnimeNotFound", "EpisodeUnavailable", "AudioUnavailable") ->
                        "No matching episode or audio"
                    else -> "No playable source"
                }
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 54.dp).padding(horizontal = 14.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SourceRowLabel(name, status, Modifier.weight(1f))
                    if (!loading || outcome != null) {
                        StillChip(label = "Try", selected = false, onClick = { onTryProvider(id) })
                    }
                }
            }
        }
    }
}

@Composable
private fun SourceRowLabel(title: String, detail: String, modifier: Modifier) {
    val palette = LocalStillPalette.current
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        BasicText(
            title,
            style = TextStyle(color = palette.ink, fontSize = 15.sp, fontWeight = FontWeight.Medium),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        BasicText(detail, style = TextStyle(color = palette.muted, fontSize = 12.sp), maxLines = 2)
    }
}
