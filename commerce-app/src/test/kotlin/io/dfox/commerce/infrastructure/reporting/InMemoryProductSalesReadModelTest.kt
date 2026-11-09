package io.dfox.commerce.infrastructure.reporting

import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.sales.cart.CartId
import io.dfox.commerce.domain.sales.order.Order
import io.dfox.commerce.domain.sales.order.OrderId
import io.dfox.commerce.domain.sales.order.OrderLine
import io.dfox.commerce.domain.sales.order.OrderPlaced
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.catalog.published.ProductTranslations
import io.dfox.commerce.domain.catalog.product.sku
import io.dfox.commerce.infrastructure.sales.order.InMemoryOrderRepository
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class InMemoryProductSalesReadModelTest {

    private val at = Instant.parse("2026-01-01T12:00:00Z")
    private val productId = ProductId.random()
    private val repository = InMemoryOrderRepository()
    private val readModel = InMemoryProductSalesReadModel(repository)

    private fun placed(quantity: Int): OrderPlaced =
        Order.place(
            id = OrderId.random(),
            cartId = CartId.random(),
            lines = listOf(
                OrderLine(
                    productId,
                    sku = sku("SKU"),
                    translations = ProductTranslations.default("Lamp", "A description").unwrap(),
                    quantity,
                    unitPrice = Money.usd(1000).unwrap()
                )
            ),
            captureId = "cap_test",
            placedAt = at
        )

    /** Waits for the read model to catch up, since it hears of orders after they're saved */
    private suspend fun awaitUnitsSold(units: Int) {
        withTimeout(10.seconds) {
            while (readModel.findSales().byProduct[productId]?.unitsSold != units) {
                delay(10)
            }
        }
    }

    @Test
    fun testStartsFromTheOrdersAlreadySavedAndKeepsUp() = runBlocking {
        repository.save(placed(2)).unwrap()

        val job = readModel.launchIn(this)
        awaitUnitsSold(2)
        repository.save(placed(3)).unwrap()
        awaitUnitsSold(5)
        job.cancel()
    }

    @Test
    fun testARebuildGivesTheSameSalesAsKeepingUp() = runBlocking {
        val job = readModel.launchIn(this)
        repository.save(placed(1)).unwrap()
        repository.save(placed(4)).unwrap()
        awaitUnitsSold(5)
        val kept = readModel.findSales()

        assertEquals(kept, readModel.rebuild())
        job.cancel()
    }

    @Test
    fun testAnOrderInBothTheRebuildAndTheLiveEventsIsCountedOnce() = runBlocking {
        val order = placed(2)
        repository.save(order).unwrap()
        val _ = readModel.rebuild()

        // As if the live event arrived after the rebuild had already read it
        val job = readModel.launchIn(this)
        awaitUnitsSold(2)
        assertEquals(1, readModel.findSales().orders.size)
        job.cancel()
    }
}
