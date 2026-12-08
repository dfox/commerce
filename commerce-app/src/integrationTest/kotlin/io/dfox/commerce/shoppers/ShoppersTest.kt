package io.dfox.commerce.shoppers

import io.dfox.commerce.http.TestRealm
import io.dfox.commerce.http.testSessionKey
import io.dfox.commerce.dependencies
import io.dfox.commerce.infrastructure.catalog.search.IndexedProductSearch
import kotlin.test.AfterTest
import io.dfox.commerce.infrastructure.TestServers
import io.dfox.commerce.Dependencies
import io.dfox.commerce.http.configureRouting
import io.dfox.commerce.http.configureSerialization
import io.dfox.commerce.seeded
import com.github.michaelbull.result.unwrap
import io.ktor.server.testing.TestApplication
import io.ktor.server.testing.testApplication
import kotlin.test.Test
import kotlinx.coroutines.runBlocking
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class ShoppersTest {

    private val servers = TestServers()

    @AfterTest
    fun closeServers() = servers.close()

    /**
     * Runs [settings]' shoppers against the seeded shop, in this process, and returns what they did.
     * It runs in [runBlocking] rather than [testApplication], whose runTest gives up after a minute of
     * its own, which a run on a busy CI runner can take.
     */
    private fun shop(settings: Settings, check: (RunSummary, List<String>) -> Unit) = runBlocking {
        val dependencies = servers.dependencies().seeded()
        val shop = TestApplication {
            application {
                configureSerialization()
                val _ = dependencies.messaging.launchIn(this)
                configureRouting(
                    cartService = dependencies.cartService,
                    checkoutService = dependencies.checkoutService,
                    adminService = dependencies.adminService,
                    returnService = dependencies.returnService,
                    deadLetterService = dependencies.deadLetterService,
                    entityHistoryService = dependencies.entityHistoryService,
                    recordService = dependencies.recordService,
                    photoService = dependencies.photoService,
                    showcaseService = dependencies.showcaseService,
                    productFamilyService = dependencies.productFamilyService,
                    eventFeed = dependencies.eventFeed,
                    sessionKey = testSessionKey,
                    keycloak = TestRealm.keycloak(),
                    shopUrl = "http://localhost"
                )
            }
        }
        try {
            shop.start()
            val lines = mutableListOf<String>()
            val client = shop.createClient { expectSuccess = false }
            val summary = Simulation(settings, client, adminToken = { TestRealm.token() }, out = { line -> synchronized(lines) { lines.add(line) } }, reportEvery = 1.seconds, adminEvery = 100.milliseconds)
                .run()
            check(summary.unwrap(), lines)
        }
        finally {
            shop.stop()
        }
    }

    private fun settings(rates: List<Double> = listOf(30.0), admin: Boolean = true) =
        Settings(
            target = "http://localhost",
            rates = rates,
            step = 2.seconds,
            pause = 0.0,
            seed = 42,
            admin = admin
        )

    @Test
    fun `shoppers buy from the shop and the sales count what they paid`() = shop(settings()) { summary, lines ->
        assertEquals(emptyMap(), summary.failures, lines.joinToString("\n"))
        assertTrue((summary.outcomes[Outcome.PAID] ?: 0) > 0, "Some shoppers paid")
        assertTrue(summary.routes.any { it.route == "POST /checkout/{id}/complete" && 402 in it.statuses }, "Some cards were declined")
        assertTrue(summary.settled)
        assertTrue(summary.adds, lines.joinToString("\n"))
    }

    @Test
    fun `the run stocks up so no shopper finds something sold out`() = shop(settings()) { summary, lines ->
        assertTrue(summary.stockedUp > 0, lines.joinToString("\n"))
        assertEquals(0, summary.outcomes[Outcome.CHECKOUT_REFUSED] ?: 0, lines.joinToString("\n"))
        assertTrue(summary.routes.none { it.route == "POST /cart/{id}/items" && 409 in it.statuses }, lines.joinToString("\n"))
    }

    @Test
    fun `the admin edits as shoppers buy`() = shop(settings()) { summary, lines ->
        assertTrue(summary.edited > 0, lines.joinToString("\n"))
        assertEquals(0, summary.adminFailures)
        assertTrue(lines.any { it.startsWith("Admin: ") })
    }

    @Test
    fun `a ramp reports each of its steps`() = shop(settings(rates = listOf(5.0, 20.0), admin = false)) { summary, lines ->
        assertEquals(listOf(5.0, 20.0), summary.steps.map { it.first })
        assertTrue(summary.adds, lines.joinToString("\n"))
    }
}
