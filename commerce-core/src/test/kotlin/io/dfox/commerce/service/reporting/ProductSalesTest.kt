package io.dfox.commerce.service.reporting

import io.dfox.commerce.domain.sales.order.ReturnRefunded
import io.dfox.commerce.domain.sales.order.ReturnLine
import io.dfox.commerce.domain.sales.order.ReturnId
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
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.time.Instant

class ProductSalesTest {

    private val at = Instant.parse("2026-01-01T12:00:00Z")
    private val lamp = ProductId.random()
    private val desk = ProductId.random()

    private fun line(productId: ProductId, quantity: Int, price: Long) =
        OrderLine(
            productId,
            sku = sku("SKU"),
            translations = ProductTranslations.default("Lamp", "A description").unwrap(),
            quantity,
            unitPrice = Money.usd(price).unwrap()
        )

    private fun placed(vararg lines: OrderLine): OrderPlaced =
        Order.place(
            id = OrderId.random(),
            cartId = CartId.random(),
            lines = lines.toList(),
            captureId = "cap_test",
            placedAt = at
        )

    @Test
    fun testAddsUpUnitsAndRevenueForEachProductAcrossOrders() {
        val sales = ProductSales.replay(
            listOf(
                placed(line(lamp, 2, 1000), line(desk, 1, 25000)),
                placed(line(lamp, 1, 1200))
            )
        )

        assertEquals(ProductSalesLine(3, Money.usd(3200).unwrap()), sales.byProduct[lamp])
        assertEquals(ProductSalesLine(1, Money.usd(25000).unwrap()), sales.byProduct[desk])
        assertEquals(2, sales.orders.size)
    }

    @Test
    fun testCountsAnOrderSeenTwiceOnlyOnce() {
        val order = placed(line(lamp, 2, 1000))
        val once = ProductSales.EMPTY.apply(order)

        assertSame(once, once.apply(order))
    }

    @Test
    fun testReplayingGivesTheSameSalesAsApplyingEachEventAsItHappens() {
        val events = listOf(placed(line(lamp, 2, 1000)), placed(line(desk, 1, 500), line(lamp, 1, 1000)))

        assertEquals(events.fold(ProductSales.EMPTY) { sales, event -> sales.apply(event) }, ProductSales.replay(events))
    }

    @Test
    fun testHasNothingWithNoEvents() {
        assertEquals(ProductSales.EMPTY, ProductSales.replay(emptyList()))
        assertEquals(emptyMap(), ProductSales.EMPTY.byProduct)
    }

    private fun refunded(order: OrderPlaced, returnId: ReturnId, quantity: Int) =
        ReturnRefunded(
            orderId = order.orderId,
            sequenceNumber = 3,
            createdAt = at,
            returnId,
            refundId = "re_1",
            lines = listOf(ReturnLine(lamp, quantity, unitPrice = Money.usd(1000).unwrap()))
        )

    @Test
    fun testTakesOffWhatWasRefundedOnce() {
        val order = placed(line(lamp, 3, 1000))
        val refund = refunded(order, ReturnId.random(), 1)

        val sales = ProductSales.replay(listOf(order, refund, refund))

        assertEquals(ProductSalesLine(2, Money.usd(2000).unwrap()), sales.byProduct[lamp])
    }
}
