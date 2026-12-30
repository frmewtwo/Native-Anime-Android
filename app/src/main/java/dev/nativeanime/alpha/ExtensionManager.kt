package dev.nativeanime.alpha

import android.app.ActivityManager
import android.content.Context
import android.net.Uri
import androidx.compose.runtime.Immutable
import androidx.media3.common.MimeTypes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import uniffi.native_anime_core.AnimeMatch
import uniffi.native_anime_core.AnimeMatchCandidate
import uniffi.native_anime_core.AnimeQuery
import uniffi.native_anime_core.AudioVariant
import uniffi.native_anime_core.AvailableExtensionRecord
import uniffi.native_anime_core.DiscoveryOperationHandle
import uniffi.native_anime_core.DiscoveryResult
import uniffi.native_anime_core.DiscoveryUpdate
import uniffi.native_anime_core.EpisodeDiscoveryRequest
import uniffi.native_anime_core.EpisodeDiscoverySnapshot
import uniffi.native_anime_core.EpisodeProviderRoster
import uniffi.native_anime_core.ExtensionDiscoveryListener
import uniffi.native_anime_core.ExtensionDeviceConfig
import uniffi.native_anime_core.ExtensionException
import uniffi.native_anime_core.ExtensionLifecycleState
import uniffi.native_anime_core.ExtensionManifest
import uniffi.native_anime_core.ExtensionStateSnapshot
import uniffi.native_anime_core.ExtensionTrustState
import uniffi.native_anime_core.InstalledExtensionRecord
import uniffi.native_anime_core.PlaybackSource
import uniffi.native_anime_core.ProgressiveDiscoveryRequest
import uniffi.native_anime_core.ProviderHealthStatus
import uniffi.native_anime_core.RegistryReadiness
import uniffi.native_anime_core.RegistryStatusSnapshot
import uniffi.native_anime_core.RepositoryRecord
import uniffi.native_anime_core.RuntimePoolStats
import uniffi.native_anime_core.StreamPreferences
import uniffi.native_anime_core.StreamTransport
import uniffi.native_anime_core.TaskPriority
import uniffi.native_anime_core.addExtensionRepository
import uniffi.native_anime_core.cancelExtensionRequest
import uniffi.native_anime_core.clearExtensionCache
import uniffi.native_anime_core.clearExtensionMatchPin
import uniffi.native_anime_core.createDiscoveryOperationHandle
import uniffi.native_anime_core.discoverExtensionEpisodes
import uniffi.native_anime_core.discoverExtensionSources
import uniffi.native_anime_core.discoverExtensionSourcesProgressively
import uniffi.native_anime_core.getCachedExtensionEpisodes
import uniffi.native_anime_core.getCachedExtensionEpisodesMemory
import uniffi.native_anime_core.getEpisodeProviderRoster
import uniffi.native_anime_core.getExtensionAvailabilityGeneration
import uniffi.native_anime_core.getExtensionStateSnapshot
import uniffi.native_anime_core.initializeExtensionBackend
import uniffi.native_anime_core.installExtensionFromRepository
import uniffi.native_anime_core.invalidateExtensionEpisodeAvailability
import uniffi.native_anime_core.notifyExtensionMemoryPressure
import uniffi.native_anime_core.pinExtensionMatch
import uniffi.native_anime_core.promoteExtensionEpisodeDiscovery
import uniffi.native_anime_core.refreshExtensionRepository
import uniffi.native_anime_core.removeExtensionRepository
import uniffi.native_anime_core.removeInstalledExtension
import uniffi.native_anime_core.reorderExtensionPriorities
import uniffi.native_anime_core.resetExtensionProviderHealth
import uniffi.native_anime_core.rollbackInstalledExtension
import uniffi.native_anime_core.searchExtensionCandidates
import uniffi.native_anime_core.setExtensionActivePlayback
import uniffi.native_anime_core.setExtensionRepositoryTrust
import uniffi.native_anime_core.setInstalledExtensionEnabled
import uniffi.native_anime_core.setInstalledExtensionPriority
import uniffi.native_anime_core.setInstalledExtensionSettings
import java.io.File

@Immutable
internal data class ExtensionSourceOption(
    val id: String,
    val providerId: String,
    val providerName: String,
    val url: String,
    val transportLabel: String,
    val mimeType: String,
    val audioLabel: String,
    val serverLabel: String?,
    val qualityLabel: String?,
    val headers: Map<String, String>,
    val subtitles: List<ExternalPlaybackSubtitle>,
    val expiresAtMs: ULong? = null,
    val canRefresh: Boolean = false,
    val refreshToken: String? = null,
    val serverId: String? = null,
)

@Immutable
internal data class ExtensionRepoUiItem(
    val id: String,
    val url: String,
    val name: String,
    val description: String,
    val trustState: ExtensionTrustState,
    val extensionCount: Int,
    val lastError: String?,
    val isSigned: Boolean,
)

@Immutable
internal data class ExtensionInstalledUiItem(
    val id: String,
    val name: String,
    val description: String,
    val version: String,
    val author: String,
    val enabled: Boolean,
    val priority: Int,
    val trustState: ExtensionTrustState,
    val healthStatus: ProviderHealthStatus,
    val hasUpdate: Boolean,
    val availableVersion: String?,
    val previousVersion: String?,
    val lastError: String?,
    val settingsJson: String,
    val domains: List<String>,
    val repositoryId: String? = null,
    val lifecycleState: ExtensionLifecycleState = ExtensionLifecycleState.REGISTERED,
    val cooldownRemainingSecs: Long = 0L,
)

@Immutable
internal data class ExtensionAvailableUiItem(
    val id: String,
    val name: String,
    val description: String,
    val version: String,
    val sdkVersion: String,
    val author: String,
    val repoId: String,
    val repoName: String,
    val trustState: ExtensionTrustState,
    val domains: List<String>,
    val isInstalled: Boolean,
    val isUpdate: Boolean,
)

@Immutable
internal data class ExtensionPoolUiStats(
    val maxWorkers: Int = 1,
    val effectiveWorkers: Int = 1,
    val activeWorkers: Int = 0,
    val warmRuntimes: Int = 0,
    val queuedTasks: Int = 0,
    val throttledForPlayback: Boolean = false,
)

@Immutable
internal data class ExtensionUiSnapshot(
    val sdkVersion: String = "1.0.0",
    val registryGeneration: Long = -1L,
    val registryStatus: RegistryStatusSnapshot = defaultRegistryStatus(),
    val repositories: List<ExtensionRepoUiItem> = emptyList(),
    val installed: List<ExtensionInstalledUiItem> = emptyList(),
    val availableEntries: List<ExtensionAvailableUiItem> = emptyList(),
    val poolStats: ExtensionPoolUiStats = ExtensionPoolUiStats(),
    val statusMessage: String? = null,
    val errorMessage: String? = null,
)

internal fun defaultRegistryStatus(
    readiness: RegistryReadiness = RegistryReadiness.UNINITIALIZED,
    detail: String? = null,
): RegistryStatusSnapshot = RegistryStatusSnapshot(
    readiness = readiness,
    sdkVersion = "1.0.0",
    registryGeneration = 0uL,
    availabilityGeneration = 0uL,
    installedCount = 0u,
    enabledCount = 0u,
    healthyEnabledCount = 0u,
    missingScriptIds = emptyList(),
    detail = detail,
)

/**
 * Pure policy helpers testable on the JVM without loading the native library.
 */
internal object ExtensionSourcePolicy {
    fun audioVariantForPreference(preference: String?): AudioVariant = when (preference?.trim()?.lowercase()) {
        "ja", "jpn", "sub", "japanese" -> AudioVariant.SUB
        "en", "eng", "dub", "english" -> AudioVariant.DUB
        else -> AudioVariant.UNKNOWN
    }

    fun mimeTypeForTransport(transport: StreamTransport): String = when (transport) {
        StreamTransport.HLS -> MimeTypes.APPLICATION_M3U8
        StreamTransport.DASH -> MimeTypes.APPLICATION_MPD
        StreamTransport.MP4 -> MimeTypes.VIDEO_MP4
    }

    fun transportLabel(transport: StreamTransport): String = when (transport) {
        StreamTransport.HLS -> "HLS"
        StreamTransport.DASH -> "DASH"
        StreamTransport.MP4 -> "MP4"
    }

    fun mapPlaybackSource(source: PlaybackSource): ExtensionSourceOption? {
        if (!isValidStreamUri(source.url)) return null
        val lowerPath = source.url.substringBefore('?').lowercase()
        if (lowerPath.endsWith(".html") || lowerPath.endsWith(".htm") || lowerPath.contains("/embed/")) {
            return null
        }
        val headers = source.headers.associate { it.name to it.value }
        val subs = source.subtitles.mapNotNull { track ->
            if (!isValidStreamUri(track.url)) return@mapNotNull null
            ExternalPlaybackSubtitle(
                uri = Uri.parse(track.url),
                language = track.language,
                label = track.label,
                isDefault = track.isDefault,
                format = track.format,
            )
        }
        val audioLabel = when (source.audio) {
            AudioVariant.SUB -> "SUB"
            AudioVariant.DUB -> "DUB"
            AudioVariant.UNKNOWN -> "Auto"
        }
        return ExtensionSourceOption(
            id = "${source.providerId}|${source.serverId ?: "default"}|${source.url.hashCode()}",
            providerId = source.providerId,
            providerName = source.providerName,
            url = source.url,
            transportLabel = transportLabel(source.transport),
            mimeType = mimeTypeForTransport(source.transport),
            audioLabel = audioLabel,
            serverLabel = source.serverName ?: source.serverId,
            qualityLabel = source.quality,
            headers = headers,
            subtitles = subs,
            expiresAtMs = source.expiresAtMs,
            canRefresh = source.canRefresh,
            refreshToken = source.refreshToken,
            serverId = source.serverId,
        )
    }

    fun mapRepository(record: RepositoryRecord): ExtensionRepoUiItem = ExtensionRepoUiItem(
        id = record.id,
        url = record.url,
        name = record.name,
        description = record.description,
        trustState = record.trustState,
        extensionCount = record.extensionCount.toInt(),
        lastError = record.lastError,
        isSigned = !record.publisherKeyHex.isNullOrBlank(),
    )

    fun mapInstalled(record: InstalledExtensionRecord): ExtensionInstalledUiItem = ExtensionInstalledUiItem(
        id = record.manifest.id,
        name = record.manifest.name,
        description = record.manifest.description,
        version = record.manifest.version,
        author = record.manifest.author,
        enabled = record.enabled,
        priority = record.priority,
        trustState = record.trustState,
        healthStatus = record.healthStatus,
        hasUpdate = record.hasUpdate,
        availableVersion = record.availableVersion,
        previousVersion = record.previousVersion,
        lastError = record.lastError,
        settingsJson = record.settingsJson,
        domains = record.manifest.networkPermissions.domains,
        repositoryId = record.repositoryId,
        lifecycleState = record.lifecycleState,
        cooldownRemainingSecs = record.cooldownRemainingSecs.toLong(),
    )

    fun mapAvailableEntry(record: AvailableExtensionRecord): ExtensionAvailableUiItem = ExtensionAvailableUiItem(
        id = record.manifest.id,
        name = record.manifest.name,
        description = record.manifest.description,
        version = record.manifest.version,
        sdkVersion = record.manifest.sdkVersion,
        author = record.manifest.author,
        repoId = record.repositoryId,
        repoName = record.repositoryName,
        trustState = record.trustState,
        domains = record.manifest.networkPermissions.domains,
        isInstalled = record.isInstalled,
        isUpdate = record.isUpdate,
    )

    fun mapPoolStats(stats: RuntimePoolStats): ExtensionPoolUiStats = ExtensionPoolUiStats(
        maxWorkers = stats.maxWorkers.toInt(),
        effectiveWorkers = stats.effectiveWorkers.toInt(),
        activeWorkers = stats.activeWorkers.toInt(),
        warmRuntimes = stats.warmRuntimes.toInt(),
        queuedTasks = stats.queuedTasks.toInt(),
        throttledForPlayback = stats.activePlaybackThrottled,
    )

    fun formatExtensionError(error: Throwable): String = when (error) {
        is ExtensionException.InitFailed -> error.detail
        is ExtensionException.IncompatibleSdk -> error.detail
        is ExtensionException.InvalidManifest -> error.detail
        is ExtensionException.Untrusted -> error.detail
        is ExtensionException.PermissionViolation -> error.detail
        is ExtensionException.Timeout -> error.detail
        is ExtensionException.MemoryLimit -> error.detail
        is ExtensionException.NetworkTimeout -> error.detail
        is ExtensionException.RateLimited -> error.detail
        is ExtensionException.ProviderUnavailable -> error.detail
        is ExtensionException.AnimeNotFound -> error.detail
        is ExtensionException.EpisodeUnavailable -> error.detail
        is ExtensionException.AudioUnavailable -> error.detail
        is ExtensionException.UnsupportedMedia -> error.detail
        is ExtensionException.ExpiredStream -> error.detail
        is ExtensionException.IntegrityMismatch -> error.detail
        is ExtensionException.RepositoryFailed -> error.detail
        is ExtensionException.QueueFull -> error.detail
        is ExtensionException.Cancelled -> "Cancelled"
        is ExtensionException.Internal -> error.detail
        else -> error.message ?: "Extension operation failed"
    }
}

/**
 * Lazy, lifecycle-aware controller isolating extension state from Home and playback timelines.
 * Performs zero JavaScript execution during application startup.
 */
internal class StartupSingleFlight(private val scope: CoroutineScope) {
    private var current: Deferred<Boolean>? = null
    private var ready = false

    suspend fun await(initialize: () -> Boolean): Boolean {
        val job = synchronized(this) {
            if (ready) return true
            current ?: scope.async(start = CoroutineStart.LAZY) {
                initialize().also { result -> synchronized(this@StartupSingleFlight) { ready = result } }
            }.also { current = it }
        }
        try {
            return job.await()
        } finally {
            if (job.isCompleted) synchronized(this) {
                if (current === job) current = null
            }
        }
    }
}

internal object StillExtensionController {
    @Volatile
    private var backendConfigured = false

    private val _registryStatus = MutableStateFlow(defaultRegistryStatus())
    val registryStatus: StateFlow<RegistryStatusSnapshot> = _registryStatus.asStateFlow()

    private val _uiState = MutableStateFlow(ExtensionUiSnapshot())
    val uiState: StateFlow<ExtensionUiSnapshot> = _uiState.asStateFlow()

    fun sdkVersion(): String = _registryStatus.value.sdkVersion

    private fun updateNotices(
        statusMessage: String? = _uiState.value.statusMessage,
        errorMessage: String? = _uiState.value.errorMessage,
    ) {
        _uiState.value = _uiState.value.copy(
            statusMessage = statusMessage,
            errorMessage = errorMessage,
        )
    }

    private fun publishRegistryStatus(status: RegistryStatusSnapshot) {
        _registryStatus.value = status
        _uiState.value = _uiState.value.copy(
            sdkVersion = status.sdkVersion,
            registryGeneration = status.registryGeneration.toLong(),
            registryStatus = status,
        )
    }

    private val lifecycleScope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val signalScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val initialization = StartupSingleFlight(lifecycleScope)
    private val warmupScheduled = java.util.concurrent.atomic.AtomicBoolean()
    private val foregroundExtensionUse = java.util.concurrent.atomic.AtomicBoolean()
    @Volatile private var startupMemoryPressure = 0
    @Volatile private var startupThermalSevere = false

    suspend fun ensureInitialized(context: Context): RegistryStatusSnapshot {
        if (backendConfigured) return _registryStatus.value
        val app = context.applicationContext
        initialization.await {
            publishRegistryStatus(defaultRegistryStatus(readiness = RegistryReadiness.INITIALIZING))
            val trace = StartupLatency.begin()
            val started = android.os.SystemClock.elapsedRealtime()
            try {
                val am = app.getSystemService(ActivityManager::class.java)
                val memInfo = ActivityManager.MemoryInfo()
                am?.getMemoryInfo(memInfo)
                val status = initializeExtensionBackend(
                    storageDir = File(app.filesDir, "extensions-v1").absolutePath,
                    cacheDir = File(app.cacheDir, "extensions-cache-v1").absolutePath,
                    deviceConfig = ExtensionDeviceConfig(
                        totalRamMb = (memInfo.totalMem / (1024L * 1024L)).coerceAtLeast(1024L).toULong(),
                        cpuCores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1).toUInt(),
                        isLowRamDevice = am?.isLowRamDevice == true,
                    ),
                )
                publishRegistryStatus(status)
                val ok = status.readiness != RegistryReadiness.INIT_FAILED
                backendConfigured = ok
                if (ok) {
                    if (startupMemoryPressure > 0) notifyExtensionMemoryPressure(startupMemoryPressure.toUInt())
                    if (startupThermalSevere) uniffi.native_anime_core.setExtensionThermalSevere(true)
                }
                trace.span("extension-native-initialize", started)
                ok
            } catch (cancelled: CancellationException) {
                if (!backendConfigured) {
                    publishRegistryStatus(defaultRegistryStatus(readiness = RegistryReadiness.UNINITIALIZED))
                }
                throw cancelled
            } catch (error: Exception) {
                val detail = ExtensionSourcePolicy.formatExtensionError(error)
                publishRegistryStatus(defaultRegistryStatus(readiness = RegistryReadiness.INIT_FAILED, detail = detail))
                android.util.Log.w("StillExtensions", "Extension runtime initialization failed", error)
                false
            }
        }
        return _registryStatus.value
    }

    fun warmUpAfterHomeFrame(context: Context) {
        if (foregroundExtensionUse.get() || startupMemoryPressure >= 10 || startupThermalSevere ||
            !warmupScheduled.compareAndSet(false, true)
        ) return
        val app = context.applicationContext
        lifecycleScope.launch {
            val status = ensureInitialized(app)
            if (status.readiness != RegistryReadiness.READY ||
                foregroundExtensionUse.get() ||
                startupMemoryPressure >= 10 ||
                startupThermalSevere
            ) return@launch
            val trace = StartupLatency.begin()
            try {
                uniffi.native_anime_core.warmUpExtensionProvider(trace.id.toULong())
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: uniffi.native_anime_core.ExtensionException) {
                // Providers requiring network initialization are prepared on demand.
            }
        }
    }

    private fun promoteStartupWarmup() {
        foregroundExtensionUse.set(true)
        runCatching { uniffi.native_anime_core.promoteExtensionWarmup() }
    }

    fun onThermalStatus(severe: Boolean) {
        startupThermalSevere = severe
        if (backendConfigured) signalScope.launch {
            uniffi.native_anime_core.setExtensionThermalSevere(startupThermalSevere)
        }
    }

    fun setActivePlaybackIfInitialized(active: Boolean) {
        if (!backendConfigured) return
        signalScope.launch { runCatching { setExtensionActivePlayback(active) } }
    }

    fun onMemoryPressureIfInitialized(level: Int) {
        startupMemoryPressure = level.coerceAtLeast(0)
        if (!backendConfigured) return
        signalScope.launch { runCatching { notifyExtensionMemoryPressure(level.coerceAtLeast(0).toUInt()) } }
    }

    fun onAppForeground(context: Context) {
        if (startupMemoryPressure < 10) return
        val app = context.applicationContext
        signalScope.launch {
            val manager = app.getSystemService(ActivityManager::class.java) ?: return@launch
            val memory = ActivityManager.MemoryInfo().also(manager::getMemoryInfo)
            if (!memory.lowMemory) {
                startupMemoryPressure = 0
                if (backendConfigured) notifyExtensionMemoryPressure(0u)
            }
        }
    }

    suspend fun refreshState(context: Context) = withContext(Dispatchers.IO) {
        val status = ensureInitialized(context)
        if (!backendConfigured) {
            updateNotices(errorMessage = status.detail ?: "Extension runtime failed to initialize")
            return@withContext
        }
        try {
            val snapshot = getExtensionStateSnapshot()
            val repos = snapshot.repositories.map(ExtensionSourcePolicy::mapRepository)
            val current = snapshot.installed.map(ExtensionSourcePolicy::mapInstalled)
            val entries = snapshot.availableEntries.map(ExtensionSourcePolicy::mapAvailableEntry)
            val stats = ExtensionSourcePolicy.mapPoolStats(snapshot.poolStats)
            val currentNotices = _uiState.value
            _registryStatus.value = snapshot.registryStatus
            _uiState.value = ExtensionUiSnapshot(
                sdkVersion = snapshot.sdkVersion,
                registryGeneration = snapshot.registryGeneration.toLong(),
                registryStatus = snapshot.registryStatus,
                repositories = repos,
                installed = current,
                availableEntries = entries,
                poolStats = stats,
                statusMessage = currentNotices.statusMessage,
                errorMessage = currentNotices.errorMessage,
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            android.util.Log.w("StillExtensions", "Failed refreshing extension state", error)
            updateNotices(errorMessage = ExtensionSourcePolicy.formatExtensionError(error))
        }
    }

    suspend fun addRepository(context: Context, url: String, trusted: Boolean) = withContext(Dispatchers.IO) {
        ensureInitialized(context)
        updateNotices(statusMessage = "Adding repository…", errorMessage = null)
        try {
            val repo = addExtensionRepository(url.trim(), trusted)
            updateNotices(statusMessage = "Added ${repo.name} (${repo.extensionCount} extensions)", errorMessage = null)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            updateNotices(statusMessage = null, errorMessage = ExtensionSourcePolicy.formatExtensionError(error))
        }
        refreshState(context)
    }

    suspend fun refreshRepository(context: Context, repoId: String) = withContext(Dispatchers.IO) {
        ensureInitialized(context)
        updateNotices(statusMessage = "Refreshing repository…", errorMessage = null)
        try {
            val repo = refreshExtensionRepository(repoId)
            updateNotices(statusMessage = "Refreshed ${repo.name}", errorMessage = null)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            updateNotices(statusMessage = null, errorMessage = ExtensionSourcePolicy.formatExtensionError(error))
        }
        refreshState(context)
    }

    suspend fun setRepositoryTrust(context: Context, repoId: String, trusted: Boolean) = withContext(Dispatchers.IO) {
        ensureInitialized(context)
        updateNotices(errorMessage = null)
        try {
            setExtensionRepositoryTrust(
                repoId,
                if (trusted) ExtensionTrustState.TRUSTED else ExtensionTrustState.UNVERIFIED,
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            updateNotices(errorMessage = ExtensionSourcePolicy.formatExtensionError(error))
        }
        refreshState(context)
    }

    suspend fun removeRepository(context: Context, repoId: String) = withContext(Dispatchers.IO) {
        ensureInitialized(context)
        updateNotices(errorMessage = null)
        try {
            removeExtensionRepository(repoId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            updateNotices(errorMessage = ExtensionSourcePolicy.formatExtensionError(error))
        }
        refreshState(context)
    }

    suspend fun installExtension(context: Context, repoId: String, extensionId: String) = withContext(Dispatchers.IO) {
        ensureInitialized(context)
        updateNotices(statusMessage = "Installing $extensionId…", errorMessage = null)
        try {
            val installed = installExtensionFromRepository(repoId, extensionId)
            val status = if (installed.trustState != ExtensionTrustState.TRUSTED) {
                "Installed ${installed.manifest.name} v${installed.manifest.version} (Untrusted — disabled). Trust its repository to enable."
            } else if (!installed.enabled) {
                "Installed ${installed.manifest.name} v${installed.manifest.version} (disabled)"
            } else {
                "Installed ${installed.manifest.name} v${installed.manifest.version}"
            }
            updateNotices(statusMessage = status, errorMessage = null)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            updateNotices(statusMessage = null, errorMessage = ExtensionSourcePolicy.formatExtensionError(error))
        }
        refreshState(context)
    }

    suspend fun setEnabled(context: Context, extensionId: String, enabled: Boolean) = withContext(Dispatchers.IO) {
        ensureInitialized(context)
        updateNotices(errorMessage = null)
        try {
            setInstalledExtensionEnabled(extensionId, enabled)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            updateNotices(errorMessage = ExtensionSourcePolicy.formatExtensionError(error))
        }
        refreshState(context)
    }

    suspend fun updatePriority(context: Context, extensionId: String, priority: Int) = withContext(Dispatchers.IO) {
        ensureInitialized(context)
        updateNotices(errorMessage = null)
        try {
            setInstalledExtensionPriority(extensionId, priority)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            updateNotices(errorMessage = ExtensionSourcePolicy.formatExtensionError(error))
        }
        refreshState(context)
    }

    suspend fun reorderPriorities(context: Context, orderedIds: List<String>) = withContext(Dispatchers.IO) {
        ensureInitialized(context)
        updateNotices(errorMessage = null)
        try {
            reorderExtensionPriorities(orderedIds)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            updateNotices(errorMessage = ExtensionSourcePolicy.formatExtensionError(error))
        }
        refreshState(context)
    }

    suspend fun rollback(context: Context, extensionId: String) = withContext(Dispatchers.IO) {
        ensureInitialized(context)
        updateNotices(errorMessage = null)
        try {
            val rec = rollbackInstalledExtension(extensionId)
            updateNotices(statusMessage = "Rolled back ${rec.manifest.name} to v${rec.manifest.version}", errorMessage = null)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            updateNotices(errorMessage = ExtensionSourcePolicy.formatExtensionError(error))
        }
        refreshState(context)
    }

    suspend fun removeExtension(context: Context, extensionId: String) = withContext(Dispatchers.IO) {
        ensureInitialized(context)
        updateNotices(errorMessage = null)
        try {
            removeInstalledExtension(extensionId)
            updateNotices(statusMessage = "Removed extension", errorMessage = null)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            updateNotices(errorMessage = ExtensionSourcePolicy.formatExtensionError(error))
        }
        refreshState(context)
    }

    suspend fun saveSettings(context: Context, extensionId: String, settingsJson: String) = withContext(Dispatchers.IO) {
        ensureInitialized(context)
        updateNotices(errorMessage = null)
        try {
            setInstalledExtensionSettings(extensionId, settingsJson)
            updateNotices(statusMessage = "Saved extension settings", errorMessage = null)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            updateNotices(errorMessage = ExtensionSourcePolicy.formatExtensionError(error))
        }
        refreshState(context)
    }

    suspend fun clearCache(context: Context) = withContext(Dispatchers.IO) {
        ensureInitialized(context)
        runCatching { clearExtensionCache() }
        runCatching { StillDatabase.get(context).clearEpisodeCatalog() }
        updateNotices(statusMessage = "Extension cache cleared", errorMessage = null)
        refreshState(context)
    }

    fun clearNotices() {
        updateNotices(statusMessage = null, errorMessage = null)
    }

    suspend fun discoverSourcesForEpisode(
        context: Context,
        requestKey: String,
        anilistId: UInt?,
        title: String,
        titleHints: List<String>,
        season: UInt?,
        format: String?,
        releaseYear: UShort?,
        episodeNumber: UInt,
        audioPreference: String?,
        preferredQuality: String? = null,
        preferredProviderId: String? = null,
        priority: TaskPriority = TaskPriority.CRITICAL,
        requiredEpisodeId: String? = null,
        forceRefresh: Boolean = false,
        episodeHint: uniffi.native_anime_core.EpisodeLookupHint? = null,
        onUpdate: ((DiscoveryUpdate) -> Unit)? = null,
    ): DiscoveryResult? = withContext(Dispatchers.IO) {
        promoteStartupWarmup()
        ensureInitialized(context)
        promoteStartupWarmup()
        if (!backendConfigured) return@withContext null
        val query = AnimeQuery(
            anilistId = anilistId,
            title = title,
            titleHints = titleHints,
            season = season,
            format = format,
            releaseYear = releaseYear,
        )
        val preferences = StreamPreferences(
            audio = ExtensionSourcePolicy.audioVariantForPreference(audioPreference),
            preferredQuality = preferredQuality,
            serverId = null,
        )
        var completed = false
        try {
            val result = if (onUpdate != null || requiredEpisodeId != null || forceRefresh || episodeHint != null) {
                discoverExtensionSourcesProgressively(
                    ProgressiveDiscoveryRequest(
                        requestKey, preferredProviderId, query, episodeNumber, preferences, priority,
                        requiredEpisodeId, forceRefresh, episodeHint,
                    ),
                    object : ExtensionDiscoveryListener {
                        override fun onProviderResult(update: DiscoveryUpdate) { onUpdate?.invoke(update) }
                    },
                )
            } else {
                discoverExtensionSources(requestKey, preferredProviderId, query, episodeNumber, preferences, priority)
            }
            completed = true
            result
        } finally {
            if (!completed) cancelDiscovery(requestKey)
        }
    }

    fun promoteDiscovery(requestKey: String) {
        runCatching { uniffi.native_anime_core.promoteExtensionRequest(requestKey) }
    }

    fun cancelDiscovery(requestKey: String) {
        runCatching { cancelExtensionRequest(requestKey) }
    }

    fun startupDiagnostics(): String =
        if (backendConfigured) runCatching { uniffi.native_anime_core.extensionStartupDiagnostics() }.getOrDefault("")
        else ""

    suspend fun refreshSource(
        context: Context,
        option: ExtensionSourceOption,
    ): Result<ExtensionSourceOption> = withContext(Dispatchers.IO) {
        if (!option.canRefresh) {
            return@withContext Result.failure(
                ExtensionException.ExpiredStream("Provider does not support refreshing expired streams"),
            )
        }
        val status = ensureInitialized(context)
        if (!backendConfigured) {
            return@withContext Result.failure(
                ExtensionException.InitFailed(status.detail ?: "Extension runtime is not initialized"),
            )
        }
        try {
            val transport = when (option.transportLabel.uppercase()) {
                "DASH" -> StreamTransport.DASH
                "MP4" -> StreamTransport.MP4
                else -> StreamTransport.HLS
            }
            val audio = ExtensionSourcePolicy.audioVariantForPreference(option.audioLabel)
            val requestSource = PlaybackSource(
                providerId = option.providerId,
                providerName = option.providerName,
                url = option.url,
                transport = transport,
                audio = audio,
                serverId = option.serverId,
                serverName = option.serverLabel,
                quality = option.qualityLabel,
                headers = option.headers.entries.map { uniffi.native_anime_core.ExtensionHeader(it.key, it.value) },
                subtitles = option.subtitles.map {
                    uniffi.native_anime_core.SubtitleTrack(
                        url = it.uri.toString(),
                        language = it.language,
                        label = it.label,
                        isDefault = it.isDefault,
                        format = it.format,
                    )
                },
                expiresAtMs = option.expiresAtMs,
                refreshToken = option.refreshToken,
                canRefresh = option.canRefresh,
            )
            val refreshed = uniffi.native_anime_core.refreshExtensionStream(option.providerId, requestSource)
            val mapped = ExtensionSourcePolicy.mapPlaybackSource(refreshed)
                ?: return@withContext Result.failure(
                    ExtensionException.UnsupportedMedia("Refreshed stream URL is invalid"),
                )
            Result.success(mapped)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Result.failure(error)
        }
    }

    internal data class EpisodeProviderSnapshot(
        val providers: List<Pair<String, String>>,
        val cacheKey: String,
        val initError: String? = null,
    )

    fun availabilityGeneration(): Long =
        if (backendConfigured) runCatching { getExtensionAvailabilityGeneration().toLong() }.getOrDefault(0L)
        else 0L

    fun invalidateEpisodeAvailability() {
        if (backendConfigured) runCatching { invalidateExtensionEpisodeAvailability() }
    }

    fun cachedEpisodeSnapshotMemory(
        anilistId: UInt,
        preferredProviderId: String? = null,
    ): EpisodeDiscoverySnapshot? =
        if (backendConfigured) {
            runCatching { getCachedExtensionEpisodesMemory(anilistId, preferredProviderId) }.getOrNull()
        } else null

    suspend fun cachedEpisodeSnapshot(
        context: Context,
        anilistId: UInt,
        preferredProviderId: String? = null,
        season: UInt? = null,
        durationMinutes: UInt? = null,
        foreground: Boolean = true,
        allowStale: Boolean = false,
    ): EpisodeDiscoverySnapshot? = withContext(Dispatchers.IO) {
        if (foreground) promoteStartupWarmup()
        val status = ensureInitialized(context)
        if (!backendConfigured || status.readiness == RegistryReadiness.CORRUPTED_REGISTRY) return@withContext null
        runCatching {
            getCachedExtensionEpisodes(
                anilistId = anilistId,
                preferredProviderId = preferredProviderId,
                season = season,
                durationMinutes = durationMinutes,
                allowStale = allowStale,
            )
        }.getOrNull()
    }

    fun createDiscoveryHandle(requestKey: String): DiscoveryOperationHandle =
        runCatching { createDiscoveryOperationHandle(requestKey) }
            .getOrElse { DiscoveryOperationHandle(requestKey = requestKey, subscriberId = 0uL) }

    suspend fun discoverEpisodes(
        context: Context,
        request: EpisodeDiscoveryRequest,
        handle: DiscoveryOperationHandle,
    ): Result<EpisodeDiscoverySnapshot> = withContext(Dispatchers.IO) {
        if (request.priority != TaskPriority.LOW && !request.speculative) {
            promoteStartupWarmup()
        }
        val status = ensureInitialized(context)
        if (request.priority != TaskPriority.LOW && !request.speculative) {
            promoteStartupWarmup()
        }
        if (!backendConfigured) {
            return@withContext Result.failure(
                ExtensionException.InitFailed(status.detail ?: "Extension runtime failed to initialize"),
            )
        }
        var completed = false
        try {
            val snapshot = discoverExtensionEpisodes(request)
            completed = true
            Result.success(snapshot)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Result.failure(error)
        } finally {
            if (!completed) cancelDiscoveryOperation(handle)
        }
    }

    fun promoteDiscoveryOperation(handle: DiscoveryOperationHandle) {
        runCatching { uniffi.native_anime_core.promoteDiscoveryOperation(handle) }
    }

    fun cancelDiscoveryOperation(handle: DiscoveryOperationHandle) {
        runCatching { uniffi.native_anime_core.cancelDiscoveryOperation(handle) }
    }

    fun promoteEpisodeDiscovery(requestKey: String) {
        runCatching { promoteExtensionEpisodeDiscovery(requestKey) }
    }

    suspend fun getEnabledExtensionSummaries(context: Context): List<Pair<String, String>> =
        getEpisodeProviderSnapshot(context).providers

    suspend fun getEpisodeProviderSnapshot(context: Context, foreground: Boolean = true): EpisodeProviderSnapshot =
        withContext(Dispatchers.IO) {
            if (foreground) promoteStartupWarmup()
            val status = ensureInitialized(context)
            if (foreground) promoteStartupWarmup()
            if (!backendConfigured ||
                status.readiness == RegistryReadiness.CORRUPTED_REGISTRY ||
                status.readiness == RegistryReadiness.MISSING_SCRIPTS ||
                status.readiness == RegistryReadiness.INIT_FAILED
            ) {
                return@withContext EpisodeProviderSnapshot(
                    providers = emptyList(),
                    cacheKey = "",
                    initError = status.detail ?: "Extension runtime failed to initialize",
                )
            }
            try {
                val roster: EpisodeProviderRoster = getEpisodeProviderRoster()
                EpisodeProviderSnapshot(
                    providers = roster.providers.map { it.id to it.name },
                    cacheKey = roster.cacheFingerprint,
                )
            } catch (error: Exception) {
                EpisodeProviderSnapshot(
                    providers = emptyList(),
                    cacheKey = "",
                    initError = ExtensionSourcePolicy.formatExtensionError(error),
                )
            }
        }

    suspend fun resetProviderHealth(context: Context, providerId: String) = withContext(Dispatchers.IO) {
        ensureInitialized(context)
        if (!backendConfigured) return@withContext
        resetExtensionProviderHealth(providerId)
        updateNotices(statusMessage = "Reset diagnostics for $providerId", errorMessage = null)
        refreshState(context)
    }

    suspend fun searchCandidates(
        context: Context,
        providerId: String,
        anilistId: UInt?,
        title: String,
        titleHints: List<String>,
        season: UInt?,
        format: String?,
        releaseYear: UShort?,
    ): Result<List<AnimeMatchCandidate>> = withContext(Dispatchers.IO) {
        val status = ensureInitialized(context)
        if (!backendConfigured) {
            return@withContext Result.failure(
                ExtensionException.InitFailed(status.detail ?: "Extension runtime is not initialized"),
            )
        }
        try {
            val candidates = searchExtensionCandidates(
                providerId = providerId,
                query = AnimeQuery(
                    anilistId = anilistId,
                    title = title,
                    titleHints = titleHints,
                    season = season,
                    format = format,
                    releaseYear = releaseYear,
                ),
                priority = TaskPriority.HIGH,
            )
            Result.success(candidates)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Result.failure(error)
        }
    }

    suspend fun pinMatch(
        context: Context,
        providerId: String,
        anilistId: UInt,
        season: UInt?,
        matched: AnimeMatch,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val status = ensureInitialized(context)
        if (!backendConfigured) {
            return@withContext Result.failure(
                ExtensionException.InitFailed(status.detail ?: "Extension runtime is not initialized"),
            )
        }
        try {
            pinExtensionMatch(providerId, anilistId, season, matched)
            StillDatabase.get(context).clearEpisodeCatalog()
            Result.success(Unit)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Result.failure(error)
        }
    }

    suspend fun clearMatchPin(
        context: Context,
        providerId: String,
        anilistId: UInt,
        season: UInt?,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val status = ensureInitialized(context)
        if (!backendConfigured) {
            return@withContext Result.failure(
                ExtensionException.InitFailed(status.detail ?: "Extension runtime is not initialized"),
            )
        }
        try {
            clearExtensionMatchPin(providerId, anilistId, season)
            StillDatabase.get(context).clearEpisodeCatalog()
            Result.success(Unit)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Result.failure(error)
        }
    }
}
