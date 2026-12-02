package io.dfox.commerce.service.inventory

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.getError
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.Page
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.inventory.InsufficientStock
import io.dfox.commerce.domain.inventory.InventoryRepository
import io.dfox.commerce.domain.inventory.ReleaseReason
import io.dfox.commerce.domain.inventory.Reservation
import io.dfox.commerce.domain.inventory.ReservationCursor
import io.dfox.commerce.domain.inventory.ReservationLine
import io.dfox.commerce.domain.inventory.ReservationNotFound
import io.dfox.commerce.domain.inventory.ReservationRepository
import io.dfox.commerce.domain.inventory.ReservationRequest
import io.dfox.commerce.domain.inventory.ReservationVersionConflict
import io.dfox.commerce.domain.inventory.RestockRepository
import io.dfox.commerce.domain.inventory.StockChange
import io.dfox.commerce.domain.inventory.StockLimitExceeded
import io.dfox.commerce.domain.inventory.published.ReservationId
import io.dfox.commerce.domain.inventory.published.RestockId
import io.dfox.commerce.service.coVerifyCalled
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

/**
 * What inventory does with answers the real repositories give only in a race, or never, such as a
 * reservation that changes on every attempt. Everything else is tested on the repositories, in
 * commerce-kafka's InventoryTest.
 */
class InventoryTest {

    private val at = Instant.parse("2026-01-01T12:00:00Z")
    private val items = mockk<InventoryRepository>()
    private val reservations = mockk<ReservationRepository>()
    private val restocks = mockk<RestockRepository>()
    private val inventory = Inventory(items, reservations, restocks) { at }

    private val productA = ProductId.random()
    private val id = ReservationId.random()

    // Active, at version 1, holding 1 of productA for 10 minutes
    private val active = Reservation.applyRequested(
        Reservation.request(ReservationRequest(id, holder = "cart-1", lines = listOf(ReservationLine(productA, 1)), expiresAt = at + 10.minutes), at)
    ).let { requested -> requested.applyEvent(requested.held(at).unwrap()) }

    private val pinning = active.pin(at).unwrap()

    init {
        coEvery { reservations.findReservation(id) } returns active
        coEvery { items.change(productA, StockChange.Pin(id, at)) } returns Ok(Unit)
    }

    @Test
    fun `a reservation that changed as it was pinned is pinned again on its latest version`() = runBlocking {
        coEvery { reservations.save(pinning) } returnsMany listOf(Err(ReservationVersionConflict(id, 1, 2)), Ok(Unit))

        assertEquals(active.applyEvent(pinning), inventory.pin(id, at).unwrap())
        coVerifyCalled(times = 2) { reservations.save(pinning) }
    }

    @Test
    fun `a reservation that changes on every attempt is a bug`() = runBlocking {
        coEvery { reservations.save(pinning) } returns Err(ReservationVersionConflict(id, 1, 2))

        val error = assertFailsWith<IllegalStateException> { inventory.pin(id, at) }

        assertEquals("$id kept changing while it was being changed", error.message)
    }

    @Test
    fun `a reservation that's gone when it's saved is refused`() = runBlocking {
        coEvery { reservations.save(pinning) } returns Err(ReservationNotFound(id))

        assertEquals(ReservationNotFound(id), inventory.pin(id, at).getError())
    }

    @Test
    fun `pin throws when a product refuses for a reason other than its hold running out`() = runBlocking {
        coEvery { reservations.save(pinning) } returns Ok(Unit)
        val refused = InsufficientStock(emptyList())
        coEvery { items.change(productA, StockChange.Pin(id, at)) } returns Err(refused)

        val error = assertFailsWith<IllegalStateException> { inventory.pin(id, at) }

        assertEquals("Could not pin $productA for $id: $refused", error.message)
    }

    @Test
    fun `a restock that a product refuses after the check stops there and isn't recorded`() = runBlocking {
        val restockId = RestockId.random()
        val refused = StockLimitExceeded(productA, Int.MAX_VALUE, 1)
        coEvery { restocks.findRestock(restockId) } returns null
        coEvery { items.findItems(setOf(productA)) } returns emptyMap()
        coEvery { items.change(productA, StockChange.Return(1, restockId, at)) } returns Err(refused)

        assertEquals(refused, inventory.returnStock(restockId, mapOf(productA to 1), at).getError())
        coVerifyCalled(times = 0) { restocks.save(any()) }
    }

    @Test
    fun `finishing an active reservation's step unpins its products`() = runBlocking {
        coEvery { items.change(productA, StockChange.Unpin(id, at)) } returns Ok(Unit)

        assertEquals(active, inventory.finishStep(id, at).unwrap())
        coVerifyCalled { items.change(productA, StockChange.Unpin(id, at)) }
    }

    @Test
    fun `finishing a released reservation's step releases its products under its reason`() = runBlocking {
        val released = active.applyEvent(checkNotNull(active.release(ReleaseReason.EXPIRED, at).unwrap()))
        coEvery { reservations.findReservation(id) } returns released
        coEvery { items.change(productA, StockChange.Release(id, ReleaseReason.EXPIRED, at)) } returns Ok(Unit)

        assertEquals(released, inventory.finishStep(id, at).unwrap())
        coVerifyCalled { items.change(productA, StockChange.Release(id, ReleaseReason.EXPIRED, at)) }
    }

    @Test
    fun `finishing a committed reservation's step changes no product`() = runBlocking {
        val pinned = active.applyEvent(pinning)
        val committed = pinned.applyEvent(checkNotNull(pinned.commit(at).unwrap()))
        coEvery { reservations.findReservation(id) } returns committed

        assertEquals(committed, inventory.finishStep(id, at).unwrap())
        coVerifyCalled(times = 0) { items.change(any(), any()) }
    }

    @Test
    fun `finishing a reservation's step while it's still holding changes no product`() = runBlocking {
        val holding = Reservation.applyRequested(
            Reservation.request(ReservationRequest(id, holder = "cart-1", lines = listOf(ReservationLine(productA, 1)), expiresAt = at + 10.minutes), at)
        )
        coEvery { reservations.findReservation(id) } returns holding

        // Holding finishes when it runs out, so nothing is done for it here
        assertEquals(holding, inventory.finishStep(id, at).unwrap())
        coVerifyCalled(times = 0) { items.change(any(), any()) }
    }

    @Test
    fun `finishing the step of a reservation that isn't there is refused`() = runBlocking {
        coEvery { reservations.findReservation(id) } returns null

        assertEquals(ReservationNotFound(id), inventory.finishStep(id, at).getError())
    }

    @Test
    fun `finishing a step that a product refuses is refused`() = runBlocking {
        val refused = InsufficientStock(emptyList())
        coEvery { items.change(productA, StockChange.Unpin(id, at)) } returns Err(refused)

        assertEquals(refused, inventory.finishStep(id, at).getError())
    }

    @Test
    fun `expiring reads every page of due reservations`() = runBlocking {
        val after = ReservationCursor(at, id)
        coEvery { reservations.findDue(at, null, Page.SIZE) } returns Page(emptyList(), next = after)
        coEvery { reservations.findDue(at, after, Page.SIZE) } returns Page(emptyList(), next = null)

        assertEquals(0, inventory.expireReservations(at))
        coVerifyCalled { reservations.findDue(at, after, Page.SIZE) }
    }
}
