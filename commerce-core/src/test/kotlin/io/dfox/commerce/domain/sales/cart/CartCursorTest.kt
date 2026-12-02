package io.dfox.commerce.domain.sales.cart

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

class CartCursorTest {

    private val at = Instant.parse("2026-01-01T12:00:00Z")

    @Test
    fun `the cart changed longest ago comes first, then the lowest id`() {
        val (low, high) = listOf(CartId.random(), CartId.random()).sortedBy { it.value }
        val later = CartCursor(at + 1.minutes, low)
        val soonHigh = CartCursor(at, high)
        val soonLow = CartCursor(at, low)

        assertEquals(listOf(soonLow, soonHigh, later), listOf(later, soonHigh, soonLow).sorted())
    }
}
