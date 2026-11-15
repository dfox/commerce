package io.dfox.commerce.infrastructure.messaging

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicLongArray
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.ceil
import kotlin.math.log2
import kotlin.math.pow
import kotlin.time.Duration
import kotlin.time.TimeSource

/**
 * How long each [Step] of saving took on this node, for each topic, so that a load test can see
 * where a slow save spends its time. A coroutine dump shows where saves wait at one moment, and
 * this shows how long they waited over a stretch of a run.
 *
 * Every save records several steps, so recording one is a few atomic adds into fixed buckets,
 * rather than a lock or a list of samples that grows. A percentile is the top of its bucket, so
 * it's at most a fifth above the true time. A step recorded while [take] runs may be left out.
 */
class SaveTimings {

    private val current = AtomicReference(ConcurrentHashMap<Pair<String, Step>, Histogram>())

    fun record(log: String, step: Step, took: Duration) {
        current.get().computeIfAbsent(log to step) { Histogram() }.add(took)
    }

    /** Runs [block], recording how long it took as [step] of [log], whether it returns or throws */
    suspend fun <T> time(log: String, step: Step, block: suspend () -> T): T {
        val started = TimeSource.Monotonic.markNow()
        try {
            return block()
        } finally {
            record(log, step, started.elapsedNow())
        }
    }

    /** A table of every step's times since the last call, by topic, and starts counting again */
    fun take(): String {
        val taken = current.getAndSet(ConcurrentHashMap())
        val rows = taken.entries.sortedWith(compareBy({ it.key.first }, { it.key.second.ordinal }))
        return buildString {
            appendLine(ROW.format("Save timings since the last, in ms", "", "count", "p50", "p95", "p99", "max"))
            rows.forEach { (key, histogram) ->
                val (log, step) = key
                appendLine(
                    ROW.format(
                        log,
                        step.label,
                        histogram.count().toString(),
                        millis(histogram.percentile(50)),
                        millis(histogram.percentile(95)),
                        millis(histogram.percentile(99)),
                        millis(histogram.max())
                    )
                )
            }
        }
    }

    /** One part of a save. A save records the first three and the last, and the projection the rest. */
    enum class Step(val label: String) {
        /** Waiting for the aggregate's lock, which unrelated aggregates can share */
        LOCK("lock"),

        /** Writing the event to its topic, and checking that this node's claim still holds */
        WRITE("write to topic"),

        /** From writing the event until the store has it, however many runs that takes */
        PROJECTION("wait for projection"),

        /** Waiting for the run before to end, for each save or read that asks for one */
        TURN("run: wait for its turn"),

        /** A whole run that wrote everything it read, which the next four steps are part of */
        RUN("run: whole"),

        /**
         * A run that failed or was cancelled before it ended, until it stopped. The batches it wrote
         * are kept, so the next run starts from the last of them, and repeats the batch it was on.
         */
        ABANDONED("run: given up"),

        /** Asking the topic for what's new and fetching it, in each run */
        READ_TOPIC("run: read topic"),

        /** Reading what a batch needs from the store and applying its events */
        APPLY("batch: read and apply"),

        /** Writing a batch, with the positions it reached, to the store */
        WRITE_STORE("batch: write store"),

        /** Sending a save to the node that owns its aggregate, until it answers */
        SENT("sent to another node")
    }

    /** Durations counted in buckets that each reach a quarter of a doubling further than the last */
    private class Histogram {
        private val buckets = AtomicLongArray(BUCKETS)
        private val max = AtomicLong()

        fun add(took: Duration) {
            val nanos = took.inWholeNanoseconds
            val _ = buckets.incrementAndGet(bucketOf(nanos))
            val _ = max.accumulateAndGet(nanos, ::maxOf)
        }

        fun count(): Long = (0 until BUCKETS).sumOf(buckets::get)

        fun max(): Long = max.get()

        /** The top of the bucket that the [percent]th duration is in, or [max] if that's lower */
        fun percentile(percent: Int): Long {
            val rank = ceil(count() * percent / 100.0).toLong().coerceAtLeast(1)
            var seen = 0L
            for (bucket in 0 until BUCKETS) {
                seen += buckets.get(bucket)
                if (seen >= rank) {
                    return minOf(topOf(bucket), max())
                }
            }
            return max()
        }

        private fun bucketOf(nanos: Long): Int =
            if (nanos <= SMALLEST) 0
            else ceil(log2(nanos.toDouble() / SMALLEST) * PER_DOUBLING).toInt().coerceAtMost(BUCKETS - 1)

        private fun topOf(bucket: Int): Long = (SMALLEST * 2.0.pow(bucket.toDouble() / PER_DOUBLING)).toLong()
    }

    private companion object {
        // A microsecond, below which every duration counts as one
        const val SMALLEST = 1_000L

        const val PER_DOUBLING = 4

        // Up to about 4 minutes, longer than any request waits
        const val BUCKETS = 112

        const val ROW = "%-14s %-24s %8s %8s %8s %8s %8s"

        fun millis(nanos: Long): String {
            val ms = nanos / 1_000_000.0
            return if (ms < 10) "%.1f".format(ms) else "%.0f".format(ms)
        }
    }
}
