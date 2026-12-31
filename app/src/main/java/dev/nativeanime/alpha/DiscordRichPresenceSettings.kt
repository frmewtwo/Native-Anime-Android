package dev.nativeanime.alpha

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import uniffi.native_anime_core.DiscordConnectionState

@Composable
internal fun DiscordRichPresenceSheetContent(
    store: StillPreferencesStore,
    highlightedKey: String?,
) {
    val palette = LocalStillPalette.current
    val prefs by store.discordPresence.collectAsState()
    val snapshot by DiscordPresenceHost.snapshot.collectAsState()
    val statusText = when {
        !prefs.enabled -> "Disabled"
        snapshot != null -> snapshot!!.statusMessage
        else -> "Not connected"
    }
    val statusColor = when {
        !prefs.enabled -> palette.muted
        snapshot?.connectionState == DiscordConnectionState.CONNECTED -> palette.positive
        snapshot?.connectionState == DiscordConnectionState.ERROR ||
            snapshot?.connectionState == DiscordConnectionState.UNAVAILABLE -> palette.error
        else -> palette.muted
    }
    val canReconnect = prefs.enabled &&
        snapshot?.connectionState != DiscordConnectionState.CONNECTED &&
        snapshot?.connectionState != DiscordConnectionState.CONNECTING

    SettingRowBlock("discord.enabled", highlightedKey, index = 0, count = 6) {
        StillSwitchRow(
            label = "Enable Discord Rich Presence",
            subtitle = "Share what you are watching using Discord on Android",
            checked = prefs.enabled,
            grouped = true,
            onCheckedChange = { enabled ->
                store.updateDiscordPresence { it.copy(enabled = enabled) }
            },
        )
    }

    SettingRowBlock("discord.artwork", highlightedKey, index = 1, count = 6) {
        StillSwitchRow(
            label = "Show anime artwork",
            subtitle = "Use anime cover artwork as the large activity image",
            checked = prefs.showAnimeArtwork,
            enabled = prefs.enabled,
            grouped = true,
            onCheckedChange = { show ->
                store.updateDiscordPresence { it.copy(showAnimeArtwork = show) }
            },
        )
    }

    SettingRowBlock("discord.episode", highlightedKey, index = 2, count = 6) {
        StillSwitchRow(
            label = "Show episode information",
            subtitle = "Include the episode number and title when available",
            checked = prefs.showEpisodeInfo,
            enabled = prefs.enabled,
            grouped = true,
            onCheckedChange = { show ->
                store.updateDiscordPresence { it.copy(showEpisodeInfo = show) }
            },
        )
    }

    SettingRowBlock("discord.progress", highlightedKey, index = 3, count = 6) {
        StillSwitchRow(
            label = "Show playback progress",
            subtitle = "Display live timestamps synced with seeks and speed",
            checked = prefs.showPlaybackProgress,
            enabled = prefs.enabled,
            grouped = true,
            onCheckedChange = { show ->
                store.updateDiscordPresence { it.copy(showPlaybackProgress = show) }
            },
        )
    }

    SettingRowBlock("discord.paused", highlightedKey, index = 4, count = 6) {
        StillSwitchRow(
            label = "Show presence while paused",
            subtitle = "Keep a paused card up briefly before auto-clearing",
            checked = prefs.showWhilePaused,
            enabled = prefs.enabled,
            grouped = true,
            onCheckedChange = { show ->
                store.updateDiscordPresence { it.copy(showWhilePaused = show) }
            },
        )
    }

    SettingRowBlock("discord.status", highlightedKey, index = 5, count = 6) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SettingsText(
                    "Connection status",
                    size = 14,
                    weight = FontWeight.SemiBold,
                    color = palette.ink,
                )
                SettingsText(
                    statusText,
                    size = 12,
                    weight = FontWeight.Medium,
                    color = statusColor,
                )
            }
            val detail = snapshot?.lastError?.takeIf { it.isNotBlank() }
                ?: snapshot?.lastDiagnostic?.takeIf { it.isNotBlank() }
            if (prefs.enabled && detail != null) {
                SettingsText(
                    detail,
                    size = 12,
                    color = if (snapshot?.lastError != null) palette.error else palette.muted,
                )
            }
            if (canReconnect) {
                val context = androidx.compose.ui.platform.LocalContext.current
                SettingsActionButton(
                    label = "Reconnect",
                    accent = true,
                    onClick = { DiscordPresenceHost.reconnect(context) },
                )
            }
        }
    }
}
