package dev.nativeanime.alpha

import com.sun.net.httpserver.HttpServer
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URI
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.ceil
import kotlin.system.measureTimeMillis
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SubtitleStartupRegressionTest {
    @Test
    fun concurrentHttpProbesKeepEveryResultInTrackOrder() = runBlocking {
        val server = HttpServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0)
        val workers = Executors.newFixedThreadPool(3)
        val active = AtomicInteger()
        val peak = AtomicInteger()
        val hits = AtomicInteger()
        val inputs = listOf("preferred", "forced", "other")
        server.executor = workers
        inputs.forEachIndexed { index, label ->
            server.createContext("/$label") { exchange ->
                hits.incrementAndGet()
                peak.accumulateAndGet(active.incrementAndGet(), ::maxOf)
                try {
                    Thread.sleep(80L + (2 - index) * 20L)
                    val reply = label.toByteArray()
                    exchange.sendResponseHeaders(200, reply.size.toLong())
                    exchange.responseBody.use { it.write(reply) }
                } finally {
                    active.decrementAndGet()
                    exchange.close()
                }
            }
        }
        server.start()
        try {
            suspend fun fetch(label: String) = withContext(Dispatchers.IO) {
                URI("http://127.0.0.1:${server.address.port}/$label").toURL().openConnection().apply {
                    connectTimeout = 2_000
                    readTimeout = 2_000
                }.getInputStream().bufferedReader().use { it.readText() }
            }

            val baseline = List(7) {
                measureTimeMillis { assertEquals(inputs, inputs.map { fetch(it) }) }
            }
            assertEquals(1, peak.get())
            val concurrent = List(7) {
                measureTimeMillis {
                    assertEquals(inputs, runOrderedSubtitleTasks(inputs, Semaphore(3), ::fetch))
                }
            }
            assertEquals(3, peak.get())
            assertEquals(42, hits.get())
            fun percentile(samples: List<Long>, p: Double) =
                samples.sorted()[ceil(samples.size * p).toInt() - 1]
            println("subtitle HTTP fixture n=7 before-p50=${percentile(baseline, .50)}ms " +
                "before-p95=${percentile(baseline, .95)}ms after-p50=${percentile(concurrent, .50)}ms " +
                "after-p95=${percentile(concurrent, .95)}ms requests=3/run")
        } finally {
            server.stop(0)
            workers.shutdownNow()
        }
    }

    @Test
    fun cancellationReleasesSlotsAndDoesNotStartQueuedTracks() = runBlocking {
        val started = CountDownLatch(3)
        val entered = AtomicInteger()
        val permits = Semaphore(3)
        val work = async(Dispatchers.Default) {
            runOrderedSubtitleTasks((1..6).toList(), permits) {
                entered.incrementAndGet()
                started.countDown()
                awaitCancellation()
            }
        }
        assertTrue(started.await(2, TimeUnit.SECONDS))
        work.cancelAndJoin()
        assertEquals(3, entered.get())
        assertEquals(3, permits.availablePermits)
    }
}
