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
import android.util.Log
import com.discord.socialsdk.rpc.IDiscordRpcCallback
import com.discord.socialsdk.rpc.IDiscordRpcConnection
import com.discord.socialsdk.rpc.IDiscordRpcService
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

internal sealed interface DiscordConnectResult {
    data class Connected(val handle: DiscordIpcConnection) : DiscordConnectResult
    data class Unavailable(val reason: String) : DiscordConnectResult
    data class Failed(val reason: String) : DiscordConnectResult
}

internal class DiscordIpcConnection private constructor(
    private val appContext: Context,
    private val serviceConnection: ServiceConnection,
    private val rpcConnection: IDiscordRpcConnection,
) {
    @Volatile
    private var closed = false

    val isOpen: Boolean
        get() = !closed && runCatching { rpcConnection.asBinder().isBinderAlive }.getOrDefault(false)

    fun sendFrame(frame: String): Boolean {
        if (!isOpen) return false
        return runCatching {
            rpcConnection.sendFrame(frame)
            true
        }.onFailure {
            Log.w(TAG, "Discord RPC sendFrame failed", it)
        }.getOrDefault(false)
    }

    fun close() {
        if (closed) return
        closed = true
        runCatching { rpcConnection.disconnect() }
            .onFailure { Log.d(TAG, "Discord RPC disconnect ignored", it) }
        runCatching { appContext.unbindService(serviceConnection) }
            .onFailure { Log.d(TAG, "Discord RPC unbind ignored", it) }
    }

    companion object {
        private const val TAG = "DiscordIpcBridge"
        private const val RPC_ACTION = "com.discord.socialsdk.rpc.IDiscordRpcService"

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
            timeoutMs: Long = 3_000L,
            onDisconnected: (String?) -> Unit,
        ): DiscordConnectResult {
            val component = runCatching { findRpcComponent(context) }.getOrNull()
                ?: return DiscordConnectResult.Unavailable(
                    "Discord RPC service not found (missing, outdated, or package visibility blocked)",
                )

            val appContext = context.applicationContext
            val intent = Intent(RPC_ACTION).setComponent(component)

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
                                safeResume(null)
                                return
                            }
                            safeResume(serviceBinder to this)
                        }

                        override fun onServiceDisconnected(name: ComponentName?) {
                            onDisconnected("Discord service disconnected")
                        }

                        override fun onBindingDied(name: ComponentName?) {
                            safeResume(null)
                            onDisconnected("Discord service binding died")
                        }

                        override fun onNullBinding(name: ComponentName?) {
                            safeResume(null)
                            onDisconnected("Discord service returned null binding")
                        }
                    }

                    val ok = runCatching {
                        appContext.bindService(intent, serviceConnection, Context.BIND_AUTO_CREATE)
                    }.onFailure {
                        Log.w(TAG, "bindService failed for $component", it)
                    }.getOrDefault(false)

                    if (!ok) {
                        safeResume(null)
                        return@suspendCancellableCoroutine
                    }

                    cont.invokeOnCancellation {
                        resumed.set(true)
                        runCatching { appContext.unbindService(serviceConnection) }
                    }
                }
            } ?: return DiscordConnectResult.Failed("Timed out binding to Discord RPC service")

            val (binder, connection) = bound
            val service = IDiscordRpcService.Stub.asInterface(binder)
            val callback = object : IDiscordRpcCallback.Stub() {
                override fun onFrame(frame: String?) = Unit
                override fun onClose(code: Int, message: String?) {
                    onDisconnected(message?.takeIf { it.isNotBlank() } ?: "Closed ($code)")
                }
            }

            val rpcConnection = runCatching {
                service.connect(applicationId, rpcVersion, callback)
            }.onFailure {
                Log.w(TAG, "Discord RPC connect() failed", it)
            }.getOrNull()

            if (rpcConnection == null) {
                runCatching { appContext.unbindService(connection) }
                return DiscordConnectResult.Failed("Discord rejected RPC handshake")
            }

            return DiscordConnectResult.Connected(
                DiscordIpcConnection(appContext, connection, rpcConnection),
            )
        }
    }
}
