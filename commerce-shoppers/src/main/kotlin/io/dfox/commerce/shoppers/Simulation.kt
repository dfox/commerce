package io.dfox.commerce.shoppers

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import com.github.michaelbull.result.getOrElse
import io.dfox.commerce.api.SalesSummary
import io.ktor.client.HttpClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.math.BigDecimal
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.ln
import kotlin.random.Random
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit
import kotlin.time.TimeSource

/**
 * A run of shoppers, and an admin, against the shop that [client] reaches, as [settings] say.
 * Shoppers arrive at random moments, so many a second on average, rather than a fixed number of
 * them taking turns. If the shop slows down, they keep arriving, and the number shopping at once
 * grows, as it would in a real shop, which is what shows where it struggles.
 *
 * The admin does a round of work every [adminEvery]. It prints a line to [out] every
 * [reportEvery], and a summary at the end. Its own requests for
 * the report, such as the subscriptions' backlog, are timed apart from the shoppers', so they
 * don't change what the report says about them.
 */
class Simulation(
    private val settings: Settings,
    private val client: HttpClient,
    private val out: (String) -> Unit = ::println,
    private val reportEvery: Duration = 5.seconds,
    private val adminEvery: Duration = 5.seconds,
    private val settleWithin: Duration = 1.minutes
) {
    private val stats = Stats()

    // The report's own requests, which aren't part of the load
    private val observer = Shop(client, Stats())

    private val random = Random(settings.seed)

    private val visits = ConcurrentLinkedQueue<Visit>()

    private val arrived = AtomicInteger()

    private val shopping = AtomicInteger()

    private val admin = Admin(Shop(client, stats), Random(settings.seed - 1))

    private val started = TimeSource.Monotonic.markNow()

    /** Runs the shoppers, prints what happened, and returns it, or the refusal if the shop can't be reached at all */
    suspend fun run(): Result<RunSummary, Refusal> {
        val before = observer.findSalesSummary().getOrElse { return Err(it) }
        out("Sending shoppers to ${settings.target} for ${settings.duration}, at ${settings.rates.joinToString(", ") { "${it}/s" }}, with seed ${settings.seed}")
        coroutineScope {
            val shoppers = SupervisorJob(coroutineContext.job)
            val adminAtWork = if (settings.admin) launch { adminAtWork() } else null
            val reporter = launch { report() }
            settings.rates.forEachIndexed { index, rate ->
                if (index > 0) {
                    stats.nextStep()
                }
                arrive(rate, CoroutineScope(coroutineContext + shoppers))
            }
            out("Shoppers have stopped arriving. Waiting up to $GRACE for ${shopping.get()} still shopping")
            val _ = withTimeoutOrNull(GRACE) { shoppers.children.toList().joinAll() }
            shoppers.cancelAndJoin()
            adminAtWork?.cancelAndJoin()
            reporter.cancelAndJoin()
        }
        val summary = summarize(before)
        print(summary)
        return Ok(summary)
    }

    /** Lets shoppers in at [rate] a second on average, for one step, each in [scope] */
    private suspend fun arrive(rate: Double, scope: CoroutineScope) {
        val step = TimeSource.Monotonic.markNow()
        while (true) {
            // The time between arrivals that come at random, at a rate, is exponential
            val wait = (-ln(1 - random.nextDouble()) / rate).seconds
            if (step.elapsedNow() + wait >= settings.step) {
                delay(settings.step - step.elapsedNow())
                return
            }
            delay(wait)
            val index = arrived.incrementAndGet()
            val language = if (random.nextDouble() < SPANISH) "es" else "en"
            val shopper = Shopper(Shop(client, stats, language), Random(settings.seed + index), settings.pause)
            val _ = scope.launch { visit(shopper) }
        }
    }

    private suspend fun visit(shopper: Shopper) {
        shopping.incrementAndGet()
        try {
            visits.add(shopper.visit())
        } catch (e: CancellationException) {
            visits.add(Visit(Outcome.CUT_OFF))
            throw e
        } catch (e: Exception) {
            // A shopper that throws is a bug in the script, which is reported rather than lost
            visits.add(Visit(Outcome.FAILED, failure = Refusal(Shop.NO_ANSWER, e.toString())))
        } finally {
            shopping.decrementAndGet()
        }
    }

    private suspend fun adminAtWork() {
        while (true) {
            admin.work()
            delay(adminEvery)
        }
    }

    /** Prints a line every [reportEvery] about the requests since the last */
    private suspend fun report() {
        while (true) {
            delay(reportEvery)
            val interval = stats.takeInterval()
            val all = interval.firstOrNull { it.route == Stats.ALL }
            val slowest = interval.filter { it.route != Stats.ALL }.maxByOrNull { it.p95 }
            val backlog = observer.findSubscriptions().getOrElse { null }?.subscriptions?.sumOf { it.backlog }
            out(
                listOf(
                    "%5ds".format(started.elapsedNow().inWholeSeconds),
                    "shopping ${shopping.get()}",
                    "paid ${visits.count { it.paid != null }}",
                    "requests %.0f/s".format((all?.count ?: 0) / reportEvery.toDouble(DurationUnit.SECONDS)),
                    "p95 ${all?.p95.millis()}",
                    "slowest ${slowest?.let { "${it.route} ${it.p95.millis()}" } ?: "-"}",
                    "errors ${all?.errors ?: 0}",
                    "backlog ${backlog ?: "?"}"
                ).joinToString("  ")
            )
        }
    }

    /**
     * What the run did, once the subscriptions have caught up, so that the sales have counted
     * every order the shoppers paid for. The sales should have grown by exactly those orders and
     * their totals, unless something else used the shop meanwhile.
     */
    private suspend fun summarize(before: SalesSummary): RunSummary {
        val settled = settle()
        val after = observer.findSalesSummary().getOrElse { null }
        val paid = visits.filter { it.paid != null }
        val revenue = paid.fold(BigDecimal.ZERO) { total, visit -> total + (visit.paid ?: BigDecimal.ZERO) }
        return RunSummary(
            shoppers = arrived.get(),
            outcomes = visits.groupingBy { it.outcome }.eachCount(),
            failures = visits.mapNotNull { it.failure }.groupingBy { it }.eachCount(),
            routes = stats.run(),
            steps = settings.rates.zip(stats.steps()),
            restocked = admin.restocked.get(),
            edited = admin.edited.get(),
            editConflicts = admin.conflicts.get(),
            adminFailures = admin.failures.get(),
            settled = settled,
            ordersCounted = after?.let { it.orders - before.orders },
            ordersPaid = paid.size,
            revenueCounted = after?.let { BigDecimal(it.revenue.amount) - BigDecimal(before.revenue.amount) },
            revenuePaid = revenue
        )
    }

    /** Waits until no subscription has a backlog, and says whether that happened within [settleWithin] */
    private suspend fun settle(): Boolean =
        withTimeoutOrNull(settleWithin) {
            while (observer.findSubscriptions().getOrElse { null }?.subscriptions?.any { it.backlog > 0 } != false) {
                delay(SETTLE_POLL)
            }
            true
        } ?: false

    private fun print(summary: RunSummary) {
        out("")
        out("${summary.shoppers} shoppers in ${started.elapsedNow().inWholeSeconds}s")
        Outcome.entries.forEach { outcome ->
            val count = summary.outcomes[outcome] ?: 0
            if (count > 0) {
                out("  %-20s %6d  %5.1f%%".format(outcome.name.lowercase().replace('_', ' '), count, 100.0 * count / summary.shoppers.coerceAtLeast(1)))
            }
        }
        summary.failures.forEach { (refusal, count) -> out("  failed with ${refusal.status} ${refusal.code ?: ""}: $count") }
        if (settings.admin) {
            out("Admin: ${summary.restocked} restocked, ${summary.edited} edited, ${summary.editConflicts} edits made again after a conflict, ${summary.adminFailures} failed")
        }
        out("")
        out("%-45s %7s %6s %8s %8s %8s %8s  %s".format("route", "count", "errors", "p50", "p95", "p99", "max", "refused"))
        summary.routes.sortedWith(compareBy<RouteTimes> { it.route == Stats.ALL }.thenBy { it.route }).forEach { route ->
            val refused = route.statuses.filterKeys { it in 400..499 }.entries.sortedBy { it.key }.joinToString(" ") { (status, count) -> "$status×$count" }
            out(
                "%-45s %7d %6d %8s %8s %8s %8s  %s".format(
                    route.route,
                    route.count,
                    route.errors,
                    route.p50.millis(),
                    route.p95.millis(),
                    route.p99.millis(),
                    route.max.millis(),
                    refused
                )
            )
        }
        if (summary.steps.size > 1) {
            out("")
            out("%10s %12s %8s %8s %6s".format("rate", "requests/s", "p95", "p99", "errors"))
            summary.steps.forEach { (rate, routes) ->
                val all = routes.firstOrNull { it.route == Stats.ALL }
                out(
                    "%10s %12.0f %8s %8s %6d".format(
                        "$rate/s",
                        (all?.count ?: 0) / settings.step.toDouble(DurationUnit.SECONDS),
                        all?.p95.millis(),
                        all?.p99.millis(),
                        all?.errors ?: 0
                    )
                )
            }
        }
        out("")
        if (!summary.settled) {
            out("The subscriptions still had a backlog after $settleWithin, so the sales may not have counted every order yet")
        }
        out("Orders: ${summary.ordersPaid} paid for, ${summary.ordersCounted ?: "?"} counted by the sales")
        out("Revenue: ${summary.revenuePaid} paid, ${summary.revenueCounted ?: "?"} counted by the sales")
        out(if (summary.adds) "The shop adds up" else "The shop doesn't add up, unless something else used it during the run")
    }

    private fun Duration?.millis(): String = this?.let { "${it.inWholeMilliseconds}ms" } ?: "-"

    private companion object {
        /** How long shoppers still in the shop when arrivals stop have to finish */
        val GRACE = 1.minutes

        val SETTLE_POLL = 500.milliseconds

        const val SPANISH = 0.3
    }
}

/**
 * What a run did: how each shopper's visit ended, how each route answered, over the run and in
 * each step of a ramp, what the admin did, and whether the sales grew by what the shoppers paid
 */
data class RunSummary(
    val shoppers: Int,
    val outcomes: Map<Outcome, Int>,
    val failures: Map<Refusal, Int>,
    val routes: List<RouteTimes>,
    val steps: List<Pair<Double, List<RouteTimes>>>,
    val restocked: Int,
    val edited: Int,
    val editConflicts: Int,
    val adminFailures: Int,
    val settled: Boolean,
    val ordersCounted: Int?,
    val ordersPaid: Int,
    val revenueCounted: BigDecimal?,
    val revenuePaid: BigDecimal
) {
    /** Whether the sales counted exactly the orders the shoppers paid for, and their totals */
    val adds: Boolean
        get() = ordersCounted == ordersPaid && revenueCounted?.compareTo(revenuePaid) == 0
}
