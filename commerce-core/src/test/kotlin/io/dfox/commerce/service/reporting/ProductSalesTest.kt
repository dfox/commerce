package io.dfox.commerce.service.reporting

import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.inventory.published.ReservationId
import io.dfox.commerce.domain.sales.published.CheckoutId
import io.dfox.commerce.domain.sales.published.CheckoutPaid
import io.dfox.commerce.domain.sales.published.OrderId
import io.dfox.commerce.domain.sales.published.RefundIssued
import io.dfox.commerce.domain.sales.published.ReturnId
import io.dfox.commerce.domain.sales.published.SaleRecorded
import io.dfox.commerce.domain.sales.published.SalesLine
import io.dfox.commerce.domain.sales.published.SalesIntegrationEvent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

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

    private fun replay(vararg events: SalesIntegrationEvent): ProductSales = events.fold(ProductSales.EMPTY, ProductSales::apply)

    @Test
    fun `adds up units and revenue for each product across sales`() {
        val sales = replay(
            sale(line(lamp, 2, 1000), line(desk, 1, 25000)),
            sale(line(lamp, 1, 1200))
        )

        assertEquals(ProductSalesLine(3, Money.usd(3200).unwrap()), sales.byProduct[lamp])
        assertEquals(ProductSalesLine(1, Money.usd(25000).unwrap()), sales.byProduct[desk])
        assertEquals(2, sales.orders)
        assertEquals(Money.usd(28200).unwrap(), sales.revenue)
    }

    @Test
    fun `only holds what the products an event changes need`() {
        val sale = sale(line(lamp, 2, 1000))
        // The desk sold too, so the revenue is more than the lamp's
        val earlier = ProductSales.of(
            mapOf(lamp to ProductSalesLine(1, Money.usd(1000).unwrap())),
            orders = 5,
            revenue = Money.usd(9000).unwrap()
        )

        val sales = earlier.apply(sale)

        assertEquals(setOf(lamp), ProductSales.productsChangedBy(sale))
        assertEquals(mapOf(lamp to ProductSalesLine(3, Money.usd(3000).unwrap())), sales.byProduct)
        assertEquals(6, sales.orders)
        assertEquals(Money.usd(11000).unwrap(), sales.revenue)
    }

    @Test
    fun `has nothing with no events`() {
        assertEquals(emptyMap(), ProductSales.EMPTY.byProduct)
        assertEquals(Money.zero(Money.USD), ProductSales.EMPTY.revenue)
    }

    @Test
    fun `takes off what was refunded`() {
        val sale = sale(line(lamp, 3, 1000))
        val refunded = line(lamp, 1, 1000)
        val refund = RefundIssued(sale.orderId, ReturnId.random(), lines = listOf(refunded), amount = refunded.lineTotal)

        val sales = replay(sale, refund)

        assertEquals(ProductSalesLine(2, Money.usd(2000).unwrap()), sales.byProduct[lamp])
        assertEquals(Money.usd(2000).unwrap(), sales.revenue)
    }

    @Test
    fun `a refund changes the products it gives back`() {
        val refunded = line(lamp, 1, 1000)
        val refund = RefundIssued(OrderId.random(), ReturnId.random(), lines = listOf(refunded), amount = refunded.lineTotal)

        assertEquals(setOf(lamp), ProductSales.productsChangedBy(refund))
    }

    @Test
    fun `events that move no money change nothing`() {
        val sales = replay(sale(line(lamp, 2, 1000)))
        val paid = CheckoutPaid(CheckoutId.random(), ReservationId.random())

        assertEquals(emptySet(), ProductSales.productsChangedBy(paid))
        assertEquals(sales, sales.apply(paid))
    }

    @Test
    fun `a refund of a product that never sold is a bug`() {
        val refunded = line(lamp, 1, 1000)
        val refund = RefundIssued(OrderId.random(), ReturnId.random(), lines = listOf(refunded), amount = refunded.lineTotal)

        val error = assertFailsWith<IllegalStateException> { ProductSales.EMPTY.apply(refund) }

        assertEquals("$lamp was refunded before it sold", error.message)
    }

    @Test
    fun `sales a store kept with a negative number of orders are a bug`() {
        assertFailsWith<IllegalArgumentException> { ProductSales.of(emptyMap(), orders = -1, revenue = Money.zero(Money.USD)) }
    }
}
