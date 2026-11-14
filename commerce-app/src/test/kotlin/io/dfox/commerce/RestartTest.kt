package io.dfox.commerce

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
import io.dfox.commerce.infrastructure.inventory.EventSourcedInventoryRepository
import io.dfox.commerce.infrastructure.payments.FakePaymentProcessor
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull

/**
 * The topics are where everything is saved, so a second set of components over the same topics,
 * with a store and a search index that start empty, stands in for the application starting again
 * with only its topics kept
 */
class RestartTest {

    private val servers = TestServers()

    @AfterTest
    fun closeServers() = servers.close()

    private val topics = servers.topics()

    /** The application over [topics], with a store and a search index of its own that start empty */
    private fun started() = Dependencies(topics, servers.newStore(), servers.searchIndex(IndexedProductSearch.SORTS))

    @Test
    fun testStartingAgainFindsWhatWasSavedAndSeedsNothingTwice() = runBlocking {
        val first = started().seeded()
        val lamp = first.seededProductId("KIT-1001")
        val cartId = first.cartService.createCart().unwrap().cart.id
        val _ = first.cartService.addItem(cartId, lamp, 2).unwrap()
        val checkout = first.checkoutService.start(cartId).unwrap().checkout
        val _ = first.checkoutService.complete(checkout.id, PaymentMethod(FakePaymentProcessor.SUCCEEDS)).unwrap()
        first.messaging.runUntilSettled()

        val again = started().seeded()

        val products = again.adminService.findProducts(SortLanguage.ENGLISH).items
        assertEquals(Fixtures.products.size, products.size)
        // Seeded once, less the two sold
        assertEquals(Fixtures.stockBySku.getValue("KIT-1001") - 2, products.single { it.product.id == lamp }.stock.onHand)
        assertEquals(checkout.id.value, again.orderRepository.findPage(after = null, Page.SIZE).items.single().id.value)
        assertEquals(null, assertNotNull(again.cartRepository.findCart(cartId)).checkoutId)
        // The sales are kept in the store, which starts empty, so they're built again
        assertEquals(1, again.adminService.findSalesSummary().orders)
        // And it carries on where the first left off
        val _ = again.cartService.addItem(cartId, lamp, 1).unwrap()
        assertEquals(1, again.cartRepository.findCart(cartId)?.findItemByProductId(lamp)?.quantity)
    }

    /** Simulates the server stopping as it receives the third product's stock */
    private class StoppingInventoryRepository(private val delegate: InventoryRepository) : InventoryRepository by delegate {
        private var received = 0

        override suspend fun change(productId: ProductId, change: StockChange): Result<Unit, InventoryError> {
            if (change is StockChange.Receive && ++received == 3) {
                throw IllegalStateException("The server stopped")
            }
            return delegate.change(productId, change)
        }
    }

    @Test
    fun testStartingAgainFinishesASeedThatStoppedBeforeReceivingAProductsStock() = runBlocking {
        val store = servers.newStore()
        val stopping = StoppingInventoryRepository(EventSourcedInventoryRepository(topics.aggregateLogOf(topics.stock), store))
        val _ = assertFailsWith<IllegalStateException> {
            Dependencies(
                topics,
                store,
                searchIndex = servers.searchIndex(IndexedProductSearch.SORTS),
                inventoryRepository = stopping
            ).seeded()
        }

        val again = started().seeded()

        val stock = again.adminService.findProducts(SortLanguage.ENGLISH).items.associate { it.product.sku.value to it.stock.onHand }
        assertEquals(Fixtures.stockBySku, stock.filterKeys { it in Fixtures.stockBySku })
    }
}
