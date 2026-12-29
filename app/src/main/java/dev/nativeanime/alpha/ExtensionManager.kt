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
import kotlinx.coroutines.sync.withLock
import uniffi.native_anime_core.AnimeMatch
import uniffi.native_anime_core.AnimeMatchCandidate
import uniffi.native_anime_core.AnimeQuery
import uniffi.native_anime_core.AudioVariant
import uniffi.native_anime_core.AvailableExtensionRecord
import uniffi.native_anime_core.DiscoveryResult
import uniffi.native_anime_core.DiscoveryUpdate
import uniffi.native_anime_core.ExtensionDiscoveryListener
import uniffi.native_anime_core.ExtensionDeviceConfig
import uniffi.native_anime_core.ExtensionException
import uniffi.native_anime_core.ExtensionLifecycleState
import uniffi.native_anime_core.ExtensionManifest
import uniffi.native_anime_core.ExtensionTrustState
import uniffi.native_anime_core.InstalledExtensionRecord
import uniffi.native_anime_core.PlaybackSource
import uniffi.native_anime_core.ProgressiveDiscoveryRequest
import uniffi.native_anime_core.ProviderHealthStatus
import uniffi.native_anime_core.RepositoryRecord
import uniffi.native_anime_core.RuntimePoolStats
import uniffi.native_anime_core.StreamPreferences
import uniffi.native_anime_core.StreamTransport
import uniffi.native_anime_core.TaskPriority
import uniffi.native_anime_core.addExtensionRepository
import uniffi.native_anime_core.clearExtensionCache
import uniffi.native_anime_core.clearExtensionMatchPin
import uniffi.native_anime_core.configureExtensionDevice
import uniffi.native_anime_core.configureExtensions
import uniffi.native_anime_core.discoverExtensionSources
import uniffi.native_anime_core.discoverExtensionSourcesProgressively
import uniffi.native_anime_core.extensionSdkVersion
import uniffi.native_anime_core.getExtensionPoolStats
import uniffi.native_anime_core.getExtensionRegistryGeneration
import uniffi.native_anime_core.installExtensionFromRepository
import uniffi.native_anime_core.listAvailableExtensionEntries
import uniffi.native_anime_core.listAvailableExtensions
import uniffi.native_anime_core.listExtensionRepositories
import uniffi.native_anime_core.listInstalledExtensions
import uniffi.native_anime_core.notifyExtensionMemoryPressure
import uniffi.native_anime_core.pinExtensionMatch
import uniffi.native_anime_core.refreshExtensionRepository
import uniffi.native_anime_core.removeExtensionRepository
import uniffi.native_anime_core.removeInstalledExtension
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
    private var initialized = false

    private val _repositories = MutableStateFlow<List<ExtensionRepoUiItem>>(emptyList())
    val repositories: StateFlow<List<ExtensionRepoUiItem>> = _repositories.asStateFlow()

    private val _installed = MutableStateFlow<List<ExtensionInstalledUiItem>>(emptyList())
    val installed: StateFlow<List<ExtensionInstalledUiItem>> = _installed.asStateFlow()

    private val _available = MutableStateFlow<List<ExtensionManifest>>(emptyList())
    val available: StateFlow<List<ExtensionManifest>> = _available.asStateFlow()

    private val _availableEntries = MutableStateFlow<List<ExtensionAvailableUiItem>>(emptyList())
    val availableEntries: StateFlow<List<ExtensionAvailableUiItem>> = _availableEntries.asStateFlow()

    private val _poolStats = MutableStateFlow(ExtensionPoolUiStats())
    val poolStats: StateFlow<ExtensionPoolUiStats> = _poolStats.asStateFlow()

    private val _statusMessage = MutableStateFlow<String?>(null)
    val statusMessage: StateFlow<String?> = _statusMessage.asStateFlow()

    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()

    @Volatile
    private var lastRegistryGeneration: Long = -1L

    fun sdkVersion(): String = runCatching { extensionSdkVersion() }.getOrDefault("1.0.0")

    private val lifecycleScope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val initialization = StartupSingleFlight(lifecycleScope)
    private val warmupScheduled = java.util.concurrent.atomic.AtomicBoolean()
    private val foregroundExtensionUse = java.util.concurrent.atomic.AtomicBoolean()
    @Volatile private var startupMemoryPressure = 0
    @Volatile private var startupThermalSevere = false

    suspend fun ensureInitialized(context: Context) {
        if (initialized) return
        val app = context.applicationContext
        initialization.await {
            val trace = StartupLatency.begin()
            val started = android.os.SystemClock.elapsedRealtime()
            runCatching {
                configureExtensions(File(app.filesDir, "extensions-v1").absolutePath,
                    File(app.cacheDir, "extensions-cache-v1").absolutePath)
                val am = app.getSystemService(ActivityManager::class.java)
                val memInfo = ActivityManager.MemoryInfo()
                am?.getMemoryInfo(memInfo)
                configureExtensionDevice(ExtensionDeviceConfig(
                    totalRamMb = (memInfo.totalMem / (1024L * 1024L)).coerceAtLeast(1024L).toULong(),
                    cpuCores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1).toUInt(),
                    isLowRamDevice = am?.isLowRamDevice == true,
                ))
                initialized = true
                if (startupMemoryPressure > 0) notifyExtensionMemoryPressure(startupMemoryPressure.toUInt())
                if (startupThermalSevere) uniffi.native_anime_core.setExtensionThermalSevere(true)
                trace.span("extension-native-initialize", started)
                true
            }.getOrDefault(false)
        }
    }

    fun warmUpAfterHomeFrame(context: Context) {
        if (foregroundExtensionUse.get() || startupMemoryPressure >= 10 || startupThermalSevere ||
            !warmupScheduled.compareAndSet(false, true)
        ) return
        val app = context.applicationContext
        lifecycleScope.launch {
            ensureInitialized(app)
            if (!initialized || foregroundExtensionUse.get() || startupMemoryPressure >= 10 || startupThermalSevere) return@launch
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
        if (initialized) uniffi.native_anime_core.promoteExtensionWarmup()
    }

    fun onThermalStatus(severe: Boolean) {
        startupThermalSevere = severe
        if (initialized) lifecycleScope.launch {
            uniffi.native_anime_core.setExtensionThermalSevere(startupThermalSevere)
        }
    }

    fun setActivePlaybackIfInitialized(active: Boolean) {
        if (!initialized) return
        lifecycleScope.launch { runCatching { setExtensionActivePlayback(active) } }
    }

    fun onMemoryPressureIfInitialized(level: Int) {
        startupMemoryPressure = level.coerceAtLeast(0)
        if (!initialized) return
        lifecycleScope.launch { runCatching { notifyExtensionMemoryPressure(level.coerceAtLeast(0).toUInt()) } }
    }

    fun onAppForeground(context: Context) {
        if (startupMemoryPressure < 10) return
        val app = context.applicationContext
        lifecycleScope.launch {
            val manager = app.getSystemService(ActivityManager::class.java) ?: return@launch
            val memory = ActivityManager.MemoryInfo().also(manager::getMemoryInfo)
            if (!memory.lowMemory) {
                startupMemoryPressure = 0
                if (initialized) notifyExtensionMemoryPressure(0u)
            }
        }
    }

    suspend fun refreshState(context: Context) = withContext(Dispatchers.IO) {
        ensureInitialized(context)
        if (!initialized) {
            _errorMessage.value = "Extension runtime failed to initialize"
            return@withContext
        }
        try {
            val registryGen = getExtensionRegistryGeneration().toLong()
            val repos = listExtensionRepositories().map(ExtensionSourcePolicy::mapRepository)
            val previous = _installed.value
            val current = listInstalledExtensions().map(ExtensionSourcePolicy::mapInstalled)
            val entries = listAvailableExtensionEntries().map(ExtensionSourcePolicy::mapAvailableEntry)
            val manifests = listAvailableExtensions()
            val stats = ExtensionSourcePolicy.mapPoolStats(getExtensionPoolStats())

            _repositories.value = repos
            _installed.value = current
            _availableEntries.value = entries
            _available.value = manifests
            _poolStats.value = stats

            fun version(item: ExtensionInstalledUiItem) =
                listOf(item.id, item.version, item.settingsJson, item.priority, item.enabled, item.trustState)
            val generationChanged = lastRegistryGeneration >= 0L && lastRegistryGeneration != registryGen
            lastRegistryGeneration = registryGen
            if (generationChanged || previous.map(::version) != current.map(::version)) {
                ProviderCatalog.invalidateAvailability()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            android.util.Log.w("StillExtensions", "Failed refreshing extension state", error)
            _errorMessage.value = ExtensionSourcePolicy.formatExtensionError(error)
        }
    }

    suspend fun addRepository(context: Context, url: String, trusted: Boolean) = withContext(Dispatchers.IO) {
        ensureInitialized(context)
        _errorMessage.value = null
        _statusMessage.value = "Adding repository…"
        try {
            val repo = addExtensionRepository(url.trim(), trusted)
            _statusMessage.value = "Added ${repo.name} (${repo.extensionCount} extensions)"
        } catch (error: Throwable) {
            _errorMessage.value = ExtensionSourcePolicy.formatExtensionError(error)
            _statusMessage.value = null
        }
        refreshState(context)
    }

    suspend fun refreshRepository(context: Context, repoId: String) = withContext(Dispatchers.IO) {
        ensureInitialized(context)
        _errorMessage.value = null
        _statusMessage.value = "Refreshing repository…"
        try {
            val repo = refreshExtensionRepository(repoId)
            _statusMessage.value = "Refreshed ${repo.name}"
        } catch (error: Throwable) {
            _errorMessage.value = ExtensionSourcePolicy.formatExtensionError(error)
            _statusMessage.value = null
        }
        refreshState(context)
    }

    suspend fun setRepositoryTrust(context: Context, repoId: String, trusted: Boolean) = withContext(Dispatchers.IO) {
        ensureInitialized(context)
        _errorMessage.value = null
        try {
            setExtensionRepositoryTrust(
                repoId,
                if (trusted) ExtensionTrustState.TRUSTED else ExtensionTrustState.UNVERIFIED,
            )
        } catch (error: Throwable) {
            _errorMessage.value = ExtensionSourcePolicy.formatExtensionError(error)
        }
        refreshState(context)
    }

    suspend fun removeRepository(context: Context, repoId: String) = withContext(Dispatchers.IO) {
        ensureInitialized(context)
        _errorMessage.value = null
        try {
            removeExtensionRepository(repoId)
        } catch (error: Throwable) {
            _errorMessage.value = ExtensionSourcePolicy.formatExtensionError(error)
        }
        refreshState(context)
    }

    suspend fun installExtension(context: Context, repoId: String, extensionId: String) = withContext(Dispatchers.IO) {
        ensureInitialized(context)
        _errorMessage.value = null
        _statusMessage.value = "Installing $extensionId…"
        try {
            val installed = installExtensionFromRepository(repoId, extensionId)
            _statusMessage.value = if (installed.trustState != ExtensionTrustState.TRUSTED) {
                "Installed ${installed.manifest.name} v${installed.manifest.version} (Untrusted — disabled). Trust its repository to enable."
            } else if (!installed.enabled) {
                "Installed ${installed.manifest.name} v${installed.manifest.version} (disabled)"
            } else {
                "Installed ${installed.manifest.name} v${installed.manifest.version}"
            }
            ProviderCatalog.invalidateAvailability()
        } catch (error: Throwable) {
            _errorMessage.value = ExtensionSourcePolicy.formatExtensionError(error)
            _statusMessage.value = null
        }
        refreshState(context)
    }

    suspend fun setEnabled(context: Context, extensionId: String, enabled: Boolean) = withContext(Dispatchers.IO) {
        ensureInitialized(context)
        _errorMessage.value = null
        try {
            setInstalledExtensionEnabled(extensionId, enabled)
        } catch (error: Throwable) {
            _errorMessage.value = ExtensionSourcePolicy.formatExtensionError(error)
        }
        refreshState(context)
    }

    suspend fun updatePriority(context: Context, extensionId: String, priority: Int) = withContext(Dispatchers.IO) {
        ensureInitialized(context)
        _errorMessage.value = null
        try {
            setInstalledExtensionPriority(extensionId, priority)
        } catch (error: Throwable) {
            _errorMessage.value = ExtensionSourcePolicy.formatExtensionError(error)
        }
        refreshState(context)
    }

    suspend fun rollback(context: Context, extensionId: String) = withContext(Dispatchers.IO) {
        ensureInitialized(context)
        _errorMessage.value = null
        try {
            val rec = rollbackInstalledExtension(extensionId)
            _statusMessage.value = "Rolled back ${rec.manifest.name} to v${rec.manifest.version}"
        } catch (error: Throwable) {
            _errorMessage.value = ExtensionSourcePolicy.formatExtensionError(error)
        }
        refreshState(context)
    }

    suspend fun removeExtension(context: Context, extensionId: String) = withContext(Dispatchers.IO) {
        ensureInitialized(context)
        _errorMessage.value = null
        try {
            removeInstalledExtension(extensionId)
            _statusMessage.value = "Removed extension"
        } catch (error: Throwable) {
            _errorMessage.value = ExtensionSourcePolicy.formatExtensionError(error)
        }
        refreshState(context)
    }

    suspend fun saveSettings(context: Context, extensionId: String, settingsJson: String) = withContext(Dispatchers.IO) {
        ensureInitialized(context)
        _errorMessage.value = null
        try {
            setInstalledExtensionSettings(extensionId, settingsJson)
            _statusMessage.value = "Saved extension settings"
        } catch (error: Throwable) {
            _errorMessage.value = ExtensionSourcePolicy.formatExtensionError(error)
        }
        refreshState(context)
    }

    suspend fun clearCache(context: Context) = withContext(Dispatchers.IO) {
        ensureInitialized(context)
        ProviderCatalog.invalidateAvailability()
        runCatching { clearExtensionCache() }
        runCatching { StillDatabase.get(context).clearEpisodeCatalog() }
        _statusMessage.value = "Extension cache cleared"
        refreshState(context)
    }

    fun clearNotices() {
        _statusMessage.value = null
        _errorMessage.value = null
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
        if (!initialized) return@withContext null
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
        if (onUpdate != null || requiredEpisodeId != null || forceRefresh || episodeHint != null) {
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
    }

    fun promoteDiscovery(requestKey: String) {
        if (initialized) runCatching { uniffi.native_anime_core.promoteExtensionRequest(requestKey) }
    }

    fun startupDiagnostics(): String =
        if (initialized) runCatching { uniffi.native_anime_core.extensionStartupDiagnostics() }.getOrDefault("")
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
        ensureInitialized(context)
        if (!initialized) {
            return@withContext Result.failure(
                ExtensionException.InitFailed("Extension runtime is not initialized"),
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
                serverId = option.serverLabel,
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
    )

    suspend fun getEnabledExtensionSummaries(context: Context): List<Pair<String, String>> =
        getEpisodeProviderSnapshot(context).providers

    private data class VersionedEpisodeSnapshot(val generation: Long, val snapshot: EpisodeProviderSnapshot)
    @Volatile private var episodeSnapshot: VersionedEpisodeSnapshot? = null
    private val episodeSnapshotMutex = kotlinx.coroutines.sync.Mutex()

    suspend fun getEpisodeProviderSnapshot(context: Context, foreground: Boolean = true): EpisodeProviderSnapshot =
        withContext(Dispatchers.IO) {
            if (foreground) promoteStartupWarmup()
            ensureInitialized(context)
            if (foreground) promoteStartupWarmup()
            episodeSnapshotMutex.withLock {
                val generation = ProviderCatalog.currentAvailabilityGeneration()
                episodeSnapshot?.takeIf { it.generation == generation }?.snapshot?.let { return@withLock it }
                val installed = if (initialized) runCatching { listInstalledExtensions() }.getOrNull() else null
                val providers = installed.orEmpty().filter { it.enabled && it.trustState == ExtensionTrustState.TRUSTED }
                    .sortedWith(compareBy({ it.priority }, { it.manifest.id }))
                val digest = java.security.MessageDigest.getInstance("SHA-256")
                val fingerprint = org.json.JSONArray(providers.map {
                    org.json.JSONArray(listOf(it.manifest.id, it.manifest.version, it.settingsJson))
                }).toString()
                val snapshot = EpisodeProviderSnapshot(
                    providers.map { it.manifest.id to it.manifest.name },
                    digest.digest(fingerprint.toByteArray()).joinToString("") { "%02x".format(it) },
                )
                if (installed != null) episodeSnapshot = VersionedEpisodeSnapshot(generation, snapshot)
                snapshot
            }
        }

    suspend fun loadEpisodesForProvider(
        context: Context,
        providerId: String,
        anilistId: UInt?,
        title: String,
        titleHints: List<String>,
        season: UInt?,
        format: String?,
        releaseYear: UShort?,
        priority: TaskPriority = TaskPriority.HIGH,
        requestKey: String? = null,
        forceRefresh: Boolean = false,
        traceId: ULong = 0uL,
    ): Result<uniffi.native_anime_core.ExtensionEpisodeCatalog> = withContext(Dispatchers.IO) {
        if (priority != TaskPriority.LOW) promoteStartupWarmup()
        ensureInitialized(context)
        if (priority != TaskPriority.LOW) promoteStartupWarmup()
        if (!initialized) {
            return@withContext Result.failure(
                ExtensionException.InitFailed("Extension runtime is not initialized"),
            )
        }
        try {
            val episodes = uniffi.native_anime_core.getExtensionEpisodes(
                providerId = providerId,
                query = AnimeQuery(
                    anilistId = anilistId,
                    title = title,
                    titleHints = titleHints,
                    season = season,
                    format = format,
                    releaseYear = releaseYear,
                ),
                priority = priority,
                forceRefresh = forceRefresh,
                traceId = traceId,
                requestKey = requestKey,
            )
            Result.success(episodes)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Result.failure(error)
        }
    }

    suspend fun resetProviderHealth(context: Context, providerId: String) = withContext(Dispatchers.IO) {
        ensureInitialized(context)
        if (!initialized) return@withContext
        resetExtensionProviderHealth(providerId)
        _statusMessage.value = "Cleared cooldown for $providerId"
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
        ensureInitialized(context)
        if (!initialized) {
            return@withContext Result.failure(
                ExtensionException.InitFailed("Extension runtime is not initialized"),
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
        ensureInitialized(context)
        if (!initialized) {
            return@withContext Result.failure(
                ExtensionException.InitFailed("Extension runtime is not initialized"),
            )
        }
        try {
            pinExtensionMatch(providerId, anilistId, season, matched)
            ProviderCatalog.invalidateAvailability()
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
        ensureInitialized(context)
        if (!initialized) {
            return@withContext Result.failure(
                ExtensionException.InitFailed("Extension runtime is not initialized"),
            )
        }
        try {
            clearExtensionMatchPin(providerId, anilistId, season)
            ProviderCatalog.invalidateAvailability()
            StillDatabase.get(context).clearEpisodeCatalog()
            Result.success(Unit)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Result.failure(error)
        }
    }
}
