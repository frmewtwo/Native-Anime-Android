/*
 * Derived in part from LastWave-Native (https://github.com/Clash-Projects/LastWave-Native)
 * SPDX-License-Identifier: GPL-3.0-only
 *
 * Minimal Android framework bridge for Discord's exported Binder RPC service
 * (`com.discord.socialsdk.rpc.IDiscordRpcService`).
 *
 * Why this thin Kotlin layer exists:
 * Android's NDK `libbinder_ndk` only supports native services via `AServiceManager`
 * and cannot invoke `PackageManager` package-visibility queries or
 * `Context.bindService(Intent, ServiceConnection, int)` for another app's exported
 * Java/Kotlin Service. All Rich Presence business logic (payload construction,
 * timestamps, speed math, deduplication, throttling, backoff, and state transitions)
 * lives in Rust (`native/src/discord_rpc.rs`).
 */
package dev.nativeanime.alpha

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import com.discord.socialsdk.rpc.IDiscordRpcCallback
import com.discord.socialsdk.rpc.IDiscordRpcConnection
import com.discord.socialsdk.rpc.IDiscordRpcService
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

internal sealed interface DiscordConnectResult {
    data class Connected(
        val handle: DiscordIpcConnection,
        val component: String,
        val handshakeMs: Long,
    ) : DiscordConnectResult

    data class Unavailable(val reason: String) : DiscordConnectResult
    data class Failed(val reason: String) : DiscordConnectResult
}

internal class DiscordIpcConnection private constructor(
    val id: Long,
    val componentName: String,
    private val appContext: Context,
    private val serviceConnection: ServiceConnection,
    private val rpcConnection: IDiscordRpcConnection,
) {
    private val closed = AtomicBoolean(false)

    val isOpen: Boolean
        get() = !closed.get() && runCatching { rpcConnection.asBinder().isBinderAlive }.getOrDefault(false)

    fun sendFrame(frame: String): Boolean {
        if (!isOpen) return false
        return runCatching {
            rpcConnection.sendFrame(frame)
            true
        }.onFailure {
            Log.w(TAG, "[#$id] Discord RPC sendFrame failed", it)
        }.getOrDefault(false)
    }

    fun close() {
        if (!closed.compareAndSet(false, true)) return
        runCatching { rpcConnection.disconnect() }
            .onFailure { Log.d(TAG, "[#$id] Discord RPC disconnect ignored", it) }
        runCatching { appContext.unbindService(serviceConnection) }
            .onFailure { Log.d(TAG, "[#$id] Discord RPC unbind ignored", it) }
    }

    companion object {
        private const val TAG = "DiscordIpcBridge"
        private const val RPC_ACTION = "com.discord.socialsdk.rpc.IDiscordRpcService"
        private val nextConnectionId = AtomicLong(1L)

        private val DISCORD_PACKAGES = listOf(
            "com.discord",
            "com.discord.canary",
            "com.discord.ptb",
            "com.discord.debug",
        )

        fun findRpcComponent(context: Context): ComponentName? {
            val pm = context.packageManager
            for (pkg in DISCORD_PACKAGES) {
                runCatching { exportedRpcComponent(pm, pkg) }.getOrNull()?.let { return it }
                runCatching { resolveRpcComponent(pm, pkg) }.getOrNull()?.let { return it }
            }
            return null
        }

        private fun exportedRpcComponent(pm: PackageManager, pkg: String): ComponentName? {
            val services = if (Build.VERSION.SDK_INT >= 33) {
                pm.getPackageInfo(pkg, PackageManager.PackageInfoFlags.of(PackageManager.GET_SERVICES.toLong())).services
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(pkg, PackageManager.GET_SERVICES).services
            } ?: return null
            for (info in services) {
                if (info.exported && info.name.orEmpty().contains("rpc", ignoreCase = true)) {
                    return ComponentName(pkg, info.name)
                }
            }
            return null
        }

        private fun resolveRpcComponent(pm: PackageManager, pkg: String): ComponentName? {
            val intent = Intent(RPC_ACTION).setPackage(pkg)
            val queried = if (Build.VERSION.SDK_INT >= 33) {
                pm.queryIntentServices(intent, PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_ALL.toLong()))
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentServices(intent, PackageManager.MATCH_ALL)
            }
            queried.firstOrNull()?.serviceInfo?.let {
                return ComponentName(it.packageName, it.name)
            }
            val resolved = if (Build.VERSION.SDK_INT >= 33) {
                pm.resolveService(intent, PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_ALL.toLong()))
            } else {
                @Suppress("DEPRECATION")
                pm.resolveService(intent, PackageManager.MATCH_ALL)
            }
            resolved?.serviceInfo?.let {
                return ComponentName(it.packageName, it.name)
            }
            return null
        }

        suspend fun connect(
            context: Context,
            applicationId: Long,
            rpcVersion: String,
            timeoutMs: Long = 4_000L,
            onDiagnostic: (String) -> Unit,
            onFrame: (connectionId: Long, frame: String) -> Unit,
            onDisconnected: (connectionId: Long, reason: String?) -> Unit,
        ): DiscordConnectResult {
            val connectionId = nextConnectionId.getAndIncrement()
            val startMs = SystemClock.elapsedRealtime()

            val component = runCatching { findRpcComponent(context) }
                .onFailure {
                    Log.w(TAG, "[#$connectionId] PackageManager lookup threw", it)
                }
                .getOrNull()
                ?: return DiscordConnectResult.Unavailable(
                    "Discord RPC service not found (missing, outdated, or queries blocked)",
                )

            val componentLabel = component.flattenToShortString()
            onDiagnostic("Binding $componentLabel…")
            Log.i(TAG, "[#$connectionId] Binding Discord RPC component $componentLabel")

            val appContext = context.applicationContext
            val intent = Intent(RPC_ACTION).setComponent(component)
            var bindFailure: String? = null

            val bound = withTimeoutOrNull(timeoutMs) {
                suspendCancellableCoroutine<Pair<IBinder, ServiceConnection>?> { cont ->
                    val resumed = AtomicBoolean(false)
                    fun safeResume(result: Pair<IBinder, ServiceConnection>?) {
                        if (resumed.compareAndSet(false, true) && cont.isActive) {
                            cont.resume(result)
                        }
                    }

                    val serviceConnection = object : ServiceConnection {
                        override fun onServiceConnected(name: ComponentName?, serviceBinder: IBinder?) {
                            if (serviceBinder == null) {
                                bindFailure = "onServiceConnected returned null binder"
                                Log.w(TAG, "[#$connectionId] $bindFailure")
                                safeResume(null)
                                return
                            }
                            safeResume(serviceBinder to this)
                        }

                        override fun onServiceDisconnected(name: ComponentName?) {
                            Log.w(TAG, "[#$connectionId] onServiceDisconnected: ${name?.flattenToShortString()}")
                            onDisconnected(connectionId, "Discord service disconnected")
                        }

                        override fun onBindingDied(name: ComponentName?) {
                            bindFailure = "Discord service binding died"
                            Log.w(TAG, "[#$connectionId] $bindFailure")
                            safeResume(null)
                            onDisconnected(connectionId, bindFailure)
                        }

                        override fun onNullBinding(name: ComponentName?) {
                            bindFailure = "Discord service returned null binding"
                            Log.w(TAG, "[#$connectionId] $bindFailure")
                            safeResume(null)
                            onDisconnected(connectionId, bindFailure)
                        }
                    }

                    val ok = runCatching {
                        appContext.bindService(intent, serviceConnection, Context.BIND_AUTO_CREATE)
                    }.onFailure { err ->
                        bindFailure = "${err::class.java.simpleName}: ${err.message ?: "bindService threw"}"
                        Log.w(TAG, "[#$connectionId] bindService threw for $componentLabel", err)
                    }.getOrDefault(false)

                    if (!ok) {
                        if (bindFailure == null) bindFailure = "bindService returned false for $componentLabel"
                        Log.w(TAG, "[#$connectionId] $bindFailure")
                        safeResume(null)
                        return@suspendCancellableCoroutine
                    }

                    cont.invokeOnCancellation {
                        resumed.set(true)
                        runCatching { appContext.unbindService(serviceConnection) }
                            .onFailure { Log.d(TAG, "[#$connectionId] Unbind ignored on cancel", it) }
                    }
                }
            }

            if (bound == null) {
                val reason = bindFailure ?: "Timed out binding to $componentLabel after ${timeoutMs}ms"
                return DiscordConnectResult.Failed(reason)
            }

            val (binder, connection) = bound
            val service = IDiscordRpcService.Stub.asInterface(binder)
            val callback = object : IDiscordRpcCallback.Stub() {
                override fun onFrame(frame: String?) {
                    if (!frame.isNullOrBlank()) {
                        onFrame(connectionId, frame)
                    }
                }

                override fun onClose(code: Int, message: String?) {
                    val reason = message?.takeIf { it.isNotBlank() } ?: "Closed ($code)"
                    Log.w(TAG, "[#$connectionId] Discord RPC onClose: $code $reason")
                    onDisconnected(connectionId, reason)
                }
            }

            onDiagnostic("Handshaking appId=$applicationId v$rpcVersion…")
            var connectFailure: String? = null
            val rpcConnection = runCatching {
                service.connect(applicationId, rpcVersion, callback)
            }.onFailure { err ->
                connectFailure = "${err::class.java.simpleName}: ${err.message ?: "connect() threw"}"
                Log.w(TAG, "[#$connectionId] Discord RPC connect() failed", err)
            }.getOrNull()

            if (rpcConnection == null) {
                runCatching { appContext.unbindService(connection) }
                val reason = connectFailure ?: "Discord rejected RPC handshake (null connection)"
                return DiscordConnectResult.Failed(reason)
            }

            val handshakeMs = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(0L)
            Log.i(TAG, "[#$connectionId] Connected to $componentLabel in ${handshakeMs}ms")
            return DiscordConnectResult.Connected(
                handle = DiscordIpcConnection(
                    id = connectionId,
                    componentName = componentLabel,
                    appContext = appContext,
                    serviceConnection = connection,
                    rpcConnection = rpcConnection,
                ),
                component = componentLabel,
                handshakeMs = handshakeMs,
            )
        }
    }
}
