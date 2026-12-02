package io.dfox.commerce.domain.sales.order

import io.dfox.commerce.domain.sales.published.OrderId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

class OrderCursorTest {

    private val at = Instant.parse("2026-01-01T12:00:00Z")

    @Test
    fun `the newest order comes first, then the highest id`() {
        val (low, high) = listOf(OrderId.random(), OrderId.random()).sortedBy { it.value }
        val earlier = OrderCursor(at - 1.minutes, high)
        val newHigh = OrderCursor(at, high)
        val newLow = OrderCursor(at, low)

        assertEquals(listOf(newHigh, newLow, earlier), listOf(earlier, newLow, newHigh).sorted())
    }
}
