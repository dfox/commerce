package io.dfox.commerce.service.reporting

import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.sales.published.OrderId
import io.dfox.commerce.domain.sales.published.RefundIssued
import io.dfox.commerce.domain.sales.published.ReturnId
import io.dfox.commerce.domain.sales.published.SaleRecorded
import io.dfox.commerce.domain.sales.published.SalesLine
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

class ProductSalesTest {

    private val lamp = ProductId.random()
    private val desk = ProductId.random()

    private fun line(productId: ProductId, quantity: Int, price: Long) =
        SalesLine(productId, quantity, lineTotal = Money.usd(price * quantity).unwrap())

    private fun sale(vararg lines: SalesLine): SaleRecorded =
        SaleRecorded(
            OrderId.random(),
            lines = lines.toList(),
            total = lines.map { it.lineTotal }.reduce(Money::plus)
        )

    @Test
    fun testAddsUpUnitsAndRevenueForEachProductAcrossSales() = runBlocking {
        val sales = ProductSales.replay(
            listOf(
                sale(line(lamp, 2, 1000), line(desk, 1, 25000)),
                sale(line(lamp, 1, 1200))
            ).asFlow()
        )

        assertEquals(ProductSalesLine(3, Money.usd(3200).unwrap()), sales.byProduct[lamp])
        assertEquals(ProductSalesLine(1, Money.usd(25000).unwrap()), sales.byProduct[desk])
        assertEquals(2, sales.orders)
        assertEquals(Money.usd(28200).unwrap(), sales.revenue)
    }

    @Test
    fun testOnlyHoldsWhatTheProductsAnEventChangesNeed() {
        val sale = sale(line(lamp, 2, 1000))
        val earlier = ProductSales.of(mapOf(lamp to ProductSalesLine(1, Money.usd(1000).unwrap())), orders = 5)

        val sales = earlier.apply(sale)

        assertEquals(setOf(lamp), ProductSales.productsChangedBy(sale))
        assertEquals(ProductSalesLine(3, Money.usd(3000).unwrap()), sales.byProduct[lamp])
        assertEquals(6, sales.orders)
    }

    @Test
    fun testReplayingGivesTheSameSalesAsApplyingEachEventAsItHappens() = runBlocking {
        val events = listOf(sale(line(lamp, 2, 1000)), sale(line(desk, 1, 500), line(lamp, 1, 1000)))

        assertEquals(events.fold(ProductSales.EMPTY) { sales, event -> sales.apply(event) }, ProductSales.replay(events.asFlow()))
    }

    @Test
    fun testSalesCountedApartAddUpToTheSameAsCountedTogether() {
        val events = listOf(sale(line(lamp, 2, 1000)), sale(line(desk, 1, 500), line(lamp, 1, 1000)), sale(line(desk, 3, 500)))
        val together = events.fold(ProductSales.EMPTY, ProductSales::apply)

        val apart = events.take(1).fold(ProductSales.EMPTY, ProductSales::apply) +
            events.drop(1).fold(ProductSales.EMPTY, ProductSales::apply)

        assertEquals(together, apart)
    }

    @Test
    fun testHasNothingWithNoEvents() = runBlocking {
        assertEquals(ProductSales.EMPTY, ProductSales.replay(emptyFlow()))
        assertEquals(emptyMap(), ProductSales.EMPTY.byProduct)
        assertEquals(Money.zero(Money.USD), ProductSales.EMPTY.revenue)
    }

    @Test
    fun testTakesOffWhatWasRefunded() = runBlocking {
        val sale = sale(line(lamp, 3, 1000))
        val refunded = line(lamp, 1, 1000)
        val refund = RefundIssued(sale.orderId, ReturnId.random(), lines = listOf(refunded), amount = refunded.lineTotal)

        val sales = ProductSales.replay(flowOf(sale, refund))

        assertEquals(ProductSalesLine(2, Money.usd(2000).unwrap()), sales.byProduct[lamp])
        assertEquals(Money.usd(2000).unwrap(), sales.revenue)
    }
}
