package io.dfox.commerce.domain

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Instant
import kotlin.uuid.Uuid

class OrderTest {

    private val id = Uuid.random()
    private val cartId = Uuid.random()
    private val at = Instant.parse("2026-01-01T12:00:00Z")

    private fun line(quantity: Int, price: Long) =
        OrderLine(Uuid.random(), "SKU", ProductTranslations.default("Lamp", ""), quantity, Money.usd(price))

    @Test
    fun testPlacingStartsAtSequenceZero() {
        assertEquals(0, Order.place(id, cartId, listOf(line(1, 100)), at).sequenceNumber)
    }

    @Test
    fun testAppliesWhatWasPlaced() {
        val lines = listOf(line(2, 1000), line(3, 250))

        val placed = Order.place(id, cartId, lines, at)
        val order = Order.applyPlaced(placed)

        assertEquals(id, order.id)
        assertEquals(cartId, order.cartId)
        assertEquals(at, order.placedAt)
        assertEquals(lines, order.lines)
        assertEquals(Money.usd(2000), order.lines[0].lineTotal)
        assertEquals(Money.usd(2750), order.total)
        assertEquals(Money.usd(2750), placed.total)
    }

    @Test
    fun testRejectsAnOrderWithNoLines() {
        assertFailsWith<IllegalArgumentException> {
            Order.applyPlaced(Order.place(id, cartId, emptyList(), at))
        }
    }

    @Test
    fun testRejectsALineWithAnInvalidQuantity() {
        assertFailsWith<IllegalArgumentException> { line(0, 100) }
    }
}
