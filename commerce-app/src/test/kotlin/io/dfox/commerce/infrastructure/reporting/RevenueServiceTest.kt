package io.dfox.commerce.infrastructure.reporting

import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.sales.published.OrderId
import io.dfox.commerce.domain.sales.published.RefundIssued
import io.dfox.commerce.domain.sales.published.ReturnId
import io.dfox.commerce.domain.sales.published.SaleRecorded
import io.dfox.commerce.domain.sales.published.SalesIntegrationEvent
import io.dfox.commerce.domain.sales.published.SalesLine
import io.dfox.commerce.infrastructure.messaging.InMemoryEventLog
import io.dfox.commerce.infrastructure.messaging.EventCodecs
import io.dfox.commerce.service.RecordingServiceLog
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals

class RevenueServiceTest {

    private val log = InMemoryEventLog("sales")
    private val revenue = RevenueService(log, RecordingServiceLog())

    private fun sale(minorUnits: Long): SaleRecorded {
        val total = Money.usd(minorUnits).unwrap()
        return SaleRecorded(OrderId.random(), lines = listOf(SalesLine(ProductId.random(), 1, total)), total)
    }

    private fun refundOf(sale: SaleRecorded): RefundIssued =
        RefundIssued(sale.orderId, ReturnId.random(), lines = sale.lines, amount = sale.total)

    /** As sales' relay would put [event] in its log */
    private suspend fun publish(event: SalesIntegrationEvent) = log.publish(event.key, EventCodecs.sales.encode(event))

    @Test
    fun testStartsAtZero() {
        assertEquals(Money.zero(Money.USD), revenue.total.value)
    }

    @Test
    fun testAddsEachSaleAndTakesOffEachRefund() = runBlocking {
        val sale = sale(1000)
        publish(sale)
        publish(sale(250))
        publish(refundOf(sale))

        val _ = revenue.subscription.runOnce()

        assertEquals(Money.usd(250).unwrap(), revenue.total.value)
    }

    @Test
    fun testLagsUntilItsSubscriptionCatchesUp() = runBlocking {
        publish(sale(1000))

        assertEquals(Money.zero(Money.USD), revenue.total.value)
        val _ = revenue.subscription.runOnce()
        assertEquals(Money.usd(1000).unwrap(), revenue.total.value)
    }

    @Test
    fun testCountsAnEventDeliveredTwiceOnce() = runBlocking {
        val sale = sale(1000)
        publish(sale)
        publish(sale)

        val _ = revenue.subscription.runOnce()

        assertEquals(Money.usd(1000).unwrap(), revenue.total.value)
    }
}
