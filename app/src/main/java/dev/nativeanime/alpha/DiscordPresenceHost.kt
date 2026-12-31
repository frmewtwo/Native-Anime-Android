package dev.nativeanime.alpha

import android.content.Context
import android.os.Process
import android.os.SystemClock
import android.util.Log
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import uniffi.native_anime_core.DiscordPlaybackInput
import uniffi.native_anime_core.DiscordPlaybackPhase
import uniffi.native_anime_core.DiscordPresenceAction
import uniffi.native_anime_core.DiscordPresenceConfig
import uniffi.native_anime_core.DiscordPresenceEngine
import uniffi.native_anime_core.DiscordPresenceSnapshot
import uniffi.native_anime_core.discordApplicationId
import uniffi.native_anime_core.discordRpcVersion

/**
 * Thin Android host that forwards preferences, playback events, and Discord
 * callback frames to the authoritative Rust [DiscordPresenceEngine] and executes
 * returned IPC actions on [DiscordIpcConnection].
 *
 * Holds no business logic, payload formatting, deduplication, throttling, or
 * backoff rules — all of those live in `native/src/discord_rpc.rs`.
 */
internal object DiscordPresenceHost {
    private const val TAG = "DiscordPresenceHost"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()
    private val engine by lazy { DiscordPresenceEngine() }
    private val coverArtByAnimeId = ConcurrentHashMap<Long, String>()

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var connection: DiscordIpcConnection? = null

    @Volatile
    private var lastPlayback: DiscordPlaybackInput? = null

    @Volatile
    private var initialized = false

    private var wakeJob: Job? = null
    private var prefsJob: Job? = null

    private val snapshotFlow = MutableStateFlow<DiscordPresenceSnapshot?>(null)
    val snapshot: StateFlow<DiscordPresenceSnapshot?> = snapshotFlow.asStateFlow()

    fun rememberAnimeCover(animeId: Long, coverUrl: String?) {
        val url = coverUrl?.trim().orEmpty()
        if (animeId > 0L && (url.startsWith("https://") || url.startsWith("http://"))) {
            coverArtByAnimeId[animeId] = url
        }
    }

    fun resolvedCoverFor(animeId: Long): String? = coverArtByAnimeId[animeId]

    fun initialize(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            initialized = true
            appContext = context.applicationContext
        }
        val store = StillPreferencesStore.get(context.applicationContext)
        prefsJob = scope.launch {
            store.discordPresence.collect { prefs ->
                applyConfig(prefs.toNativeConfig())
            }
        }
    }

    fun applyConfig(config: DiscordPresenceConfig) {
        scope.launch {
            mutex.withLock {
                val action = engine.configure(config)
                executeAction(action)
                if (config.enabled && lastPlayback != null) {
                    evaluateLocked(lastPlayback)
                }
                publishSnapshot()
            }
        }
    }

    fun updatePlayback(input: DiscordPlaybackInput?) {
        lastPlayback = input
        val ctx = appContext ?: return
        if (!StillPreferencesStore.get(ctx).discordPresence.value.enabled) return
        scope.launch {
            mutex.withLock {
                evaluateLocked(input)
                publishSnapshot()
            }
        }
    }

    /**
     * Clears any active activity when playback ends or the player closes,
     * keeping an established IPC connection alive in Idle state.
     */
    fun clearPlayback() {
        lastPlayback = null
        if (!initialized) return
        scope.launch {
            mutex.withLock {
                val action = engine.clearPresence(Process.myPid().toUInt(), nonce())
                executeAction(action)
                wakeJob?.cancel()
                wakeJob = null
                publishSnapshot()
            }
        }
    }

    fun reconnect(context: Context? = null) {
        if (context != null) initialize(context)
        if (!initialized) return
        scope.launch {
            mutex.withLock {
                val action = engine.requestReconnect()
                publishSnapshot()
                executeAction(action)
                publishSnapshot()
            }
        }
    }

    fun shutdown() {
        if (!initialized) return
        lastPlayback = null
        val active = connection
        connection = null
        wakeJob?.cancel()
        wakeJob = null
        scope.launch {
            mutex.withLock {
                val action = engine.clearAndDisconnect(Process.myPid().toUInt(), nonce())
                if (action is DiscordPresenceAction.ClearAndDisconnect) {
                    runCatching { active?.sendFrame(action.clearFrame) }
                }
                runCatching { active?.close() }
                publishSnapshot()
            }
        }
    }

    private suspend fun evaluateLocked(input: DiscordPlaybackInput?) {
        val action = engine.evaluate(
            input = input,
            nowElapsedMs = SystemClock.elapsedRealtime().toULong(),
            nowWallMs = System.currentTimeMillis().toULong(),
            nonce = nonce(),
        )
        executeAction(action)
        scheduleNextWake(engine.snapshot().nextWakeMs)
    }

    private suspend fun executeAction(action: DiscordPresenceAction) {
        when (action) {
            DiscordPresenceAction.Noop -> Unit
            DiscordPresenceAction.Connect -> {
                val ctx = appContext ?: return
                val result = DiscordIpcConnection.connect(
                    context = ctx,
                    applicationId = discordApplicationId().toLong(),
                    rpcVersion = discordRpcVersion(),
                    onDiagnostic = { message ->
                        engine.recordDiagnostic(message)
                        publishSnapshot()
                    },
                    onFrame = { connId, frame ->
                        scope.launch {
                            mutex.withLock {
                                if (connection?.id != connId) {
                                    Log.d(TAG, "Ignoring frame from stale connection #$connId")
                                    return@withLock
                                }
                                engine.onFrame(frame, SystemClock.elapsedRealtime().toULong())
                                publishSnapshot()
                            }
                        }
                    },
                    onDisconnected = { connId, reason ->
                        scope.launch {
                            mutex.withLock {
                                val active = connection
                                if (active != null && active.id != connId) {
                                    Log.d(TAG, "Ignoring disconnect from stale connection #$connId")
                                    return@withLock
                                }
                                active?.close()
                                connection = null
                                engine.onDisconnected(reason, SystemClock.elapsedRealtime().toULong())
                                publishSnapshot()
                                scheduleNextWake(engine.snapshot().nextWakeMs)
                            }
                        }
                    },
                )
                when (result) {
                    is DiscordConnectResult.Connected -> {
                        connection?.close()
                        connection = result.handle
                        engine.onConnected()
                        engine.recordDiagnostic("Connected to ${result.component} (${result.handshakeMs}ms)")
                        // Only evaluate immediately if there is active playback; otherwise stay Connected · Idle.
                        if (lastPlayback != null) {
                            evaluateLocked(lastPlayback)
                        }
                    }
                    is DiscordConnectResult.Unavailable -> {
                        connection?.close()
                        connection = null
                        engine.onConnectFailed(
                            unavailable = true,
                            reason = result.reason,
                            nowElapsedMs = SystemClock.elapsedRealtime().toULong(),
                        )
                        scheduleNextWake(engine.snapshot().nextWakeMs)
                    }
                    is DiscordConnectResult.Failed -> {
                        connection?.close()
                        connection = null
                        engine.onConnectFailed(
                            unavailable = false,
                            reason = result.reason,
                            nowElapsedMs = SystemClock.elapsedRealtime().toULong(),
                        )
                        scheduleNextWake(engine.snapshot().nextWakeMs)
                    }
                }
            }
            is DiscordPresenceAction.SendFrame -> {
                val active = connection
                if (active == null || !active.isOpen || !active.sendFrame(action.frame)) {
                    Log.w(TAG, "Discord send failed; delegating disconnect/retry to Rust")
                    active?.close()
                    connection = null
                    engine.onSendFailed(
                        reason = if (active == null) "No active connection" else "IPC send failed",
                        nowElapsedMs = SystemClock.elapsedRealtime().toULong(),
                    )
                    scheduleNextWake(engine.snapshot().nextWakeMs)
                }
            }
            is DiscordPresenceAction.SendClear -> {
                val active = connection
                if (active == null || !active.isOpen || !active.sendFrame(action.clearFrame)) {
                    Log.d(TAG, "Discord clear frame failed; dropping dead connection")
                    active?.close()
                    connection = null
                    engine.onDisconnected(
                        reason = "IPC clear failed",
                        nowElapsedMs = SystemClock.elapsedRealtime().toULong(),
                    )
                    scheduleNextWake(engine.snapshot().nextWakeMs)
                }
            }
            is DiscordPresenceAction.ClearAndDisconnect -> {
                val active = connection
                connection = null
                if (active != null) {
                    runCatching { active.sendFrame(action.clearFrame) }
                    runCatching { active.close() }
                }
            }
            DiscordPresenceAction.Disconnect -> {
                val active = connection
                connection = null
                active?.close()
            }
        }
    }

    private fun scheduleNextWake(delayMs: ULong?) {
        wakeJob?.cancel()
        wakeJob = null
        val wait = delayMs?.toLong()?.takeIf { it > 0L } ?: return
        wakeJob = scope.launch {
            delay(wait)
            mutex.withLock {
                evaluateLocked(lastPlayback)
                publishSnapshot()
            }
        }
    }

    private fun publishSnapshot() {
        snapshotFlow.value = runCatching { engine.snapshot() }.getOrNull()
    }

    private fun nonce(): String = UUID.randomUUID().toString()
}

internal fun mapPlaybackPhaseForDiscord(snapshot: PlayerPlaybackSnapshot): DiscordPlaybackPhase =
    when {
        snapshot.errorMessage != null -> DiscordPlaybackPhase.ERROR
        snapshot.state == PlayerPlaybackState.Ended -> DiscordPlaybackPhase.ENDED
        snapshot.state == PlayerPlaybackState.Idle -> DiscordPlaybackPhase.IDLE
        snapshot.state == PlayerPlaybackState.Buffering -> DiscordPlaybackPhase.BUFFERING
        snapshot.isPlaying -> DiscordPlaybackPhase.PLAYING
        else -> DiscordPlaybackPhase.PAUSED
    }
