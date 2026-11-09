package io.dfox.commerce.domain.inventory

import io.dfox.commerce.domain.inventory.published.ReservationId
import io.dfox.commerce.domain.catalog.published.ProductId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

class ReservationTest {

    @Test
    fun testProductIdsHasEachProductHeld() {
        val productA = ProductId.random()
        val productB = ProductId.random()

        val reservation = Reservation(
            id = ReservationId.random(),
            holder = "cart-1",
            lines = listOf(ReservationLine(productA, 2), ReservationLine(productB, 1)),
            expiresAt = Instant.parse("2026-01-01T12:10:00Z")
        )

        assertEquals(setOf(productA, productB), reservation.productIds)
    }
}
