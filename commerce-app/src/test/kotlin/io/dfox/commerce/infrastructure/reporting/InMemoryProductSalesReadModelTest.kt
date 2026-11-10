package io.dfox.commerce.infrastructure.reporting

import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.sales.published.OrderId
import io.dfox.commerce.domain.sales.published.SaleRecorded
import io.dfox.commerce.domain.sales.published.SalesIntegrationEvent
import io.dfox.commerce.domain.sales.published.SalesLine
import io.dfox.commerce.infrastructure.messaging.InMemoryEventLog
import io.dfox.commerce.infrastructure.messaging.EventCodecs
import io.dfox.commerce.service.RecordingServiceLog
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals

class InMemoryProductSalesReadModelTest {

    private val productId = ProductId.random()
    private val log = InMemoryEventLog("sales")
    private val readModel = InMemoryProductSalesReadModel(log, RecordingServiceLog())

    private fun sale(quantity: Int): SaleRecorded {
        val total = Money.usd(1000L * quantity).unwrap()
        return SaleRecorded(OrderId.random(), lines = listOf(SalesLine(productId, quantity, total)), total)
    }

    private suspend fun unitsSold() = readModel.findSales().byProduct[productId]?.unitsSold

    /** As sales' relay would put [event] in its log */
    private suspend fun publish(event: SalesIntegrationEvent) = log.publish(event.key, EventCodecs.sales.encode(event))

    @Test
    fun testKeepsUpAsItsSubscriptionRuns() = runBlocking {
        publish(sale(2))
        val _ = readModel.subscription.runOnce()
        assertEquals(2, unitsSold())

        publish(sale(3))
        assertEquals(2, unitsSold())
        val _ = readModel.subscription.runOnce()
        assertEquals(5, unitsSold())
    }

    @Test
    fun testARebuildGivesTheSameSalesAsKeepingUp() = runBlocking {
        publish(sale(1))
        publish(sale(4))
        val _ = readModel.subscription.runOnce()
        val kept = readModel.findSales()

        assertEquals(kept, readModel.rebuild())
    }

    @Test
    fun testARebuildCatchesUpBeforeTheSubscriptionAndNothingIsCountedTwice() = runBlocking {
        publish(sale(2))

        val _ = readModel.rebuild()
        assertEquals(2, unitsSold())

        // The subscription then reaches the same event, which is already counted
        val _ = readModel.subscription.runOnce()
        assertEquals(2, unitsSold())
        assertEquals(1, readModel.findSales().orders.size)
    }
}
