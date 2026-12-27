package dev.nativeanime.alpha

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import uniffi.native_anime_core.ExtensionTrustState
import uniffi.native_anime_core.ProviderHealthStatus

/**
 * Minimal, STILL-native extension management UI embedded cleanly inside Settings.
 */
@Composable
internal fun ExtensionsSheetContent(highlightedKey: String?) {
    val palette = LocalStillPalette.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val repositories by StillExtensionController.repositories.collectAsState()
    val installed by StillExtensionController.installed.collectAsState()
    val available by StillExtensionController.available.collectAsState()
    val poolStats by StillExtensionController.poolStats.collectAsState()
    val statusMsg by StillExtensionController.statusMessage.collectAsState()
    val errorMsg by StillExtensionController.errorMessage.collectAsState()

    var addingRepo by remember { mutableStateOf(false) }
    var repoUrlInput by remember { mutableStateOf("") }
    var trustOnAdd by remember { mutableStateOf(false) }
    var editingSettingsFor by remember { mutableStateOf<ExtensionInstalledUiItem?>(null) }
    var settingsDraft by remember { mutableStateOf("{}") }

    LaunchedEffect(Unit) {
        StillExtensionController.refreshState(context)
    }

    if (errorMsg != null) {
        StillStatusCard(
            title = "Extension error",
            subtitle = errorMsg.orEmpty(),
            actionLabel = "Dismiss",
            onAction = { StillExtensionController.clearNotices() },
            isError = true,
        )
    } else if (statusMsg != null) {
        StillStatusCard(
            title = statusMsg.orEmpty(),
            subtitle = "SDK v${StillExtensionController.sdkVersion()}",
            actionLabel = "OK",
            onAction = { StillExtensionController.clearNotices() },
        )
    }

    SettingRowBlock("extensions.runtime", highlightedKey) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                BasicText(
                    "Native JS Runtime",
                    style = TextStyle(color = palette.ink, fontSize = 14.sp, fontWeight = FontWeight.SemiBold),
                )
                BasicText(
                    "QuickJS-NG · Workers ${poolStats.activeWorkers}/${poolStats.effectiveWorkers} (cap ${poolStats.maxWorkers})" +
                        if (poolStats.throttledForPlayback) " · Throttled" else "",
                    style = TextStyle(color = palette.muted, fontSize = 12.sp),
                )
            }
            StillChip(
                label = "Clear cache",
                selected = false,
                onClick = { scope.launch { StillExtensionController.clearCache(context) } },
            )
        }
    }

    SettingRowBlock("extensions.installed", highlightedKey) {
        BasicText(
            "Installed (${installed.size})",
            style = TextStyle(color = palette.ink, fontSize = 14.sp, fontWeight = FontWeight.SemiBold),
        )
        if (installed.isEmpty()) {
            BasicText(
                "No extensions installed. Add a trusted repository below to browse compatible providers.",
                style = TextStyle(color = palette.muted, fontSize = 12.5.sp),
            )
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                installed.forEachIndexed { index, item ->
                    InstalledExtensionRow(
                        item = item,
                        canMoveUp = index > 0,
                        canMoveDown = index < installed.lastIndex,
                        onToggleEnabled = { enabled ->
                            scope.launch { StillExtensionController.setEnabled(context, item.id, enabled) }
                        },
                        onMoveUp = {
                            val prev = installed[index - 1]
                            scope.launch {
                                StillExtensionController.updatePriority(context, item.id, prev.priority)
                                StillExtensionController.updatePriority(context, prev.id, item.priority)
                            }
                        },
                        onMoveDown = {
                            val next = installed[index + 1]
                            scope.launch {
                                StillExtensionController.updatePriority(context, item.id, next.priority)
                                StillExtensionController.updatePriority(context, next.id, item.priority)
                            }
                        },
                        onRollback = {
                            scope.launch { StillExtensionController.rollback(context, item.id) }
                        },
                        onSettings = {
                            editingSettingsFor = item
                            settingsDraft = item.settingsJson
                        },
                        onRemove = {
                            scope.launch { StillExtensionController.removeExtension(context, item.id) }
                        },
                    )
                }
            }
        }
    }

    val notInstalled = remember(available, installed) {
        val ids = installed.map { it.id }.toSet()
        available.filter { it.id !in ids }
    }
    if (notInstalled.isNotEmpty()) {
        SettingRowBlock("extensions.available", highlightedKey) {
            BasicText(
                "Available (${notInstalled.size})",
                style = TextStyle(color = palette.ink, fontSize = 14.sp, fontWeight = FontWeight.SemiBold),
            )
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                notInstalled.forEach { ext ->
                    val repo = repositories.firstOrNull { r ->
                        r.trustState != ExtensionTrustState.REVOKED
                    }
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(palette.surfaceHigh)
                            .border(1.dp, palette.border, RoundedCornerShape(12.dp))
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            BasicText(
                                "${ext.name} · v${ext.version}",
                                style = TextStyle(color = palette.ink, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            BasicText(
                                ext.description.ifBlank { "SDK ${ext.sdkVersion} · ${ext.networkPermissions.domains.joinToString(", ").ifBlank { "no network" }}" },
                                style = TextStyle(color = palette.muted, fontSize = 11.5.sp),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (repo != null) {
                            StillChip(
                                label = "Install",
                                selected = true,
                                onClick = {
                                    scope.launch {
                                        StillExtensionController.installExtension(context, repo.id, ext.id)
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }
    }

    SettingRowBlock("extensions.repositories", highlightedKey) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BasicText(
                "Repositories (${repositories.size})",
                style = TextStyle(color = palette.ink, fontSize = 14.sp, fontWeight = FontWeight.SemiBold),
            )
            StillChip(
                label = if (addingRepo) "Cancel" else "Add repo",
                selected = addingRepo,
                onClick = { addingRepo = !addingRepo },
            )
        }
        AnimatedVisibility(visible = addingRepo) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(palette.surfaceHigh)
                    .border(1.dp, palette.border, RoundedCornerShape(12.dp))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                SettingsField(
                    value = repoUrlInput,
                    onChange = { repoUrlInput = it.take(512) },
                    hint = "https://example.com/index.json",
                    imeAction = ImeAction.Done,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(palette.surface)
                        .border(1.dp, palette.border, RoundedCornerShape(10.dp))
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                )
                StillSwitchRow(
                    label = "Trust this repository",
                    subtitle = "Only trust sources you control or have audited.",
                    checked = trustOnAdd,
                    onCheckedChange = { trustOnAdd = it },
                )
                SettingsActionButton(
                    label = "Add repository",
                    accent = true,
                    enabled = repoUrlInput.trim().startsWith("https://"),
                    onClick = {
                        val url = repoUrlInput.trim()
                        val trusted = trustOnAdd
                        repoUrlInput = ""
                        trustOnAdd = false
                        addingRepo = false
                        scope.launch {
                            StillExtensionController.addRepository(context, url, trusted)
                        }
                    },
                )
            }
        }
        if (repositories.isEmpty() && !addingRepo) {
            BasicText(
                "Add an HTTPS repository manifest URL. Installed extensions stay usable offline.",
                style = TextStyle(color = palette.muted, fontSize = 12.sp),
            )
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                repositories.forEach { repo ->
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(palette.surfaceHigh)
                            .border(1.dp, palette.border, RoundedCornerShape(12.dp))
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                BasicText(
                                    repo.name,
                                    style = TextStyle(color = palette.ink, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                BasicText(
                                    "${repo.extensionCount} ext · ${repo.trustState.name.lowercase()}" +
                                        if (repo.isSigned) " · signed" else "",
                                    style = TextStyle(
                                        color = if (repo.trustState == ExtensionTrustState.TRUSTED) palette.accent else palette.muted,
                                        fontSize = 11.5.sp,
                                    ),
                                )
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                StillChip(
                                    label = "Refresh",
                                    selected = false,
                                    onClick = { scope.launch { StillExtensionController.refreshRepository(context, repo.id) } },
                                )
                                StillChip(
                                    label = if (repo.trustState == ExtensionTrustState.TRUSTED) "Untrust" else "Trust",
                                    selected = repo.trustState != ExtensionTrustState.TRUSTED,
                                    onClick = {
                                        scope.launch {
                                            StillExtensionController.setRepositoryTrust(
                                                context,
                                                repo.id,
                                                repo.trustState != ExtensionTrustState.TRUSTED,
                                            )
                                        }
                                    },
                                )
                                Box(
                                    Modifier
                                        .size(32.dp)
                                        .clip(CircleShape)
                                        .clickable(role = Role.Button) {
                                            scope.launch { StillExtensionController.removeRepository(context, repo.id) }
                                        },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    StillIcon(AlphaIcon.Delete, palette.muted, Modifier.size(16.dp))
                                }
                            }
                        }
                        if (!repo.lastError.isNullOrBlank()) {
                            BasicText(
                                repo.lastError,
                                style = TextStyle(color = palette.error, fontSize = 11.sp),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }

    val editing = editingSettingsFor
    if (editing != null) {
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(palette.surfaceHigh)
                .border(1.dp, palette.accent, RoundedCornerShape(12.dp))
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            BasicText(
                "Settings · ${editing.name}",
                style = TextStyle(color = palette.ink, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold),
            )
            SettingsField(
                value = settingsDraft,
                onChange = { settingsDraft = it.take(4096) },
                hint = "{}",
                imeAction = ImeAction.Done,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(palette.surface)
                    .border(1.dp, palette.border, RoundedCornerShape(10.dp))
                    .padding(horizontal = 12.dp, vertical = 10.dp),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StillChip(
                    label = "Save",
                    selected = true,
                    onClick = {
                        val id = editing.id
                        val json = settingsDraft.trim().ifBlank { "{}" }
                        editingSettingsFor = null
                        scope.launch { StillExtensionController.saveSettings(context, id, json) }
                    },
                )
                StillChip(
                    label = "Cancel",
                    selected = false,
                    onClick = { editingSettingsFor = null },
                )
            }
        }
    }
}

@Composable
private fun InstalledExtensionRow(
    item: ExtensionInstalledUiItem,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    onToggleEnabled: (Boolean) -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onRollback: () -> Unit,
    onSettings: () -> Unit,
    onRemove: () -> Unit,
) {
    val palette = LocalStillPalette.current
    val healthColor = when (item.healthStatus) {
        ProviderHealthStatus.HEALTHY -> palette.accent
        ProviderHealthStatus.DEGRADED -> Color(0xFFF2CA85)
        ProviderHealthStatus.COOLDOWN, ProviderHealthStatus.BROKEN -> palette.error
    }
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(palette.surfaceHigh)
            .border(1.dp, palette.border, RoundedCornerShape(12.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(healthColor),
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                BasicText(
                    "${item.name} · v${item.version}",
                    style = TextStyle(color = palette.ink, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                BasicText(
                    "${item.healthStatus.name.lowercase()} · ${item.trustState.name.lowercase()}" +
                        if (item.hasUpdate && item.availableVersion != null) " · Update v${item.availableVersion}" else "",
                    style = TextStyle(color = palette.muted, fontSize = 11.5.sp),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            StillChip(
                label = if (item.enabled) "On" else "Off",
                selected = item.enabled,
                onClick = { onToggleEnabled(!item.enabled) },
            )
        }
        if (!item.lastError.isNullOrBlank()) {
            BasicText(
                item.lastError,
                style = TextStyle(color = palette.error, fontSize = 11.sp),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (canMoveUp) {
                Box(
                    Modifier
                        .size(30.dp)
                        .clip(CircleShape)
                        .background(palette.surface)
                        .clickable(role = Role.Button, onClick = onMoveUp),
                    contentAlignment = Alignment.Center,
                ) {
                    StillIcon(AlphaIcon.ArrowUpward, palette.ink, Modifier.size(15.dp))
                }
            }
            if (canMoveDown) {
                Box(
                    Modifier
                        .size(30.dp)
                        .clip(CircleShape)
                        .background(palette.surface)
                        .clickable(role = Role.Button, onClick = onMoveDown),
                    contentAlignment = Alignment.Center,
                ) {
                    StillIcon(AlphaIcon.ArrowDownward, palette.ink, Modifier.size(15.dp))
                }
            }
            Spacer(Modifier.weight(1f))
            if (item.previousVersion != null) {
                StillChip(label = "Rollback", selected = false, onClick = onRollback)
            }
            StillChip(label = "Config", selected = false, onClick = onSettings)
            Spacer(Modifier.width(2.dp))
            Box(
                Modifier
                    .size(30.dp)
                    .clip(CircleShape)
                    .clickable(role = Role.Button, onClick = onRemove),
                contentAlignment = Alignment.Center,
            ) {
                StillIcon(AlphaIcon.Delete, palette.muted, Modifier.size(16.dp))
            }
        }
    }
}
