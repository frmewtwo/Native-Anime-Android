package dev.nativeanime.alpha

import android.content.SharedPreferences
import androidx.media3.common.PlaybackException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase1PerformanceRegressionTest {

    @Test
    fun singleFlightProbeSharesInitializationAndTransitionsStatesCleanly() = runBlocking {
        val calls = AtomicInteger(0)
        val release = CountDownLatch(1)
        val started = CountDownLatch(1)
        val probe = SingleFlightAvailabilityProbe {
            calls.incrementAndGet()
            started.countDown()
            release.await(2, TimeUnit.SECONDS)
            true
        }

        assertEquals(MpvAvailabilityState.Unknown, probe.state.value)
        assertFalse(probe.isAvailable)

        val first = async(Dispatchers.IO) { probe.await() }
        assertTrue(started.await(2, TimeUnit.SECONDS))
        assertEquals(MpvAvailabilityState.Probing, probe.state.value)
        // Must not mark unavailable prematurely while probing.
        val second = async(Dispatchers.IO) { probe.await() }
        val third = async(Dispatchers.Default) { probe.awaitBlocking() }
        release.countDown()

        val results = listOf(first.await(), second.await(), third.await())
        assertEquals(listOf(true, true, true), results)
        assertEquals(1, calls.get())
        assertEquals(MpvAvailabilityState.Available, probe.state.value)
        assertTrue(probe.isAvailable)
        // Subsequent calls reuse the cached result without re-running the loader.
        assertTrue(probe.await())
        assertEquals(1, calls.get())
    }

    @Test
    fun singleFlightProbeHandlesFailureWithoutDeadlocking() = runBlocking {
        val calls = AtomicInteger(0)
        val probe = SingleFlightAvailabilityProbe {
            calls.incrementAndGet()
            false
        }

        val results = (1..4).map {
            async(Dispatchers.IO) { probe.await() }
        }.awaitAll()

        assertTrue(results.all { !it })
        assertEquals(1, calls.get())
        assertEquals(MpvAvailabilityState.Unavailable, probe.state.value)
        assertFalse(probe.isAvailable)
    }

    @Test
    fun fallbackPolicyAllowsCheckingWhenAvailabilityUnknownOrProbing() {
        assertTrue(
            MpvFallbackPolicy.shouldOfferFallbackForTarget(
                currentEngine = PlayerEngineKind.Media3,
                alreadyAttempted = false,
                errorCode = PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
                scheme = "https",
                host = "cdn.example.com",
                path = "/video.mkv",
                bridgeAvailable = MpvAvailabilityState.Unknown != MpvAvailabilityState.Unavailable,
            ),
        )
        assertTrue(
            MpvFallbackPolicy.shouldOfferFallbackForTarget(
                currentEngine = PlayerEngineKind.Media3,
                alreadyAttempted = false,
                errorCode = PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
                scheme = "https",
                host = "cdn.example.com",
                path = "/video.mkv",
                bridgeAvailable = MpvAvailabilityState.Probing != MpvAvailabilityState.Unavailable,
            ),
        )
        assertFalse(
            MpvFallbackPolicy.shouldOfferFallbackForTarget(
                currentEngine = PlayerEngineKind.Media3,
                alreadyAttempted = false,
                errorCode = PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
                scheme = "https",
                host = "cdn.example.com",
                path = "/video.mkv",
                bridgeAvailable = false,
            ),
        )
        assertEquals(MpvAvailabilityState.Unknown, MpvAvailabilityState.entries.first())
    }

    @Test
    fun asyncPreferencesInitializationPreservesExistingPrefsAndConcurrentUserEdits() {
        val appearance = InMemoryPrefs(mutableMapOf("theme_mode" to "amoled"))
        val playback = InMemoryPrefs(mutableMapOf("subtitle_override_ass" to false))
        val store = StillPreferencesStore.createForTesting(
            appearancePrefs = appearance,
            playbackPrefs = playback,
            loadSynchronously = false,
        )
        // User mutates ambient glow before async init finishes.
        store.setAmbientGlow(true)

        val latch = CountDownLatch(1)
        val thread = Thread {
            val deadline = System.currentTimeMillis() + 3_000L
            while (!store.initialized.value && System.currentTimeMillis() < deadline) {
                Thread.sleep(5)
            }
            latch.countDown()
        }
        thread.start()
        assertTrue(latch.await(4, TimeUnit.SECONDS))
        assertTrue(store.initialized.value)
        // Concurrent user edit must not be overwritten by async load.
        assertTrue(store.themeConfig.value.ambientGlow)
        // Existing user preference saved as false must survive upgrade even though default is now true.
        assertFalse(store.playbackPreferences.value.subtitleStyle.overrideAssStyles)
    }

    private class InMemoryPrefs(
        private val data: MutableMap<String, Any?> = mutableMapOf(),
    ) : SharedPreferences {
        private val listeners = LinkedHashSet<SharedPreferences.OnSharedPreferenceChangeListener>()

        override fun getAll(): MutableMap<String, *> = HashMap(data)
        override fun getString(key: String?, defValue: String?): String? = data[key] as? String ?: defValue
        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            (data[key] as? Set<String>)?.toMutableSet() ?: defValues
        override fun getInt(key: String?, defValue: Int): Int = data[key] as? Int ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = data[key] as? Long ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = data[key] as? Float ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = data[key] as? Boolean ?: defValue
        override fun contains(key: String?): Boolean = data.containsKey(key)
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {
            if (listener != null) listeners.add(listener)
        }
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {
            if (listener != null) listeners.remove(listener)
        }

        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val updates = mutableMapOf<String, Any?>()
            private val removals = mutableSetOf<String>()
            private var clear = false

            override fun putString(key: String?, value: String?) = apply { if (key != null) updates[key] = value }
            override fun putStringSet(key: String?, values: MutableSet<String>?) = apply { if (key != null) updates[key] = values?.toSet() }
            override fun putInt(key: String?, value: Int) = apply { if (key != null) updates[key] = value }
            override fun putLong(key: String?, value: Long) = apply { if (key != null) updates[key] = value }
            override fun putFloat(key: String?, value: Float) = apply { if (key != null) updates[key] = value }
            override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) updates[key] = value }
            override fun remove(key: String?) = apply { if (key != null) removals.add(key) }
            override fun clear() = apply { clear = true }
            override fun commit(): Boolean {
                apply()
                return true
            }
            override fun apply() {
                if (clear) data.clear()
                removals.forEach { data.remove(it) }
                updates.forEach { (k, v) -> data[k] = v }
                val changed = (removals + updates.keys).toList()
                listeners.toList().forEach { l -> changed.forEach { l.onSharedPreferenceChanged(this@InMemoryPrefs, it) } }
            }
        }
    }
}
