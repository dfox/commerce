package io.dfox.commerce.shoppers

import kotlin.time.Duration
import kotlin.time.Duration.Companion.nanoseconds

/**
 * How long each route took to answer, and with what status, both over the whole run and since
 * the last [takeInterval]. A status of 0 means no answer came at all, such as when the
 * connection was refused or timed out. Shoppers on many threads record at once, so each record
 * takes a lock, which is held only to add one number.
 */
class Stats {
    private val lock = Any()

    private val run = mutableMapOf<String, Samples>()

    private var interval = mutableMapOf<String, Samples>()

    // Each step of a ramp's, in order, from the step that was current when each was recorded
    private val steps = mutableListOf<MutableMap<String, Samples>>(mutableMapOf())

    /** Every request is also recorded under [ALL], so a report can say how the requests went as a whole */
    fun record(route: String, elapsed: Duration, status: Int) {
        synchronized(lock) {
            listOf(run, interval, steps.last()).forEach { samples ->
                samples.getOrPut(route) { Samples() }.add(elapsed, status)
                samples.getOrPut(ALL) { Samples() }.add(elapsed, status)
            }
        }
    }

    /** Records what follows under the next step of a ramp */
    fun nextStep() {
        synchronized(lock) { steps.add(mutableMapOf()) }
    }

    /** Each step's times for every route, in order */
    fun steps(): List<List<RouteTimes>> =
        synchronized(lock) { steps.map { step -> step.map { (route, samples) -> samples.times(route) } } }

    /** Each route's times since the last call, and starts counting again */
    fun takeInterval(): List<RouteTimes> =
        synchronized(lock) {
            val taken = interval
            interval = mutableMapOf()
            taken
        }.map { (route, samples) -> samples.times(route) }

    /** Each route's times over the whole run */
    fun run(): List<RouteTimes> = synchronized(lock) { run.map { (route, samples) -> samples.times(route) } }

    /** One route's answers, which only [Stats] adds to, under its lock */
    private class Samples {
        private var nanos = LongArray(64)
        private var size = 0
        private val statuses = mutableMapOf<Int, Int>()

        fun add(elapsed: Duration, status: Int) {
            if (size == nanos.size) {
                nanos = nanos.copyOf(size * 2)
            }
            nanos[size] = elapsed.inWholeNanoseconds
            size += 1
            statuses[status] = (statuses[status] ?: 0) + 1
        }

        // Read under the lock, so the copy is what was recorded so far
        fun times(route: String): RouteTimes {
            val sorted = nanos.copyOf(size).apply { sort() }
            return RouteTimes(
                route,
                count = size,
                statuses = statuses.toMap(),
                p50 = percentile(sorted, 50),
                p95 = percentile(sorted, 95),
                p99 = percentile(sorted, 99),
                max = sorted.lastOrNull()?.nanoseconds ?: Duration.ZERO
            )
        }
    }

    companion object {
        /** The route that every request is recorded under too */
        const val ALL = "all requests"

        /** The time that [percent] of [sorted] took at most, by the nearest rank, or zero if there are none */
        fun percentile(sorted: LongArray, percent: Int): Duration {
            if (sorted.isEmpty()) {
                return Duration.ZERO
            }
            val rank = Math.ceilDiv(percent * sorted.size, 100).coerceIn(1, sorted.size)
            return sorted[rank - 1].nanoseconds
        }
    }
}

/**
 * How [count] requests to [route] went: how many had each status, and how long they took at the
 * 50th, 95th and 99th percentiles, and at most
 */
data class RouteTimes(
    val route: String,
    val count: Int,
    val statuses: Map<Int, Int>,
    val p50: Duration,
    val p95: Duration,
    val p99: Duration,
    val max: Duration
) {
    /** Answers that mean something went wrong, rather than the shop refusing a request: a 5xx, or none at all */
    val errors: Int
        get() = statuses.filterKeys { it == 0 || it >= 500 }.values.sum()
}
