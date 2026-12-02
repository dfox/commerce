package io.dfox.commerce.shoppers

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

class StatsTest {

    @Test
    fun `percentiles are the nearest rank`() {
        val sorted = LongArray(100) { (it + 1) * 1_000_000L }

        assertEquals(50.milliseconds, Stats.percentile(sorted, 50))
        assertEquals(95.milliseconds, Stats.percentile(sorted, 95))
        assertEquals(1.milliseconds, Stats.percentile(longArrayOf(1_000_000L), 99))
        assertEquals(Duration.ZERO, Stats.percentile(LongArray(0), 50))
    }

    @Test
    fun `each route and every request together are counted`() {
        val stats = Stats()
        stats.record("GET /products", 10.milliseconds, 200)
        stats.record("GET /products", 30.milliseconds, 200)
        stats.record("POST /checkout/{id}/complete", 20.milliseconds, 402)
        stats.record("POST /checkout/{id}/complete", 40.milliseconds, 503)

        val routes = stats.run().associateBy { it.route }

        assertEquals(2, routes.getValue("GET /products").count)
        assertEquals(30.milliseconds, routes.getValue("GET /products").max)
        assertEquals(mapOf(402 to 1, 503 to 1), routes.getValue("POST /checkout/{id}/complete").statuses)
        // A refusal is the shop working as it should, so only the 503 is an error
        assertEquals(1, routes.getValue("POST /checkout/{id}/complete").errors)
        assertEquals(4, routes.getValue(Stats.ALL).count)
    }

    @Test
    fun `an interval holds only what came since the last`() {
        val stats = Stats()
        stats.record("GET /products", 10.milliseconds, 200)
        val _ = stats.takeInterval()
        stats.record("GET /products", 20.milliseconds, 0)

        val interval = stats.takeInterval().associateBy { it.route }

        assertEquals(1, interval.getValue("GET /products").count)
        assertEquals(1, interval.getValue("GET /products").errors)
        assertEquals(2, stats.run().first { it.route == "GET /products" }.count)
        assertEquals(emptyList(), stats.takeInterval())
    }

    @Test
    fun `each step of a ramp is counted apart`() {
        val stats = Stats()
        stats.record("GET /products", 10.milliseconds, 200)
        stats.nextStep()
        stats.record("GET /products", 20.milliseconds, 200)
        stats.record("GET /products", 30.milliseconds, 200)

        assertEquals(listOf(1, 2), stats.steps().map { step -> step.first { it.route == "GET /products" }.count })
    }
}
