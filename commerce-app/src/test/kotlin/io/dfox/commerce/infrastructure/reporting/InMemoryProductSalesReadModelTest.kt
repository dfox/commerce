package io.dfox.commerce.infrastructure.reporting

import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.sales.published.OrderId
import io.dfox.commerce.domain.sales.published.SaleRecorded
import io.dfox.commerce.domain.sales.published.SalesIntegrationEvent
import io.dfox.commerce.domain.sales.published.SalesLine
import io.dfox.commerce.infrastructure.InMemoryOutbox
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals

class InMemoryProductSalesReadModelTest {

    private val productId = ProductId.random()
    private val outbox = InMemoryOutbox<SalesIntegrationEvent>("sales")
    private val readModel = InMemoryProductSalesReadModel(outbox)

    private fun sale(quantity: Int): SaleRecorded {
        val total = Money.usd(1000L * quantity).unwrap()
        return SaleRecorded(OrderId.random(), lines = listOf(SalesLine(productId, quantity, total)), total)
    }

    private suspend fun unitsSold() = readModel.findSales().byProduct[productId]?.unitsSold

    @Test
    fun testKeepsUpAsItsSubscriptionRuns() = runBlocking {
        outbox.append(sale(2))
        val _ = readModel.subscription.runOnce()
        assertEquals(2, unitsSold())

        outbox.append(sale(3))
        assertEquals(2, unitsSold())
        val _ = readModel.subscription.runOnce()
        assertEquals(5, unitsSold())
    }

    @Test
    fun testARebuildGivesTheSameSalesAsKeepingUp() = runBlocking {
        outbox.append(sale(1))
        outbox.append(sale(4))
        val _ = readModel.subscription.runOnce()
        val kept = readModel.findSales()

        assertEquals(kept, readModel.rebuild())
    }

    @Test
    fun testARebuildCatchesUpBeforeTheSubscriptionAndNothingIsCountedTwice() = runBlocking {
        outbox.append(sale(2))

        val _ = readModel.rebuild()
        assertEquals(2, unitsSold())

        // The subscription then reaches the same event, which is already counted
        val _ = readModel.subscription.runOnce()
        assertEquals(2, unitsSold())
        assertEquals(1, readModel.findSales().orders.size)
    }
}
