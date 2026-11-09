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
import io.dfox.commerce.infrastructure.InMemoryOutbox
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals

class RevenueServiceTest {

    private val outbox = InMemoryOutbox<SalesIntegrationEvent>("sales")
    private val revenue = RevenueService(outbox)

    private fun sale(minorUnits: Long): SaleRecorded {
        val total = Money.usd(minorUnits).unwrap()
        return SaleRecorded(OrderId.random(), lines = listOf(SalesLine(ProductId.random(), 1, total)), total)
    }

    private fun refundOf(sale: SaleRecorded): RefundIssued =
        RefundIssued(sale.orderId, ReturnId.random(), lines = sale.lines, amount = sale.total)

    @Test
    fun testStartsAtZero() {
        assertEquals(Money.zero(Money.USD), revenue.total.value)
    }

    @Test
    fun testAddsEachSaleAndTakesOffEachRefund() = runBlocking {
        val sale = sale(1000)
        outbox.append(sale)
        outbox.append(sale(250))
        outbox.append(refundOf(sale))

        val _ = revenue.subscription.runOnce()

        assertEquals(Money.usd(250).unwrap(), revenue.total.value)
    }

    @Test
    fun testLagsUntilItsSubscriptionCatchesUp() = runBlocking {
        outbox.append(sale(1000))

        assertEquals(Money.zero(Money.USD), revenue.total.value)
        val _ = revenue.subscription.runOnce()
        assertEquals(Money.usd(1000).unwrap(), revenue.total.value)
    }

    @Test
    fun testCountsAnEventDeliveredTwiceOnce() = runBlocking {
        val sale = sale(1000)
        outbox.append(sale)
        outbox.append(sale)

        val _ = revenue.subscription.runOnce()

        assertEquals(Money.usd(1000).unwrap(), revenue.total.value)
    }
}
