package io.dfox.commerce.infrastructure.reporting

import io.dfox.commerce.infrastructure.messaging.runWhenReady
import io.dfox.commerce.infrastructure.messaging.runUntilSettled
import kotlin.test.AfterTest
import io.dfox.commerce.infrastructure.TestServers
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.sales.published.OrderId
import io.dfox.commerce.domain.sales.published.RefundIssued
import io.dfox.commerce.domain.sales.published.ReturnId
import io.dfox.commerce.domain.sales.published.SaleRecorded
import io.dfox.commerce.domain.sales.published.SalesIntegrationEvent
import io.dfox.commerce.domain.sales.published.SalesLine
import io.dfox.commerce.infrastructure.messaging.EventLog
import io.dfox.commerce.infrastructure.messaging.IndexMembers
import io.dfox.commerce.infrastructure.messaging.LogPosition
import io.dfox.commerce.infrastructure.messaging.LogRecord
import io.dfox.commerce.infrastructure.messaging.Ownership
import io.dfox.commerce.infrastructure.messaging.StoreClaims
import io.dfox.commerce.infrastructure.messaging.TopicSpecs
import io.dfox.commerce.infrastructure.store.StoreChanges
import io.dfox.commerce.service.reporting.ProductSalesCursor
import io.dfox.commerce.service.reporting.ProductSalesLine
import io.dfox.commerce.service.RecordingServiceLog
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.seconds

class StoredProductSalesReportTest {

    private val servers = TestServers()

    @AfterTest
    fun closeServers() = servers.close()

    private val productId = ProductId.random()
    private val log = PausingLog(servers.log(TopicSpecs.sales))
    private val store = servers.store
    private val report = StoredProductSalesReport(log, RecordingServiceLog(), store)

    private fun sale(quantity: Int, productId: ProductId = this.productId): SaleRecorded {
        val total = Money.usd(1000L * quantity).unwrap()
        return SaleRecorded(OrderId.random(), lines = listOf(SalesLine(productId, quantity, total)), total)
    }

    private suspend fun unitsSold(productId: ProductId = this.productId) =
        report.findPage(after = null, size = 50).items.singleOrNull { it.productId == productId }?.unitsSold

    private suspend fun orders() = report.findSummary().orders

    private fun refundOf(sale: SaleRecorded): RefundIssued =
        RefundIssued(sale.orderId, ReturnId.random(), lines = sale.lines, amount = sale.total)

    private suspend fun revenue(): Money = withTimeout(5.seconds) { report.followRevenue().first() }

    /** As sales' repositories would save [event] to its log */
    private suspend fun publish(event: SalesIntegrationEvent) {
        log.publish(event)
    }

    /** A log that runs [whileReading] once, part way through the next read of every record, as a rebuild does */
    private class PausingLog(private val delegate: EventLog<SalesIntegrationEvent>) : EventLog<SalesIntegrationEvent> by delegate {
        var whileReading: (suspend () -> Unit)? = null

        override fun readAll(after: Collection<LogPosition>, streams: (String) -> Boolean): Flow<LogRecord<SalesIntegrationEvent>> =
            delegate.readAll(after, streams).onEach {
                val run = whileReading
                whileReading = null
                run?.invoke()
            }
    }

    /** A node that owns only [stream], which it claimed with [epoch] */
    private class OwnsOnly(private val stream: String, private val epoch: Long) : Ownership {
        override fun owned(): Map<String, Long> = mapOf(stream to epoch)

        override suspend fun holds(stream: String, epoch: Long): Boolean = true
    }

    @Test
    fun testKeepsUpAsItsSubscriptionRuns() = runBlocking {
        publish(sale(2))
        report.subscription.runUntilSettled()
        assertEquals(2, unitsSold())

        publish(sale(3))
        assertEquals(2, unitsSold())
        report.subscription.runUntilSettled()
        assertEquals(5, unitsSold())
    }

    @Test
    fun testListsTheBestSellerFirstAPageAtATime() = runBlocking {
        val desk = ProductId.random()
        val chair = ProductId.random()
        listOf(sale(1, productId), sale(3, desk), sale(2, chair), sale(1, chair)).forEach { publish(it) }
        report.subscription.runUntilSettled()

        val first = report.findPage(after = null, size = 2)
        val second = report.findPage(first.next, size = 2)

        // The chair sold 3 as well, so the ID puts them in a fixed order
        assertEquals(setOf(desk, chair), first.items.map { it.productId }.toSet())
        assertEquals(listOf(3, 3), first.items.map { it.unitsSold })
        assertEquals(listOf(productId), second.items.map { it.productId })
        assertNull(second.next)
    }

    @Test
    fun testAProductMovesDownTheListWhenItsSaleIsRefunded() = runBlocking {
        val desk = ProductId.random()
        val sale = sale(3)
        listOf(sale, sale(2, desk), refundOf(sale)).forEach { publish(it) }
        report.subscription.runUntilSettled()

        val page = report.findPage(after = null, size = 50)

        assertEquals(listOf(desk, productId), page.items.map { it.productId })
        assertEquals(listOf(2, 0), page.items.map { it.unitsSold })
        val _ = report.rebuild()
        assertEquals(page, report.findPage(after = null, size = 50))
    }

    @Test
    fun testAPageStartsAfterTheCursorItWasGiven() = runBlocking {
        val desk = ProductId.random()
        listOf(sale(1), sale(3, desk)).forEach { publish(it) }
        report.subscription.runUntilSettled()

        val page = report.findPage(ProductSalesCursor(3, desk), size = 50)

        assertEquals(listOf(productId), page.items.map { it.productId })
    }

    @Test
    fun testARebuildGivesTheSameSalesAsKeepingUp() = runBlocking {
        publish(sale(1))
        publish(sale(4, ProductId.random()))
        report.subscription.runUntilSettled()
        val page = report.findPage(after = null, size = 50)
        val summary = report.findSummary()

        assertEquals(summary, report.rebuild())
        assertEquals(page, report.findPage(after = null, size = 50))
    }

    @Test
    fun testARebuildCatchesUpBeforeTheSubscriptionAndNothingIsCountedTwice() = runBlocking {
        publish(sale(2))

        val _ = report.rebuild()
        assertEquals(2, unitsSold())

        // The subscription then reaches the same event, which is already counted
        report.subscription.runUntilSettled()
        assertEquals(2, unitsSold())
        assertEquals(1, orders())
    }

    @Test
    fun testCountingCarriesOnWhileARebuildReadsTheLog() = runBlocking {
        publish(sale(2))
        report.subscription.runUntilSettled()
        log.whileReading = {
            publish(sale(3))
            // The rebuild doesn't hold the lock while it reads, so this would hang if it did
            val _ = withTimeout(5.seconds) { report.subscription.runWhenReady() }
            assertEquals(5, unitsSold())
        }

        val summary = report.rebuild()

        // The rebuild read the sale counted meanwhile before it switched
        assertEquals(2, summary.orders)
        assertEquals(5, unitsSold())
    }

    @Test
    fun testAnEventDeliveredAgainIsCountedOnce() = runBlocking {
        val first = sale(2)
        publish(first)
        report.subscription.runUntilSettled()

        // The same records in a log whose group starts from the beginning, as when a group's
        // place is behind what was counted after a restart
        val replayed = servers.log(TopicSpecs.sales)
        val _ = replayed.publish(first)
        val again = StoredProductSalesReport(replayed, RecordingServiceLog(), store)
        val _ = replayed.publish(sale(1))
        again.subscription.runUntilSettled()

        assertEquals(3, again.findPage(after = null, size = 50).items.single().unitsSold)
        assertEquals(2, again.findSummary().orders)
    }

    @Test
    fun testASalePublishedTwiceInARowIsCountedOnce() = runBlocking {
        val sale = sale(2)
        val refund = refundOf(sale)
        // As a translator publishes each again when it stops before acknowledging its event
        listOf(sale, sale, refund, refund).forEach { publish(it) }

        report.subscription.runUntilSettled()

        assertEquals(0, unitsSold())
        assertEquals(1, orders())
        assertEquals(report.findSummary(), report.rebuild())
    }

    @Test
    fun testARebuildForgetsProductsThatNoLongerSold() = runBlocking {
        // Sold before the store was last built, such as in a log that has since been reset
        val other = ProductId.random()
        store.write(
            StoreChanges()
                .put(StoredProductSalesReport.LINES, "0/$other", ProductSalesLine(1, Money.usd(500).unwrap()))
                .index(StoredProductSalesReport.bestSellers(0), member(other))
        )
        publish(sale(2))

        val _ = report.rebuild()

        assertEquals(listOf(productId), report.findPage(after = null, size = 50).items.map { it.productId })
        assertNull(store.find(StoredProductSalesReport.LINES, "0/$other"))
        assertEquals(emptyList(), store.findMembers(StoredProductSalesReport.bestSellers(0), after = null, limit = 50))
    }

    @Test
    fun testARebuildFirstClearsAwayOneThatStoppedPartWay() = runBlocking {
        // A rebuild began generation 1, and stopped before switching to it
        val other = ProductId.random()
        store.write(
            StoreChanges()
                .put(StoredProductSalesReport.GENERATIONS, StoredProductSalesReport.LATEST, 1)
                .put(StoredProductSalesReport.LINES, "1/$other", ProductSalesLine(1, Money.usd(500).unwrap()))
                .index(StoredProductSalesReport.bestSellers(1), member(other))
        )
        publish(sale(2))

        val _ = report.rebuild()

        assertEquals(2, store.find(StoredProductSalesReport.GENERATIONS, StoredProductSalesReport.CURRENT))
        assertEquals(listOf(productId), report.findPage(after = null, size = 50).items.map { it.productId })
        assertNull(store.find(StoredProductSalesReport.LINES, "1/$other"))
    }

    @Test
    fun testARebuildDeletesTheSalesItReplacedABatchAtATime() = runBlocking {
        val report = StoredProductSalesReport(log, RecordingServiceLog(), store, batchSize = 2)
        repeat(5) { publish(sale(1, ProductId.random())) }
        report.subscription.runUntilSettled()

        val _ = report.rebuild()

        assertEquals(5, report.findPage(after = null, size = 50).items.size)
        assertEquals(emptyList(), store.findMembers(StoredProductSalesReport.bestSellers(0), after = null, limit = 50))
    }

    @Test
    fun testANodeThatOwnsOnlyAnotherStreamCountsNothing() = runBlocking {
        val report = StoredProductSalesReport(log, RecordingServiceLog(), store, ownership = OwnsOnly("p1", epoch = 1))
        publish(sale(2))

        assertEquals(0, report.subscription.runOnce().handled)
        assertEquals(0, report.findSummary().orders)
    }

    @Test
    fun testANodeWhoseClaimOnTheCounterIsOutOfDateCannotWriteTheSales() = runBlocking {
        // Another node has claimed p0 since this one did, with epoch 1
        val _ = store.claim(StoreClaims.LOG, "p0")
        val _ = store.claim(StoreClaims.LOG, "p0")
        val report = StoredProductSalesReport(log, RecordingServiceLog(), store, ownership = OwnsOnly("p0", epoch = 1))
        publish(sale(2))

        val _ = assertFailsWith<IllegalStateException> { report.rebuild() }
        assertEquals(0, report.findSummary().orders)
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

        report.subscription.runUntilSettled()

        assertEquals(Money.usd(3000).unwrap(), revenue())
        assertEquals(Money.usd(3000).unwrap(), report.findSummary().revenue)
    }

    @Test
    fun testARebuildBringsTheRevenueUpToDateToo() = runBlocking {
        publish(sale(2))
        report.subscription.runUntilSettled()
        assertEquals(Money.usd(2000).unwrap(), revenue())

        publish(sale(1))
        val _ = report.rebuild()

        assertEquals(Money.usd(3000).unwrap(), revenue())
    }

    // As a product that sold 1 is indexed
    private fun member(productId: ProductId) = IndexMembers.largestFirst(1, productId.value)
}
