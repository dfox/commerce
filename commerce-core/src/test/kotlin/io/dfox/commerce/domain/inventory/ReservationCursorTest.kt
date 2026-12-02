package io.dfox.commerce.domain.inventory

import io.dfox.commerce.domain.inventory.published.ReservationId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

class ReservationCursorTest {

    private val at = Instant.parse("2026-01-01T12:00:00Z")

    @Test
    fun `the reservation that expires soonest comes first, then the lowest id`() {
        val (low, high) = listOf(ReservationId.random(), ReservationId.random()).sortedBy { it.value }
        val later = ReservationCursor(at + 1.minutes, low)
        val soonHigh = ReservationCursor(at, high)
        val soonLow = ReservationCursor(at, low)

        assertEquals(listOf(soonLow, soonHigh, later), listOf(later, soonHigh, soonLow).sorted())
    }
}
