package dev.nativeanime.alpha

import android.os.SystemClock
import kotlin.math.ceil
import java.util.concurrent.atomic.AtomicLong

/** Process-local timings. Stage names are app constants; no provider payload is recorded. */
internal object StartupLatency {
    private const val MAX_SAMPLES = 128
    private val ids = AtomicLong()
    private val lock = Any()
    private val samples = mutableMapOf<String, ArrayDeque<Long>>()
    private val counts = mutableMapOf<String, Long>()
    private val recent = ArrayDeque<Trace>()

    class Trace internal constructor(val id: Long) {
        private val started = SystemClock.elapsedRealtime()
        private val marks = linkedMapOf<String, Long>()
        private var prefetchTrace: ULong? = null

        fun adoptPrefetch(id: ULong) {
            prefetchTrace = id
            increment("prefetch-adopted")
        }

        fun mark(stage: String) {
            if (marks.containsKey(stage)) return
            val elapsed = SystemClock.elapsedRealtime() - started
            marks[stage] = elapsed
            record(stage, elapsed)
        }

        fun span(stage: String, beganAt: Long) {
            val duration = SystemClock.elapsedRealtime() - beganAt
            marks[stage] = duration
            record(stage, duration)
        }

        fun increment(counter: String, amount: Int = 1) {
            synchronized(lock) { counts[counter] = (counts[counter] ?: 0L) + amount }
        }

        fun format() = buildString {
            append("startupTrace=$id")
            prefetchTrace?.let { append(" prefetchTrace=$it") }
            marks.forEach { (stage, time) -> append(" $stage=${time}ms") }
        }
    }

    fun begin() = synchronized(lock) {
        Trace(ids.incrementAndGet()).also {
            if (recent.size == 32) recent.removeFirst()
            recent.addLast(it)
        }
    }

    fun traceById(id: Long): Trace? = synchronized(lock) {
        if (id <= 0L) null else recent.lastOrNull { it.id == id }
    }

    fun incrementCounter(counter: String, amount: Int = 1) = synchronized(lock) {
        counts[counter] = (counts[counter] ?: 0L) + amount
    }

    fun recentTraces(): String = synchronized(lock) {
        recent.takeLast(12).joinToString("\n") { it.format() }
    }

    private fun record(stage: String, value: Long) = synchronized(lock) {
        val recent = samples.getOrPut(stage) { ArrayDeque() }
        if (recent.size == MAX_SAMPLES) recent.removeFirst()
        recent.addLast(value)
    }

    fun summary(): String = synchronized(lock) {
        val percentiles = samples.entries.joinToString("\n") { (stage, values) ->
            val ordered = values.sorted()
            val p50 = ordered[ceil(ordered.size * .50).toInt() - 1]
            val p95 = ordered[ceil(ordered.size * .95).toInt() - 1]
            "$stage n=${ordered.size} p50=${p50}ms p95=${p95}ms"
        }
        val counters = counts.entries.joinToString(" ") { "${it.key}=${it.value}" }
        fun hitRate(hits: String, attempts: String): String? {
            val denominator = counts[attempts]?.takeIf { it > 0 } ?: return null
            return "${100 * (counts[hits] ?: 0L) / denominator}%"
        }
        val rates = listOfNotNull(
            hitRate("episode-memory-hits", "episode-initial-lookups")?.let { "episodeMemoryHitRate=$it" },
            hitRate("episode-disk-hits", "episode-disk-lookups")?.let { "episodeDiskHitRate=$it" },
        ).joinToString(" ")
        listOf(percentiles, counters, rates).filter(String::isNotBlank).joinToString("\n")
    }
}
