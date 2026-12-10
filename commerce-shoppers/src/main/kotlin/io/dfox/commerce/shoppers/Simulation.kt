package io.dfox.commerce.shoppers

import com.github.michaelbull.result.Result
import com.github.michaelbull.result.coroutines.coroutineBinding
import com.github.michaelbull.result.getError
import com.github.michaelbull.result.getOrElse
import io.dfox.commerce.api.AdminProduct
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
 * Every arrival, and what each shopper will do, is drawn from the seed before the run starts,
 * against the catalog as the run first reads it. Then the run receives stock for everything the
 * shoppers will buy, so nothing sells out, and a run with the same seed on the same shop sends the
 * same requests at the same moments, whatever the shop answers.
 *
 * The admin does a round of work every [adminEvery]. It prints a line to [out] every
 * [reportEvery], and a summary at the end. Its own requests for
 * the report, such as the subscriptions' backlog, are timed apart from the shoppers', so they
 * don't change what the report says about them.
 *
 * @param settings how shoppers are sent
 * @param client what sends the requests
 * @param adminToken gives the bearer token for the admin, and for the run's own requests to the
 * admin's routes, such as stocking up and reading the sales
 * @param out where the report is printed
 * @param reportEvery how often a line is printed
 * @param adminEvery how often the admin does a round of work
 * @param settleWithin how long the subscriptions have to catch up before the summary
 */
class Simulation(
    private val settings: Settings,
    private val client: HttpClient,
    private val adminToken: suspend () -> String?,
    private val out: (String) -> Unit = ::println,
    private val reportEvery: Duration = 5.seconds,
    private val adminEvery: Duration = 5.seconds,
    private val settleWithin: Duration = 1.minutes
) {
    private val stats = Stats()

    // The report's own requests, which aren't part of the load
    private val observer = Shop(client, Stats(), token = adminToken)

    private val visits = ConcurrentLinkedQueue<Visit>()

    private val arrived = AtomicInteger()

    private val shopping = AtomicInteger()

    private val admin = Admin(Shop(client, stats, token = adminToken), Random(settings.seed - 1))

    private val started = TimeSource.Monotonic.markNow()

    /**
     * Runs the shoppers and prints what happened.
     *
     * @return what the run did, or the refusal if the shop can't be reached at all, or refuses to be
     * stocked up
     */
    suspend fun run(): Result<RunSummary, Refusal> = coroutineBinding {
        val before = awaitSales().bind()
        val catalog = readCatalog().bind()
        val arrivals = arrivals(catalog)
        val stockedUp = stockUp(arrivals).bind()
        out("Stocked up $stockedUp products for ${arrivals.sumOf { it.size }} shoppers")
        out("Sending shoppers to ${settings.target} for ${settings.duration}, at ${settings.rates.joinToString(", ") { "${it}/s" }}, with seed ${settings.seed}")
        coroutineScope {
            val shoppers = SupervisorJob(coroutineContext.job)
            val adminAtWork = if (settings.admin) launch { adminAtWork() } else null
            val reporter = launch { report() }
            arrivals.forEachIndexed { index, step ->
                if (index > 0) {
                    stats.nextStep()
                }
                arrive(step, CoroutineScope(coroutineContext + shoppers))
            }
            out("Shoppers have stopped arriving. Waiting up to $GRACE for ${shopping.get()} still shopping")
            val _ = withTimeoutOrNull(GRACE) { shoppers.children.toList().joinAll() }
            shoppers.cancelAndJoin()
            adminAtWork?.cancelAndJoin()
            reporter.cancelAndJoin()
        }
        val summary = summarize(before, stockedUp)
        print(summary)
        summary
    }

    /**
     * Every product, and the facets in each language, as the shop has them before the run. They're
     * put in an order of their own, since the shop lists products by name, which the admin's edits
     * change, and the same seed should choose the same products on the next run.
     */
    private suspend fun readCatalog(): Result<Catalog, Refusal> = coroutineBinding {
        val products = mutableListOf<AdminProduct>()
        var after: String? = null
        do {
            val page = observer.findAdminProducts(after).bind()
            products += page.items
            after = page.next
        } while (after != null)
        val facets = LANGUAGES.associateWith { language ->
            Shop(client, Stats(), language).findFacets().bind()
                .sortedBy { it.attributeId.toString() }
                .map { facet -> facet.copy(values = facet.values.sortedBy { it.value }) }
        }
        Catalog(products.sortedBy { it.sku }, facets)
    }

    /**
     * Each step's arrivals, in order, each with when it comes from the start of its step. The
     * time between arrivals that come at random, at a rate, is exponential. Each shopper's plan,
     * and how long they read each page, come from a seed of their own, so a shopper's visit
     * doesn't depend on how many came before.
     */
    private fun arrivals(catalog: Catalog): List<List<Arrival>> {
        val random = Random(settings.seed)
        var index = 0
        return settings.rates.map { rate ->
            buildList {
                var at = Duration.ZERO
                while (true) {
                    at += (-ln(1 - random.nextDouble()) / rate).seconds
                    if (at >= settings.step) {
                        break
                    }
                    index += 1
                    val language = if (random.nextDouble() < SPANISH) "es" else "en"
                    val own = Random(settings.seed + index)
                    add(Arrival(at, language, plan = Plan.draw(own, catalog, language), random = own))
                }
            }
        }
    }

    /**
     * Receives as much of each product as every plan together could have in carts at once, so that
     * nothing sells out during the run, and returns how many products it stocked. A product's
     * stock ends the run at least where it started, which leaves one sold out on purpose sold out.
     */
    private suspend fun stockUp(arrivals: List<List<Arrival>>): Result<Int, Refusal> = coroutineBinding {
        val demand = arrivals.flatten()
            .flatMap { it.plan.demand.entries }
            .groupingBy { it.key }
            .fold(0) { total, entry -> total + entry.value }
        demand.forEach { (productId, quantity) ->
            val _ = observer.receiveStock(productId, quantity).bind()
        }
        demand.size
    }

    /** Lets in each of [step]'s shoppers when they're due, in [scope], and returns when the step ends */
    private suspend fun arrive(step: List<Arrival>, scope: CoroutineScope) {
        val started = TimeSource.Monotonic.markNow()
        step.forEach { arrival ->
            delay(arrival.at - started.elapsedNow())
            arrived.incrementAndGet()
            val shopper = Shopper(
                shop = Shop(client, stats, language = arrival.language),
                plan = arrival.plan,
                random = arrival.random,
                pause = settings.pause
            )
            val _ = scope.launch { visit(shopper) }
        }
        delay(settings.step - started.elapsedNow())
    }

    /**
     * A shopper due [at] from the start of their step, asking in [language], whose page reading
     * comes from [random].
     *
     * @property at when they're due, from the start of their step
     * @property language the language they ask in
     * @property plan what they'll do
     * @property random how long they read each page
     */
    private class Arrival(val at: Duration, val language: String, val plan: Plan, val random: Random)

    /** Lets [shopper] visit the shop, and records how the visit ended */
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

    /** Lets the admin do a round of work every [adminEvery], until cancelled */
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
    private suspend fun summarize(before: SalesSummary, stockedUp: Int): RunSummary {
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
            stockedUp = stockedUp,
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

    /** Prints [summary] as the run's report */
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
            out("Admin: ${summary.edited} edited, ${summary.editConflicts} edits made again after a conflict, ${summary.adminFailures} failed")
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

    /** The time in milliseconds, or "-" if there's none */
    private fun Duration?.millis(): String = this?.let { "${it.inWholeMilliseconds}ms" } ?: "-"

    /**
     * The sales before the run, once the shop answers. A node answers 503 while it starts, as
     * every node does just after `./start-cluster.sh`, so that's waited out, for up to
     * [START_WAIT]. Anything else it refuses ends the run.
     */
    private suspend fun awaitSales(): Result<SalesSummary, Refusal> {
        val started = TimeSource.Monotonic.markNow()
        var sales = observer.findSalesSummary()
        if (sales.isStarting()) {
            out("${settings.target} is starting, so the shoppers wait for it")
        }
        while (sales.isStarting() && started.elapsedNow() < START_WAIT) {
            delay(START_POLL)
            sales = observer.findSalesSummary()
        }
        return sales
    }

    /** Whether the shop refused the request because it's starting */
    private fun Result<SalesSummary, Refusal>.isStarting(): Boolean = getError()?.status == SERVICE_UNAVAILABLE

    private companion object {
        /** How long a shop that's starting has to answer before the run gives up */
        val START_WAIT = 3.minutes

        val START_POLL = 1.seconds

        const val SERVICE_UNAVAILABLE = 503

        /** How long shoppers still in the shop when arrivals stop have to finish */
        val GRACE = 1.minutes

        val SETTLE_POLL = 500.milliseconds

        const val SPANISH = 0.3

        val LANGUAGES = listOf("en", "es")
    }
}

/**
 * What a run did.
 *
 * @property shoppers how many shoppers arrived
 * @property outcomes how many visits ended each way
 * @property failures how many visits failed with each refusal
 * @property routes how each route answered over the run
 * @property steps how each route answered in each step of a ramp, with the step's rate
 * @property stockedUp how many products the run stocked up before the shoppers came
 * @property edited how many edits the admin made
 * @property editConflicts how many of the admin's edits were made again after a conflict
 * @property adminFailures how many of the admin's requests the shop failed
 * @property settled whether the subscriptions caught up before the report was read
 * @property ordersCounted how many orders the sales counted during the run, or null if they couldn't
 * be read
 * @property ordersPaid how many orders the shoppers paid for
 * @property revenueCounted how much revenue the sales counted during the run, or null if they couldn't
 * be read
 * @property revenuePaid how much the shoppers paid
 */
data class RunSummary(
    val shoppers: Int,
    val outcomes: Map<Outcome, Int>,
    val failures: Map<Refusal, Int>,
    val routes: List<RouteTimes>,
    val steps: List<Pair<Double, List<RouteTimes>>>,
    val stockedUp: Int,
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
