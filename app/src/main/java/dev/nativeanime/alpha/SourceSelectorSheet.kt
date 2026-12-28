package dev.nativeanime.alpha

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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

    StillSheet(
        onDismiss = onDismiss,
        eyebrow = if (loading) "Finding sources…" else "Playback",
        title = "Sources",
    ) {
        if (sources.isEmpty() && unresolved.isEmpty() && !loading) {
            StillStatusCard(
                title = "No compatible source found",
                subtitle = "Retry discovery or check your installed extensions.",
                actionLabel = "Retry",
                onAction = onRetry,
                tone = StillStatusTone.Empty,
                icon = AlphaIcon.Layers,
            )
        } else {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                StillChip(label = "Retry", selected = false, onClick = onRetry)
            }
        }

        LazyColumn(
            Modifier.fillMaxWidth().weight(1f, fill = false),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            itemsIndexed(sources, key = { _, source -> "source:${source.id}" }) { index, source ->
                val selected = source.id == selectedId
                val meta = listOfNotNull(
                    source.serverLabel,
                    source.audioLabel,
                    source.qualityLabel,
                    source.transportLabel.takeIf { source.qualityLabel == null },
                ).joinToString(" · ")
                StillTonalActionRow(
                    title = source.providerName,
                    description = meta,
                    icon = AlphaIcon.Layers,
                    index = index,
                    count = sources.size,
                    selected = selected,
                    onClick = { onSelect(source) },
                )
            }
            if (unresolved.isNotEmpty()) {
                item("unresolved-gap") {
                    androidx.compose.foundation.layout.Spacer(Modifier.padding(top = 6.dp))
                }
            }
            itemsIndexed(unresolved, key = { _, it -> "provider:${it.first}" }) { index, (id, name) ->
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
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 58.dp)
                        .clip(stillGroupedItemShape(index, unresolved.size))
                        .background(palette.surface)
                        .padding(horizontal = 14.dp, vertical = 8.dp),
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
            style = TextStyle(fontFamily = StillTitleFont, color = palette.ink, fontSize = 15.sp, fontWeight = FontWeight.Bold),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        BasicText(detail, style = StillTextStyles.description.copy(color = palette.muted), maxLines = 2)
    }
}
