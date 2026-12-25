package dev.nativeanime.alpha

import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import uniffi.native_anime_core.activeCancellationProbes
import uniffi.native_anime_core.bindingProtocolVersion
import uniffi.native_anime_core.waitForCancellationProbe

@RunWith(AndroidJUnit4::class)
class NativeBindingTest {
    @Test
    fun roundTripAndCancellationReachNativeCode() = runBlocking {
        assertEquals(1u, bindingProtocolVersion())
        assertEquals(0u, activeCancellationProbes())
        val request = launch(Dispatchers.Default) { waitForCancellationProbe() }
        try {
            withTimeout(5_000) {
                while (activeCancellationProbes() != 1u) delay(20)
            }
        } finally {
            request.cancelAndJoin()
        }
        withTimeout(5_000) {
            while (activeCancellationProbes() != 0u) delay(20)
        }
        assertEquals(1u, bindingProtocolVersion())
    }
}
