package io.dfox.commerce

import io.dfox.commerce.domain.sales.shopper.ShopperId
import io.dfox.commerce.seed.Fixtures
import io.dfox.commerce.infrastructure.messaging.kafka.StreamsAggregates
import io.dfox.commerce.infrastructure.payments.fake.FakeProcessorRules
import kotlin.test.AfterTest
import io.dfox.commerce.infrastructure.messaging.topics
import io.dfox.commerce.infrastructure.catalog.search.IndexedProductSearch
import io.dfox.commerce.infrastructure.TestServers
import io.dfox.commerce.service.catalog.search.SortLanguage
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.Page
import io.dfox.commerce.domain.payments.PaymentMethod
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The topics are where everything is saved, so a second set of components over the same topics,
 * with Kafka Streams' stores and a search index that start empty, stands in for the application
 * starting again with only its topics kept
 */
class RestartTest {

    private val servers = TestServers()

    @AfterTest
    fun closeServers() = servers.close()

    private val topics = servers.topics()

    /**
     * The application over [topics], saving through aggregates on Kafka Streams that start with
     * stores of their own, as a node starting again does, and with a search index of its own that
     * starts empty
     */
    private suspend fun started(aggregates: StreamsAggregates? = null) =
        Dependencies(topics, servers.searchIndex(IndexedProductSearch.SORTS), servers.recordIndex(), servers.photoStore, aggregates ?: servers.startAggregates(), servers.salesReport)

    @Test
    fun `a search index lost while the nodes run is built again from the topics`() = runBlocking {
        val aggregates = servers.startAggregates()
        val _ = started(aggregates).seeded()
        // As after OpenSearch lost the index, with a node that's still running and won't seed again
        val index = servers.searchIndex(IndexedProductSearch.SORTS)
        val running = Dependencies(
            topics = topics,
            searchIndex = index,
            recordIndex = servers.recordIndex(),
            photoStore = servers.photoStore,
            aggregates = aggregates,
            salesReport = servers.salesReport,
            searchBuildInterval = 10.milliseconds
        )

        val job = running.searchBuild.launchIn(this)
        // The build marks the index before it refreshes it, so it's done once the products are found
        withTimeout(60.seconds) {
            while (running.adminService.findProducts(SortLanguage.ENGLISH).items.size < Fixtures.products.size) {
                delay(10)
            }
        }
        job.cancel()

        assertTrue(index.isBuilt())
    }

    @Test
    fun `starting again finds what was saved and seeds nothing twice`() = runBlocking {
        val firstAggregates = servers.startAggregates()
        val first = started(firstAggregates).seeded()
        val lamp = first.seededProductId("KIT-1001")
        val shopperId = ShopperId.random()
        val cartId = first.cartService.createCart(shopperId, signedIn = false).unwrap().cart.id
        val _ = first.cartService.addItem(shopperId, lamp, 2).unwrap()
        val checkout = first.checkoutService.start(shopperId).unwrap().checkout
        val _ = first.checkoutService.complete(shopperId, checkout.id, PaymentMethod(FakeProcessorRules.SUCCEEDS)).unwrap()
        first.messaging.runUntilSettled()
        firstAggregates.close()

        val again = started().seeded()

        val products = again.adminService.findProducts(SortLanguage.ENGLISH).items
        assertEquals(Fixtures.products.size, products.size)
        // Seeded once, less the two sold
        assertEquals(Fixtures.stockBySku.getValue("KIT-1001") - 2, products.single { it.product.id == lamp }.stock.onHand)
        assertEquals(checkout.id.value, again.orderRepository.findPage(after = null, Page.SIZE).items.single().id.value)
        assertEquals(null, assertNotNull(again.cartRepository.findCart(cartId)).checkoutId)
        // The sales are counted again from sales' log
        assertEquals(1, again.adminService.findSalesSummary().orders)
        // And it carries on where the first left off
        val _ = again.cartService.addItem(shopperId, lamp, 1).unwrap()
        assertEquals(1, again.cartRepository.findCart(cartId)?.findItemByProductId(lamp)?.quantity)
    }
}
