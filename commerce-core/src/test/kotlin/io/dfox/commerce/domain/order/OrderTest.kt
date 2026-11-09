package io.dfox.commerce.domain.order

import io.dfox.commerce.domain.product.sku
import io.dfox.commerce.domain.cart.CartId
import io.dfox.commerce.domain.product.ProductId
import com.github.michaelbull.result.unwrap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Instant
import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.product.ProductTranslations

class OrderTest {

    private val id = OrderId.random()
    private val cartId = CartId.random()
    private val at = Instant.parse("2026-01-01T12:00:00Z")

    private fun line(quantity: Int, price: Long) =
        OrderLine(
            productId = ProductId.random(),
            sku = sku("SKU"),
            translations = ProductTranslations.default("Lamp", "A description").unwrap(),
            quantity,
            unitPrice = Money.usd(price).unwrap()
        )

    @Test
    fun testPlacingStartsAtSequenceZero() {
        assertEquals(
            0,
            Order.place(
                id,
                cartId,
                lines = listOf(line(1, 100)),
                placedAt = at
            ).sequenceNumber
        )
    }

    @Test
    fun testAppliesWhatWasPlaced() {
        val lines = listOf(line(2, 1000), line(3, 250))

        val placed = Order.place(
            id,
            cartId,
            lines,
            placedAt = at
        )
        val order = Order.applyPlaced(placed)

        assertEquals(id, order.id)
        assertEquals(cartId, order.cartId)
        assertEquals(at, order.placedAt)
        assertEquals(lines, order.lines)
        assertEquals(Money.usd(2000).unwrap(), order.lines[0].lineTotal)
        assertEquals(Money.usd(2750).unwrap(), order.total)
        assertEquals(Money.usd(2750).unwrap(), placed.total)
    }

    @Test
    fun testRejectsAnOrderWithNoLines() {
        assertFailsWith<IllegalArgumentException> {
            Order.applyPlaced(
                Order.place(
                    id,
                    cartId,
                    lines = emptyList(),
                    placedAt = at
                )
            )
        }
    }

    @Test
    fun testRejectsALineWithAnInvalidQuantity() {
        assertFailsWith<IllegalArgumentException> { line(0, 100) }
    }
}
