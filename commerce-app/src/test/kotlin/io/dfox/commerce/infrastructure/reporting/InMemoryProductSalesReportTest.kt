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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds

class InMemoryProductSalesReportTest {

    private val productId = ProductId.random()
    private val log = InMemoryEventLog("sales")
    private val report = InMemoryProductSalesReport(log, RecordingServiceLog())

    private fun sale(quantity: Int): SaleRecorded {
        val total = Money.usd(1000L * quantity).unwrap()
        return SaleRecorded(OrderId.random(), lines = listOf(SalesLine(productId, quantity, total)), total)
    }

    private suspend fun unitsSold() = report.findSales().byProduct[productId]?.unitsSold

    private fun refundOf(sale: SaleRecorded): RefundIssued =
        RefundIssued(sale.orderId, ReturnId.random(), lines = sale.lines, amount = sale.total)

    private suspend fun revenue(): Money = withTimeout(5.seconds) { report.followRevenue().first() }

    /** As sales' relay would put [event] in its log */
    private suspend fun publish(event: SalesIntegrationEvent) = log.publish(event.key, EventCodecs.sales.encode(event))

    @Test
    fun testKeepsUpAsItsSubscriptionRuns() = runBlocking {
        publish(sale(2))
        val _ = report.subscription.runOnce()
        assertEquals(2, unitsSold())

        publish(sale(3))
        assertEquals(2, unitsSold())
        val _ = report.subscription.runOnce()
        assertEquals(5, unitsSold())
    }

    @Test
    fun testARebuildGivesTheSameSalesAsKeepingUp() = runBlocking {
        publish(sale(1))
        publish(sale(4))
        val _ = report.subscription.runOnce()
        val kept = report.findSales()

        assertEquals(kept, report.rebuild())
    }

    @Test
    fun testARebuildCatchesUpBeforeTheSubscriptionAndNothingIsCountedTwice() = runBlocking {
        publish(sale(2))

        val _ = report.rebuild()
        assertEquals(2, unitsSold())

        // The subscription then reaches the same event, which is already counted
        val _ = report.subscription.runOnce()
        assertEquals(2, unitsSold())
        assertEquals(1, report.findSales().orders.size)
    }

    @Test
    fun testRevenueStartsAtZero() = runBlocking {
        assertEquals(Money.zero(Money.USD), revenue())
    }

    @Test
    fun testRevenueAddsEachSaleAndTakesOffEachRefundOnce() = runBlocking {
        val sale = sale(1)
        publish(sale)
        publish(sale(3))
        publish(refundOf(sale))
        publish(sale)

        val _ = report.subscription.runOnce()

        assertEquals(Money.usd(3000).unwrap(), revenue())
    }

    @Test
    fun testARebuildBringsTheRevenueUpToDateToo() = runBlocking {
        publish(sale(2))
        val _ = report.subscription.runOnce()
        assertEquals(Money.usd(2000).unwrap(), revenue())

        publish(sale(1))
        val _ = report.rebuild()

        assertEquals(Money.usd(3000).unwrap(), revenue())
    }
}
