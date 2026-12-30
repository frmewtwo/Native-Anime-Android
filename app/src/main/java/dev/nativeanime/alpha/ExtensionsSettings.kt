package dev.nativeanime.alpha

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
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

    val uiState by StillExtensionController.uiState.collectAsState()
    val repositories = uiState.repositories
    val installed = uiState.installed
    val availableEntries = uiState.availableEntries
    val poolStats = uiState.poolStats
    val statusMsg = uiState.statusMessage
    val errorMsg = uiState.errorMessage

    var selectedTab by remember { mutableStateOf(0) } // 0=Installed, 1=Available, 2=Repositories
    var showDiagnostics by remember { mutableStateOf(false) }
    var addingRepo by remember { mutableStateOf(false) }
    var repoUrlInput by remember { mutableStateOf("") }
    var trustOnAdd by remember { mutableStateOf(false) }
    var editingSettingsFor by remember { mutableStateOf<ExtensionInstalledUiItem?>(null) }
    var settingsDraft by remember { mutableStateOf("{}") }
    var pendingRemoveRepo by remember { mutableStateOf<Pair<String, String>?>(null) }
    var pendingRemoveExt by remember { mutableStateOf<Pair<String, String>?>(null) }

    val notInstalled = remember(availableEntries, installed) {
        val ids = installed.mapTo(HashSet(installed.size)) { it.id }
        availableEntries.filter { it.id !in ids }
    }

    LaunchedEffect(Unit) {
        StillExtensionController.refreshState(context)
    }

    if (errorMsg != null) {
        StillStatusCard(
            title = "Extension error",
            subtitle = errorMsg,
            actionLabel = "Dismiss",
            onAction = { StillExtensionController.clearNotices() },
            isError = true,
        )
    } else if (statusMsg != null) {
        StillStatusCard(
            title = statusMsg,
            subtitle = "SDK v${uiState.sdkVersion}",
            actionLabel = "OK",
            onAction = { StillExtensionController.clearNotices() },
        )
    }

    // Connected Material 3 Expressive segmented selector.
    val tabs = listOf(
        "Installed (${installed.size})",
        "Available (${notInstalled.size})",
        "Repos (${repositories.size})",
    )
    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        tabs.forEachIndexed { idx, label ->
            val selected = selectedTab == idx
            val shape = if (selected) {
                CircleShape
            } else {
                when (idx) {
                    0 -> RoundedCornerShape(topStart = 20.dp, bottomStart = 20.dp, topEnd = 8.dp, bottomEnd = 8.dp)
                    tabs.lastIndex -> RoundedCornerShape(topStart = 8.dp, bottomStart = 8.dp, topEnd = 20.dp, bottomEnd = 20.dp)
                    else -> RoundedCornerShape(8.dp)
                }
            }
            Box(
                Modifier
                    .weight(1f)
                    .heightIn(min = 42.dp)
                    .clip(shape)
                    .background(if (selected) palette.accent else palette.surfaceHigh)
                    .clickable(role = Role.Tab) { selectedTab = idx }
                    .padding(horizontal = 8.dp, vertical = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                BasicText(
                    label,
                    style = TextStyle(
                        fontFamily = StillTitleFont,
                        color = if (selected) palette.onAccent else palette.ink,
                        fontSize = 12.sp,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }

    if (selectedTab == 0) {
        SettingRowBlock("extensions.installed", highlightedKey) {
            val readiness = uiState.registryStatus.readiness
            if (readiness == uniffi.native_anime_core.RegistryReadiness.CORRUPTED_REGISTRY) {
                StillStatusCard(
                    title = "Extension registry corrupted",
                    subtitle = uiState.registryStatus.detail ?: "The saved extension registry could not be parsed.",
                    actionLabel = "Retry",
                    onAction = { scope.launch { StillExtensionController.refreshState(context) } },
                    isError = true,
                )
            } else if (readiness == uniffi.native_anime_core.RegistryReadiness.MISSING_SCRIPTS) {
                StillStatusCard(
                    title = "Missing extension scripts",
                    subtitle = uiState.registryStatus.detail ?: "One or more installed extension scripts could not be read.",
                    actionLabel = "Refresh",
                    onAction = { scope.launch { StillExtensionController.refreshState(context) } },
                    isError = true,
                )
            } else if (readiness == uniffi.native_anime_core.RegistryReadiness.INIT_FAILED) {
                StillStatusCard(
                    title = "Extension runtime failed to start",
                    subtitle = uiState.registryStatus.detail ?: "Temporary initialization failure.",
                    actionLabel = "Retry",
                    onAction = { scope.launch { StillExtensionController.refreshState(context) } },
                    isError = true,
                )
            } else if (installed.isEmpty()) {
                StillStatusCard(
                    title = "No extensions installed",
                    subtitle = "Switch to Available or add a trusted repository to browse compatible providers.",
                    actionLabel = "Add repo",
                    onAction = {
                        selectedTab = 2
                        addingRepo = true
                    },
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
                            onTrustAndEnable = item.repositoryId?.let { repoId ->
                                {
                                    scope.launch {
                                        StillExtensionController.setRepositoryTrust(context, repoId, true)
                                        StillExtensionController.setEnabled(context, item.id, true)
                                    }
                                }
                            },
                            onResetCooldown = {
                                scope.launch { StillExtensionController.resetProviderHealth(context, item.id) }
                            },
                            onMoveUp = {
                                val reordered = installed.map { it.id }.toMutableList().apply {
                                    val moved = removeAt(index)
                                    add(index - 1, moved)
                                }
                                scope.launch {
                                    StillExtensionController.reorderPriorities(context, reordered)
                                }
                            },
                            onMoveDown = {
                                val reordered = installed.map { it.id }.toMutableList().apply {
                                    val moved = removeAt(index)
                                    add(index + 1, moved)
                                }
                                scope.launch {
                                    StillExtensionController.reorderPriorities(context, reordered)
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
                                pendingRemoveExt = item.id to item.name
                            },
                        )
                    }
                }
            }
        }
    }

    if (selectedTab == 1 && notInstalled.isEmpty()) {
        StillStatusCard(
            title = "All caught up",
            subtitle = if (repositories.isEmpty()) {
                "Add a trusted repository first to see available extensions."
            } else {
                "Every extension from your repositories is already installed."
            },
            actionLabel = if (repositories.isEmpty()) "Add repo" else "Refresh",
            onAction = {
                if (repositories.isEmpty()) {
                    selectedTab = 2
                    addingRepo = true
                } else {
                    scope.launch {
                        repositories.forEach { StillExtensionController.refreshRepository(context, it.id) }
                    }
                }
            },
        )
    }

    if (selectedTab == 1 && notInstalled.isNotEmpty()) {
        SettingRowBlock("extensions.available", highlightedKey) {
            BasicText(
                "Available (${notInstalled.size})",
                style = TextStyle(fontFamily = StillTitleFont, color = palette.ink, fontSize = 14.sp, fontWeight = FontWeight.Bold),
            )
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                notInstalled.forEachIndexed { index, ext ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(stillGroupedItemShape(index, notInstalled.size))
                            .background(palette.surfaceHigh)
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            BasicText(
                                "${ext.name} · v${ext.version}",
                                style = TextStyle(fontFamily = StillTitleFont, color = palette.ink, fontSize = 13.5.sp, fontWeight = FontWeight.Bold),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val repoLabel = "${ext.repoName} (${ext.trustState.name.lowercase()})"
                            BasicText(
                                if (ext.description.isNotBlank()) "$repoLabel · ${ext.description}"
                                else "$repoLabel · SDK ${ext.sdkVersion} · ${ext.domains.joinToString(", ").ifBlank { "no network" }}",
                                style = StillTextStyles.description.copy(color = palette.muted, fontSize = 11.5.sp),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        StillChip(
                            label = if (ext.trustState == ExtensionTrustState.TRUSTED) "Install" else "Install (untrusted)",
                            selected = ext.trustState == ExtensionTrustState.TRUSTED,
                            onClick = {
                                scope.launch {
                                    StillExtensionController.installExtension(context, ext.repoId, ext.id)
                                }
                            },
                        )
                    }
                }
            }
        }
    }

    if (selectedTab == 2) {
        SettingRowBlock("extensions.repositories", highlightedKey) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BasicText(
                "Repositories (${repositories.size})",
                style = TextStyle(fontFamily = StillTitleFont, color = palette.ink, fontSize = 14.sp, fontWeight = FontWeight.Bold),
            )
            StillChip(
                label = "Add repo",
                selected = addingRepo,
                onClick = { addingRepo = true },
            )
        }
        if (repositories.isEmpty()) {
            BasicText(
                "Add an HTTPS repository manifest URL. Installed extensions stay usable offline.",
                style = StillTextStyles.description.copy(color = palette.muted),
            )
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                repositories.forEachIndexed { index, repo ->
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .clip(stillGroupedItemShape(index, repositories.size))
                            .background(palette.surfaceHigh)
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
                                    style = TextStyle(fontFamily = StillTitleFont, color = palette.ink, fontSize = 13.5.sp, fontWeight = FontWeight.Bold),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                BasicText(
                                    "${repo.extensionCount} ext · ${repo.trustState.name.lowercase()}" +
                                        if (repo.isSigned) " · signed" else "",
                                    style = TextStyle(
                                        fontFamily = StillTitleFont,
                                        color = if (repo.trustState == ExtensionTrustState.TRUSTED) palette.positive else palette.muted,
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.Medium,
                                    ),
                                )
                            }
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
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
                                        .size(48.dp)
                                        .clip(CircleShape)
                                        .clickable(role = Role.Button) {
                                            pendingRemoveRepo = repo.id to repo.name
                                        },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    StillIcon(AlphaIcon.Delete, palette.muted, Modifier.size(18.dp))
                                }
                            }
                        }
                        if (!repo.lastError.isNullOrBlank()) {
                            BasicText(
                                repo.lastError,
                                style = StillTextStyles.description.copy(color = palette.error, fontSize = 11.5.sp),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
        }
    }

    // Compact expandable runtime diagnostics so normal users aren't overwhelmed.
    SettingRowBlock("extensions.runtime", highlightedKey) {
        Row(
            Modifier
                .fillMaxWidth()
                .clickable(role = Role.Button) { showDiagnostics = !showDiagnostics }
                .padding(vertical = 2.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BasicText(
                "Runtime diagnostics",
                style = TextStyle(fontFamily = StillTitleFont, color = palette.ink, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold),
            )
            BasicText(
                if (showDiagnostics) "Hide" else "Show",
                style = TextStyle(color = palette.accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold),
            )
        }
        AnimatedVisibility(visible = showDiagnostics) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    BasicText(
                        "QuickJS-NG · SDK v${uiState.sdkVersion}",
                        style = TextStyle(color = palette.ink, fontSize = 12.5.sp, fontWeight = FontWeight.Medium),
                    )
                    BasicText(
                        "Workers ${poolStats.activeWorkers}/${poolStats.effectiveWorkers} (cap ${poolStats.maxWorkers})" +
                            " · Warm ${poolStats.warmRuntimes} · Queued ${poolStats.queuedTasks}" +
                            if (poolStats.throttledForPlayback) " · Throttled" else "",
                        style = TextStyle(color = palette.muted, fontSize = 11.5.sp),
                    )
                }
                StillChip(
                    label = "Clear cache",
                    selected = false,
                    onClick = { scope.launch { StillExtensionController.clearCache(context) } },
                )
            }
        }
    }

    if (addingRepo) {
        androidx.compose.ui.window.Dialog(
            onDismissRequest = { addingRepo = false },
            properties = androidx.compose.ui.window.DialogProperties(
                usePlatformDefaultWidth = false,
                decorFitsSystemWindows = false,
            ),
        ) {
            StillSheet(
                onDismiss = { addingRepo = false },
                eyebrow = "Extensions",
                title = "Add repository",
                scrollableContent = true,
            ) {
                SettingsField(
                    value = repoUrlInput,
                    onChange = { repoUrlInput = it.take(512) },
                    hint = "https://example.com/index.json",
                    imeAction = ImeAction.Done,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(palette.surfaceHigh)
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                )
                StillSwitchRow(
                    label = "Trust this repository",
                    subtitle = "Only trust sources you control or have audited.",
                    checked = trustOnAdd,
                    grouped = true,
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
    }

    val editing = editingSettingsFor
    if (editing != null) {
        androidx.compose.ui.window.Dialog(
            onDismissRequest = { editingSettingsFor = null },
            properties = androidx.compose.ui.window.DialogProperties(
                usePlatformDefaultWidth = false,
                decorFitsSystemWindows = false,
            ),
        ) {
            StillSheet(
                onDismiss = { editingSettingsFor = null },
                eyebrow = "Extension config",
                title = editing.name,
                scrollableContent = true,
            ) {
                SettingsField(
                    value = settingsDraft,
                    onChange = { settingsDraft = it.take(4096) },
                    hint = "{}",
                    imeAction = ImeAction.Done,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(palette.surfaceHigh)
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                )
                SettingsActionButton(
                    label = "Save config",
                    accent = true,
                    onClick = {
                        val id = editing.id
                        val json = settingsDraft.trim().ifBlank { "{}" }
                        editingSettingsFor = null
                        scope.launch { StillExtensionController.saveSettings(context, id, json) }
                    },
                )
            }
        }
    }

    val removeRepoTarget = pendingRemoveRepo
    if (removeRepoTarget != null) {
        androidx.compose.ui.window.Dialog(
            onDismissRequest = { pendingRemoveRepo = null },
            properties = androidx.compose.ui.window.DialogProperties(
                usePlatformDefaultWidth = false,
                decorFitsSystemWindows = false,
            ),
        ) {
            StillConfirmDialog(
                title = "Remove repository?",
                message = "Remove ${removeRepoTarget.second}? Extensions already installed remain on this device.",
                confirmLabel = "Remove",
                destructive = true,
                onDismiss = { pendingRemoveRepo = null },
                onConfirm = {
                    pendingRemoveRepo = null
                    scope.launch { StillExtensionController.removeRepository(context, removeRepoTarget.first) }
                },
            )
        }
    }

    val removeExtTarget = pendingRemoveExt
    if (removeExtTarget != null) {
        androidx.compose.ui.window.Dialog(
            onDismissRequest = { pendingRemoveExt = null },
            properties = androidx.compose.ui.window.DialogProperties(
                usePlatformDefaultWidth = false,
                decorFitsSystemWindows = false,
            ),
        ) {
            StillConfirmDialog(
                title = "Remove extension?",
                message = "Uninstall ${removeExtTarget.second} and clear its local configuration?",
                confirmLabel = "Uninstall",
                destructive = true,
                onDismiss = { pendingRemoveExt = null },
                onConfirm = {
                    pendingRemoveExt = null
                    scope.launch { StillExtensionController.removeExtension(context, removeExtTarget.first) }
                },
            )
        }
    }
}

@Composable
private fun InstalledExtensionRow(
    item: ExtensionInstalledUiItem,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    onToggleEnabled: (Boolean) -> Unit,
    onTrustAndEnable: (() -> Unit)? = null,
    onResetCooldown: () -> Unit = {},
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onRollback: () -> Unit,
    onSettings: () -> Unit,
    onRemove: () -> Unit,
) {
    val palette = LocalStillPalette.current
    val healthBg = when (item.healthStatus) {
        ProviderHealthStatus.HEALTHY -> palette.positiveContainer.copy(alpha = 0.7f)
        ProviderHealthStatus.DEGRADED -> palette.highlight.copy(alpha = 0.2f)
        ProviderHealthStatus.COOLDOWN, ProviderHealthStatus.BROKEN -> palette.errorContainer.copy(alpha = 0.75f)
    }
    val healthColor = when (item.healthStatus) {
        ProviderHealthStatus.HEALTHY -> palette.positive
        ProviderHealthStatus.DEGRADED -> palette.highlight
        ProviderHealthStatus.COOLDOWN, ProviderHealthStatus.BROKEN -> palette.error
    }
    val healthIcon = when (item.healthStatus) {
        ProviderHealthStatus.HEALTHY -> AlphaIcon.CheckCircle
        ProviderHealthStatus.DEGRADED -> AlphaIcon.Info
        ProviderHealthStatus.COOLDOWN, ProviderHealthStatus.BROKEN -> AlphaIcon.Error
    }
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(palette.surfaceHigh)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        StillSwitchRow(
            label = "${item.name} · v${item.version}",
            subtitle = "${item.trustState.name.lowercase()} · ${item.lifecycleState.name.lowercase()}" +
                if (item.hasUpdate && item.availableVersion != null) " · Update v${item.availableVersion}" else "",
            checked = item.enabled,
            grouped = true,
            onCheckedChange = onToggleEnabled,
        )
        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                Modifier
                    .clip(CircleShape)
                    .background(healthBg)
                    .padding(horizontal = 9.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                StillIcon(healthIcon, healthColor, Modifier.size(13.dp))
                val healthLabel = if (item.healthStatus == ProviderHealthStatus.COOLDOWN && item.cooldownRemainingSecs > 0L) {
                    "Cooldown (${item.cooldownRemainingSecs}s)"
                } else {
                    item.healthStatus.name.lowercase().replaceFirstChar { it.uppercase() }
                }
                BasicText(
                    healthLabel,
                    style = TextStyle(fontFamily = StillTitleFont, color = healthColor, fontSize = 11.sp, fontWeight = FontWeight.Bold),
                )
            }
            if (item.healthStatus == ProviderHealthStatus.COOLDOWN || item.healthStatus == ProviderHealthStatus.BROKEN) {
                StillChip(label = "Clear cooldown", selected = false, onClick = onResetCooldown)
            }
            if (item.trustState != ExtensionTrustState.TRUSTED && onTrustAndEnable != null) {
                StillChip(label = "Trust & Enable", selected = true, onClick = onTrustAndEnable)
            }
        }
        if (item.domains.isNotEmpty()) {
            BasicText(
                "Domains: ${item.domains.joinToString(", ")}",
                style = StillTextStyles.description.copy(color = palette.muted, fontSize = 11.sp),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (!item.lastError.isNullOrBlank()) {
            BasicText(
                item.lastError,
                style = StillTextStyles.description.copy(color = palette.error, fontSize = 11.5.sp),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (canMoveUp) {
                Box(
                    Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .clickable(role = Role.Button, onClick = onMoveUp),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        Modifier.size(34.dp).clip(CircleShape).background(palette.surface),
                        contentAlignment = Alignment.Center,
                    ) {
                        StillIcon(AlphaIcon.ArrowUpward, palette.ink, Modifier.size(16.dp))
                    }
                }
            }
            if (canMoveDown) {
                Box(
                    Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .clickable(role = Role.Button, onClick = onMoveDown),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        Modifier.size(34.dp).clip(CircleShape).background(palette.surface),
                        contentAlignment = Alignment.Center,
                    ) {
                        StillIcon(AlphaIcon.ArrowDownward, palette.ink, Modifier.size(16.dp))
                    }
                }
            }
            Spacer(Modifier.weight(1f))
            if (item.previousVersion != null) {
                StillChip(label = "Rollback", selected = false, onClick = onRollback)
            }
            StillChip(label = "Config", selected = false, onClick = onSettings)
            Box(
                Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .clickable(role = Role.Button, onClick = onRemove),
                contentAlignment = Alignment.Center,
            ) {
                StillIcon(AlphaIcon.Delete, palette.muted, Modifier.size(18.dp))
            }
        }
    }
}
