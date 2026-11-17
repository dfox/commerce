package io.dfox.commerce

import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.catalog.published.Sku
import io.dfox.commerce.infrastructure.TestServers
import io.dfox.commerce.infrastructure.messaging.Sweeper
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Seeding the shop across nodes, where the node that sweeps seeds, and another may take over */
class SeedTest {

    private val servers = TestServers()

    @AfterTest
    fun closeServers() = servers.close()

    /** Sweeps until it has been asked [times] times, as a node does until another takes the sweeping from it */
    private class SweepsFor(times: Int) : Sweeper {
        private val left = AtomicInteger(times)

        override fun sweepsHere(): Boolean = left.getAndDecrement() > 0
    }

    /** Sweeps once [sweeps] is set, as a node does when it takes the sweeping over */
    private class TakesOver : Sweeper {
        @Volatile
        var sweeps = false

        override fun sweepsHere(): Boolean = sweeps
    }

    @Test
    fun testANodeThatTakesOverTheSweepingFinishesASeedThatStoppedPartWay() = runBlocking {
        // Asked once as it starts, and then once before each product, so it seeds four
        val first = servers.dependencies(SweepsFor(times = 5))
        val sweeper = TakesOver()
        val second = servers.dependencies(sweeper)
        first.seedShop()
        second.seedShop()
        assertTrue(Fixtures.products.any { product -> findBySku(second, product.sku) == null })

        sweeper.sweeps = true
        second.seedShop()

        assertEveryProductSeededOnce(second)
    }

    @Test
    fun testTwoNodesSeedingAtOnceReceiveEachProductsStockOnce() = runBlocking(Dispatchers.Default) {
        val nodes = listOf(servers.dependencies(), servers.dependencies())

        nodes.map { node -> async { node.seedShop() } }.awaitAll()

        assertEveryProductSeededOnce(nodes.first())
    }

    private suspend fun findBySku(node: Dependencies, sku: String) = node.productRepository.findBySku(Sku.of(sku).unwrap())

    private suspend fun assertEveryProductSeededOnce(node: Dependencies) =
        Fixtures.products.forEach { product ->
            val id = assertNotNull(findBySku(node, product.sku), product.sku).id
            assertEquals(Fixtures.seed.stockBySku[product.sku], node.inventoryRepository.findItem(id)?.onHand, product.sku)
        }
}
