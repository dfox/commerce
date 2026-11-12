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
import io.dfox.commerce.infrastructure.messaging.TopicSpecs
import io.dfox.commerce.infrastructure.store.InMemoryStore
import io.dfox.commerce.infrastructure.store.StoreChanges
import io.dfox.commerce.service.reporting.ProductSalesLine
import io.dfox.commerce.service.RecordingServiceLog
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds

class StoredProductSalesReportTest {

    private val productId = ProductId.random()
    private val log = InMemoryEventLog(TopicSpecs.sales)
    private val store = InMemoryStore()
    private val report = StoredProductSalesReport(log, RecordingServiceLog(), store)

    private fun sale(quantity: Int): SaleRecorded {
        val total = Money.usd(1000L * quantity).unwrap()
        return SaleRecorded(OrderId.random(), lines = listOf(SalesLine(productId, quantity, total)), total)
    }

    private suspend fun unitsSold() = report.findSales().byProduct[productId]?.unitsSold

    private fun refundOf(sale: SaleRecorded): RefundIssued =
        RefundIssued(sale.orderId, ReturnId.random(), lines = sale.lines, amount = sale.total)

    private suspend fun revenue(): Money = withTimeout(5.seconds) { report.followRevenue().first() }

    /** As sales' repositories would save [event] to its log */
    private suspend fun publish(event: SalesIntegrationEvent) {
        log.publish(event)
    }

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
        assertEquals(1, report.findSales().orders)
    }

    @Test
    fun testAnEventDeliveredAgainIsCountedOnce() = runBlocking {
        val first = sale(2)
        publish(first)
        val _ = report.subscription.runOnce()

        // The same records in a log whose group starts from the beginning, as when a group's
        // place is behind what was counted after a restart
        val replayed = InMemoryEventLog(TopicSpecs.sales)
        val _ = replayed.publish(first)
        val again = StoredProductSalesReport(replayed, RecordingServiceLog(), store)
        val _ = replayed.publish(sale(1))
        val _ = again.subscription.runOnce()

        assertEquals(3, again.findSales().byProduct[productId]?.unitsSold)
        assertEquals(2, again.findSales().orders)
    }

    @Test
    fun testASalePublishedTwiceInARowIsCountedOnce() = runBlocking {
        val sale = sale(2)
        val refund = refundOf(sale)
        // As a translator publishes each again when it stops before acknowledging its event
        listOf(sale, sale, refund, refund).forEach { publish(it) }

        val _ = report.subscription.runOnce()

        assertEquals(0, unitsSold())
        assertEquals(1, report.findSales().orders)
        assertEquals(report.findSales(), report.rebuild())
    }

    @Test
    fun testARebuildForgetsProductsThatNoLongerSold() = runBlocking {
        // Sold before the store was last built, such as in a log that has since been reset
        val other = ProductId.random().toString()
        store.write(
            StoreChanges()
                .put(StoredProductSalesReport.LINES, other, ProductSalesLine(1, Money.usd(500).unwrap()))
                .index(StoredProductSalesReport.SOLD, other)
        )
        publish(sale(2))

        val sales = report.rebuild()

        assertEquals(setOf(productId), sales.byProduct.keys)
        assertEquals(setOf(productId), report.findSales().byProduct.keys)
    }

    @Test
    fun testRevenueStartsAtZero() = runBlocking {
        assertEquals(Money.zero(Money.USD), revenue())
    }

    @Test
    fun testRevenueAddsEachSaleAndTakesOffEachRefund() = runBlocking {
        val sale = sale(1)
        publish(sale)
        publish(sale(3))
        publish(refundOf(sale))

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
