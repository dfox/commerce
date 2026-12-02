package io.dfox.commerce.domain.sales.checkout

import io.dfox.commerce.domain.sales.published.CheckoutPaid
import io.dfox.commerce.domain.sales.published.CheckoutId
import com.github.michaelbull.result.getError
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.sales.cart.CartId
import io.dfox.commerce.domain.inventory.published.ReservationId
import io.dfox.commerce.domain.catalog.published.ProductId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

class CheckoutTest {

    private val id = CheckoutId.random()
    private val at = Instant.parse("2026-01-01T12:00:00Z")
    private val expiresAt = at + 10.minutes

    // Version 0, active, with 2 at $10.00 and 3 at $2.50, expiring in 10 minutes
    private fun started() =
        Checkout.applyStarted(
            Checkout.create(
                id,
                cartId = CartId.random(),
                cartVersion = 2,
                reservationId = ReservationId.random(),
                lines = listOf(
                    CheckoutLine(ProductId.random(), 2, Money.usd(1000).unwrap()),
                    CheckoutLine(ProductId.random(), 3, Money.usd(250).unwrap())
                ),
                expiresAt,
                at
            )
        )

    // Version 1, being paid for
    private fun completing() = started().let { it.applyEvent(it.beginCompletion(at).unwrap()) }

    @Test
    fun `total adds its lines at the fixed prices`() {
        val checkout = started()

        assertEquals(Money.usd(2000).unwrap(), checkout.lines[0].lineTotal)
        assertEquals(Money.usd(2750).unwrap(), checkout.total)
    }

    @Test
    fun `only the request that began paying can complete it`() {
        assertNull(started().completing)

        val checkout = completing()
        val completed = checkout.applyEvent(assertNotNull(checkout.completing).complete(at))

        assertEquals(CheckoutStatus.Completing, checkout.status)
        assertEquals(CheckoutStatus.Completed, completed.status)
        assertEquals(CheckoutClosed(CheckoutStatus.Completed), completed.beginCompletion(at).getError())
    }

    @Test
    fun `abandoning payment makes it active again`() {
        val checkout = completing()

        val abandoned = checkout.applyEvent(assertNotNull(checkout.completing).abandon(at))

        assertEquals(CheckoutStatus.Active, abandoned.status)
        assertEquals(2, abandoned.version)
    }

    @Test
    fun `it is expired from its expiry time before anything records it`() {
        val checkout = started()
        val expired = CheckoutStatus.Ended(EndReason.EXPIRED)

        assertEquals(CheckoutStatus.Active, checkout.statusAt(expiresAt - 1.minutes))
        assertEquals(expired, checkout.statusAt(expiresAt))
        assertEquals(CheckoutClosed(expired), checkout.beginCompletion(expiresAt).getError())
    }

    @Test
    fun `cancelling after it was due to expire records that it expired`() {
        val checkout = started()

        assertEquals(
            CheckoutEnded(id, sequenceNumber = 1, createdAt = expiresAt, EndReason.EXPIRED),
            checkout.cancel(expiresAt).unwrap()
        )
        assertEquals(
            CheckoutEnded(id, sequenceNumber = 1, createdAt = at, EndReason.CANCELLED),
            checkout.cancel(at).unwrap()
        )
    }

    @Test
    fun `a checkout being paid for can not be cancelled or expire`() {
        val checkout = completing()

        assertEquals(CheckoutCompleting(id), checkout.cancel(at).getError())
        assertEquals(CheckoutCompleting(id), checkout.expire(expiresAt).getError())
        assertEquals(CheckoutCompleting(id), checkout.beginCompletion(at).getError())
    }

    @Test
    fun `expired at gives the event that expires it only once it is due`() {
        val checkout = started()

        assertNull(checkout.expiredAt(expiresAt - 1.minutes))
        assertEquals(CheckoutEnded(id, sequenceNumber = 1, createdAt = expiresAt, EndReason.EXPIRED), checkout.expiredAt(expiresAt))
        assertNull(completing().expiredAt(expiresAt))
    }

    @Test
    fun `it can only be recorded as expired once it is due`() {
        val checkout = started()

        assertEquals(CheckoutNotExpired(id, expiresAt), checkout.expire(at).getError())
        assertEquals(
            CheckoutStatus.Ended(EndReason.EXPIRED),
            checkout.applyEvent(checkout.expire(expiresAt).unwrap()).status
        )
    }

    @Test
    fun `apply event rejects a step out of order`() {
        val checkout = started()

        assertFailsWith<IllegalStateException> {
            checkout.applyEvent(CheckoutCompleted(id, sequenceNumber = 1, createdAt = at, checkout.reservationId))
        }
        assertFailsWith<IllegalStateException> {
            checkout.applyEvent(CheckoutCompletionBegan(id, sequenceNumber = 2, createdAt = at))
        }
    }

    @Test
    fun `publishes only that it was paid for with the reservation it sells`() {
        val checkout = completing()
        val completed = assertNotNull(checkout.completing).complete(at)

        assertEquals(CheckoutPaid(id, checkout.reservationId), CheckoutEvent.integrationEventFor(completed))
        assertNull(CheckoutEvent.integrationEventFor(CheckoutCompletionBegan(id, sequenceNumber = 1, createdAt = at)))
    }
}
