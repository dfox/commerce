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

    /**
     * Records one request. Every request is also recorded under [ALL], so a report can say how the
     * requests went as a whole.
     *
     * @param route the route, such as `POST /cart/{id}/items`
     * @param elapsed how long it took
     * @param status the answer's status, or 0 if none came
     */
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

    /**
     * Reads how each step of a ramp went.
     *
     * @return each step's times for every route, in order
     */
    fun steps(): List<List<RouteTimes>> =
        synchronized(lock) { steps.map { step -> step.map { (route, samples) -> samples.times(route) } } }

    /**
     * Reads how the requests since the last call went, and starts counting again.
     *
     * @return each route's times since the last call
     */
    fun takeInterval(): List<RouteTimes> =
        synchronized(lock) {
            val taken = interval
            interval = mutableMapOf()
            taken
        }.map { (route, samples) -> samples.times(route) }

    /**
     * Reads how the whole run went.
     *
     * @return each route's times over the run
     */
    fun run(): List<RouteTimes> = synchronized(lock) { run.map { (route, samples) -> samples.times(route) } }

    /** One route's answers, which only [Stats] adds to, under its lock */
    private class Samples {
        private var nanos = LongArray(64)
        private var size = 0
        private val statuses = mutableMapOf<Int, Int>()

        /**
         * Adds one request.
         *
         * @param elapsed how long it took
         * @param status the answer's status, or 0 if none came
         */
        fun add(elapsed: Duration, status: Int) {
            if (size == nanos.size) {
                nanos = nanos.copyOf(size * 2)
            }
            nanos[size] = elapsed.inWholeNanoseconds
            size += 1
            statuses[status] = (statuses[status] ?: 0) + 1
        }

        /**
         * Reads the times recorded so far. It's read under the lock, so the copy is what was recorded so
         * far.
         *
         * @param route the route they're for
         * @return the route's times
         */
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

    /** The route every request is recorded under too, and how a percentile is read */
    companion object {
        /** The route that every request is recorded under too */
        const val ALL = "all requests"

        /**
         * Finds the time that a share of requests took at most, by the nearest rank.
         *
         * @param sorted each request's time in nanoseconds, in order
         * @param percent the share, out of 100
         * @return the time, or zero if there are none
         */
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
 * How requests to a route went.
 *
 * @property route the route
 * @property count how many requests there were
 * @property statuses how many had each status
 * @property p50 how long half of them took at most
 * @property p95 how long 95% of them took at most
 * @property p99 how long 99% of them took at most
 * @property max how long the slowest took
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
    /**
     * Answers that mean something went wrong, rather than the shop refusing a request: a 5xx, or
     * none at all.
     */
    val errors: Int
        get() = statuses.filterKeys { it == 0 || it >= 500 }.values.sum()
}
