package io.dfox.commerce

import io.dfox.commerce.seed.Fixtures
import io.dfox.commerce.infrastructure.messaging.kafka.StreamsAggregates
import io.dfox.commerce.infrastructure.payments.fake.FakeProcessorRules
import kotlin.test.AfterTest
import io.dfox.commerce.infrastructure.messaging.topics
import io.dfox.commerce.infrastructure.catalog.search.IndexedProductSearch
import io.dfox.commerce.infrastructure.TestServers
import io.dfox.commerce.service.catalog.search.SortLanguage
import com.github.michaelbull.result.Result
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.inventory.InventoryError
import io.dfox.commerce.domain.inventory.InventoryRepository
import io.dfox.commerce.domain.inventory.StockChange
import io.dfox.commerce.domain.Page
import io.dfox.commerce.domain.payments.PaymentMethod
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull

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
        Dependencies(topics, servers.searchIndex(IndexedProductSearch.SORTS), servers.photoStore, aggregates ?: servers.startAggregates(), servers.salesReport)

    @Test
    fun testStartingAgainFindsWhatWasSavedAndSeedsNothingTwice() = runBlocking {
        val firstAggregates = servers.startAggregates()
        val first = started(firstAggregates).seeded()
        val lamp = first.seededProductId("KIT-1001")
        val cartId = first.cartService.createCart().unwrap().cart.id
        val _ = first.cartService.addItem(cartId, lamp, 2).unwrap()
        val checkout = first.checkoutService.start(cartId).unwrap().checkout
        val _ = first.checkoutService.complete(checkout.id, PaymentMethod(FakeProcessorRules.SUCCEEDS)).unwrap()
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
        val _ = again.cartService.addItem(cartId, lamp, 1).unwrap()
        assertEquals(1, again.cartRepository.findCart(cartId)?.findItemByProductId(lamp)?.quantity)
    }

    /** Simulates the server stopping as it receives the third product's stock */
    private class StoppingInventoryRepository(private val delegate: InventoryRepository) : InventoryRepository by delegate {
        private var received = 0

        override suspend fun change(productId: ProductId, change: StockChange): Result<Unit, InventoryError> {
            if (change is StockChange.ReceiveFirst && ++received == 3) {
                throw IllegalStateException("The server stopped")
            }
            return delegate.change(productId, change)
        }
    }

    @Test
    fun testStartingAgainFinishesASeedThatStoppedBeforeReceivingAProductsStock() = runBlocking {
        val firstAggregates = servers.startAggregates()
        val stopping = StoppingInventoryRepository(firstAggregates.inventoryRepository)
        val _ = assertFailsWith<IllegalStateException> {
            Dependencies(
                topics,
                searchIndex = servers.searchIndex(IndexedProductSearch.SORTS),
                photoStore = servers.photoStore,
                aggregates = firstAggregates,
                salesReport = servers.salesReport,
                inventoryRepository = stopping
            ).seeded()
        }
        firstAggregates.close()

        val again = started().seeded()

        val stock = again.adminService.findProducts(SortLanguage.ENGLISH).items.associate { it.product.sku.value to it.stock.onHand }
        assertEquals(Fixtures.stockBySku, stock.filterKeys { it in Fixtures.stockBySku })
    }
}
