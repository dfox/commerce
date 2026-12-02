package io.dfox.commerce.domain.inventory

import com.github.michaelbull.result.getError
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.inventory.published.ReservationId
import io.dfox.commerce.domain.catalog.published.ProductId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

class ReservationTest {

    private val at = Instant.parse("2026-01-01T12:00:00Z")
    private val expiresAt = at + 10.minutes
    private val productA = ProductId.random()
    private val productB = ProductId.random()

    // Holding, at version 0, for 2 of productA and 1 of productB
    private fun requested() =
        Reservation.applyRequested(
            Reservation.request(
                ReservationRequest(
                    ReservationId.random(),
                    holder = "cart-1",
                    lines = listOf(ReservationLine(productA, 2), ReservationLine(productB, 1)),
                    expiresAt
                ),
                at
            )
        )

    private fun Reservation.next(decide: Reservation.() -> ReservationEvent?): Reservation =
        decide()?.let { applyEvent(it) } ?: this

    // Active, at version 1
    private fun held() = requested().next { held(at).unwrap() }

    @Test
    fun `product IDs has each product held`() {
        assertEquals(setOf(productA, productB), requested().productIds)
    }

    @Test
    fun `a request holds until every product does and then is active`() {
        assertEquals(ReservationStatus.Holding, requested().status)
        assertEquals(ReservationStatus.Active, held().status)
    }

    @Test
    fun `only a holding or held reservation keeps its holder busy and only until it runs out`() {
        val reservation = held()

        assertEquals(true, requested().isOpenAt(at))
        assertEquals(true, reservation.isOpenAt(at))
        assertEquals(false, reservation.isOpenAt(expiresAt))
        assertEquals(false, reservation.next { pin(at).unwrap() }.isOpenAt(at))
    }

    @Test
    fun `pinning one that has run out closes it`() {
        assertEquals(
            ReservationClosed(ReservationStatus.Released(ReleaseReason.EXPIRED)),
            held().pin(expiresAt).getError()
        )
    }

    @Test
    fun `a pinned reservation is sold once and can't be released`() {
        val pinned = held().next { pin(at).unwrap() }
        val committed = pinned.next { commit(at).unwrap() }

        assertEquals(ReservationBeingBought(pinned.id), pinned.release(ReleaseReason.REQUESTED, at).getError())
        assertEquals(ReservationStatus.Committed, committed.status)
        assertEquals(null, committed.commit(at).unwrap())
    }

    @Test
    fun `releasing again keeps the first reason`() {
        val released = held().next { release(ReleaseReason.EXPIRED, at).unwrap() }

        assertEquals(null, released.release(ReleaseReason.REQUESTED, at).unwrap())
        assertEquals(ReservationStatus.Released(ReleaseReason.EXPIRED), released.status)
    }

    @Test
    fun `unpinning or selling one that isn't pinned is a bug`() {
        val _ = assertFailsWith<IllegalStateException> { held().unpin(at) }
        val _ = assertFailsWith<IllegalStateException> { held().commit(at) }
    }
}
