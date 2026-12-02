package io.dfox.commerce.domain.sales.checkout

import io.dfox.commerce.domain.sales.published.CheckoutId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

class CheckoutCursorTest {

    private val at = Instant.parse("2026-01-01T12:00:00Z")

    @Test
    fun `the checkout that expires soonest comes first, then the lowest id`() {
        val (low, high) = listOf(CheckoutId.random(), CheckoutId.random()).sortedBy { it.value }
        val later = CheckoutCursor(at + 1.minutes, low)
        val soonHigh = CheckoutCursor(at, high)
        val soonLow = CheckoutCursor(at, low)

        assertEquals(listOf(soonLow, soonHigh, later), listOf(later, soonHigh, soonLow).sorted())
    }
}
