package dev.nativeanime.alpha

import android.app.ActivityManager
import android.app.Application
import android.content.ComponentCallbacks2
import android.content.Context
import android.os.Build
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.disk.directory
import coil3.memory.MemoryCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.request.crossfade
import coil3.size.Precision
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient

/**
 * Bounded viewport artwork prefetcher that reuses Coil's shared caches and respects memory limits.
 */
internal object StillArtworkPrefetcher {
    fun selectPrefetchUrls(urls: Iterable<String?>, maxCount: Int = DEFAULT_MAX_PREFETCH): List<String> {
        if (maxCount <= 0) return emptyList()
        val seen = LinkedHashSet<String>(maxCount)
        for (raw in urls) {
            val trimmed = raw?.trim().orEmpty()
            if (trimmed.startsWith("https://") && seen.add(trimmed) && seen.size >= maxCount) {
                break
            }
        }
        return seen.toList()
    }

    fun prefetch(
        context: Context,
        urls: Iterable<String?>,
        maxCount: Int = DEFAULT_MAX_PREFETCH,
        widthPx: Int = 360,
        heightPx: Int = 520,
    ) {
        val selected = selectPrefetchUrls(urls, maxCount)
        if (selected.isEmpty()) return
        val loader = SingletonImageLoader.get(context.applicationContext)
        val targetWidth = widthPx.coerceIn(64, 1280)
        val targetHeight = heightPx.coerceIn(64, 1920)
        for (url in selected) {
            val request = ImageRequest.Builder(context.applicationContext)
                .data(url)
                .memoryCacheKey(url)
                .diskCacheKey(url)
                .memoryCachePolicy(CachePolicy.ENABLED)
                .diskCachePolicy(CachePolicy.ENABLED)
                .size(targetWidth, targetHeight)
                .precision(Precision.INEXACT)
                .build()
            loader.enqueue(request)
        }
    }

    const val DEFAULT_MAX_PREFETCH = 8
}

class StillApplication : Application(), SingletonImageLoader.Factory {

    private val isLowRamDevice: Boolean by lazy {
        getSystemService(ActivityManager::class.java)?.isLowRamDevice == true
    }

    private val sharedHttpClient: OkHttpClient by lazy {
        val lowRam = isLowRamDevice
        val dispatcher = Dispatcher().apply {
            maxRequests = if (lowRam) 8 else 16
            maxRequestsPerHost = if (lowRam) 4 else 6
        }
        OkHttpClient.Builder()
            .dispatcher(dispatcher)
            .connectionPool(ConnectionPool(8, 5, TimeUnit.MINUTES))
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    override fun newImageLoader(context: PlatformContext): ImageLoader {
        val lowRam = isLowRamDevice
        val memoryBudget = if (lowRam) 12L * MIB else 24L * MIB
        val diskBudget = if (lowRam) 48L * MIB else 96L * MIB
        val decodeParallelism = if (lowRam) 2 else 4
        val fetchParallelism = if (lowRam) 4 else 6

        return ImageLoader.Builder(context)
            .components {
                add(coil3.svg.SvgDecoder.Factory())
                add(OkHttpNetworkFetcherFactory(callFactory = { sharedHttpClient }))
            }
            .fetcherCoroutineContext(Dispatchers.IO.limitedParallelism(fetchParallelism))
            .decoderCoroutineContext(Dispatchers.IO.limitedParallelism(decodeParallelism))
            .precision(Precision.INEXACT)
            .memoryCache {
                MemoryCache.Builder()
                    .maxSizeBytes(memoryBudget)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(cacheDir.resolve("image_cache"))
                    .maxSizeBytes(diskBudget)
                    .build()
            }
            .crossfade(160)
            .allowHardware(Build.HARDWARE != "ranchu")
            .build()
    }

    override fun onCreate() {
        super.onCreate()
        StillPreferencesStore.warmAsync(this)
        DiscordPresenceHost.initialize(this)
        if (Build.VERSION.SDK_INT >= 29) {
            val power = getSystemService(android.os.PowerManager::class.java)
            power?.let {
                val severe = android.os.PowerManager.THERMAL_STATUS_SEVERE
                StillExtensionController.onThermalStatus(it.currentThermalStatus >= severe)
                it.addThermalStatusListener { status -> StillExtensionController.onThermalStatus(status >= severe) }
            }
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        StillExtensionController.onMemoryPressureIfInitialized(level)
        val memoryCache = SingletonImageLoader.get(this).memoryCache ?: return
        when {
            level >= ComponentCallbacks2.TRIM_MEMORY_COMPLETE ||
                level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL -> {
                memoryCache.clear()
            }
            level >= ComponentCallbacks2.TRIM_MEMORY_MODERATE ||
                level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> {
                memoryCache.trimToSize(memoryCache.size / 2L)
            }
        }
    }

    private companion object {
        const val MIB = 1024L * 1024L
    }
}
