package io.dfox.commerce.domain.inventory

import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.cart.CartId
import io.dfox.commerce.domain.product.ProductId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

class ReservationTest {

    @Test
    fun testProductIdsHasEachProductHeld() {
        val productA = ProductId.random()
        val productB = ProductId.random()
        val price = Money.usd(1000).unwrap()

        val reservation = Reservation(
            id = ReservationId.random(),
            cartId = CartId.random(),
            cartVersion = 1,
            lines = listOf(ReservationLine(productA, 2, price), ReservationLine(productB, 1, price)),
            expiresAt = Instant.parse("2026-01-01T12:10:00Z")
        )

        assertEquals(setOf(productA, productB), reservation.productIds)
    }
}
