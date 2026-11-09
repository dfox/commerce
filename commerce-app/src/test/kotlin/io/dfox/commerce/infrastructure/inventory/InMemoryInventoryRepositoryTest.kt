package io.dfox.commerce.infrastructure.inventory

import io.dfox.commerce.domain.order.ReturnId
import io.dfox.commerce.domain.cart.CartId
import io.dfox.commerce.domain.product.ProductId
import io.dfox.commerce.domain.*
import io.dfox.commerce.domain.inventory.*
import com.github.michaelbull.result.Result
import com.github.michaelbull.result.getError
import com.github.michaelbull.result.unwrap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

class InMemoryInventoryRepositoryTest {

    private val productA = ProductId.random()
    private val productB = ProductId.random()
    private val at = Instant.parse("2026-01-01T12:00:00Z")
    private val expiresAt = at + 10.minutes
    private val afterExpiry = expiresAt + 1.minutes

    private val repository = InMemoryInventoryRepository()

    private fun reservationOf(
        vararg lines: Pair<ProductId, Int>,
        cartId: CartId = CartId.random()
    ) = Reservation(
        id = ReservationId.random(),
        cartId,
        cartVersion = 1,
        lines = lines.map { (productId, quantity) -> ReservationLine(productId, quantity, Money.usd(1000).unwrap()) },
        expiresAt
    )

    private suspend fun assertStock(productId: ProductId, onHand: Int, reserved: Int) {
        val item = assertNotNull(repository.findItem(productId))
        assertEquals(onHand, item.onHand)
        assertEquals(reserved, item.reserved)
    }

    private suspend fun completing(reservation: Reservation): Reservation {
        repository.reserve(reservation, at).assertOk()
        return repository.beginCompletion(reservation.id, at).unwrap()
    }

    private fun Result<*, InventoryError>.assertOk() {
        assertNull(getError())
    }

    private fun assertInventoryError(expected: InventoryError, result: Result<*, InventoryError>) {
        assertEquals(expected, result.getError())
    }

    @Test
    fun testUnknownProductHasNoStockOrEvents() = runBlocking {
        assertNull(repository.findItem(productA))
        assertEquals(mapOf(productA to 0), repository.findAvailability(setOf(productA), at))
        assertEquals(emptyList(), repository.findEvents(productA, 1))
    }

    @Test
    fun testReceiveAddsStock() = runBlocking {
        repository.receive(productA, 5, at).assertOk()
        repository.receive(productA, 3, at).assertOk()

        assertStock(productA, 8, 0)
    }

    @Test
    fun testRejectedReceiveChangesNothing() = runBlocking {
        repository.receive(productA, 5, at).assertOk()

        assertInventoryError(InvalidStockQuantity(0), repository.receive(productA, 0, at))
        assertInventoryError(
            StockLimitExceeded(productA, 5, Int.MAX_VALUE),
            repository.receive(productA, Int.MAX_VALUE, at)
        )

        assertStock(productA, 5, 0)
        assertEquals(1, repository.findEvents(productA, 1).size)
    }

    @Test
    fun testRejectedReceiveDoesNotCreateItem() = runBlocking {
        assertInventoryError(InvalidStockQuantity(0), repository.receive(productA, 0, at))

        assertNull(repository.findItem(productA))
    }

    @Test
    fun testReserveRejectsReservationNotActive() = runBlocking {
        repository.receive(productA, 10, at).assertOk()
        val reservation = reservationOf(productA to 1).copy(status = ReservationStatus.Committed)

        assertFailsWith<IllegalStateException> {
            repository.reserve(reservation, at)
        }
        assertStock(productA, 10, 0)
        assertNull(repository.findReservation(reservation.id))
    }

    @Test
    fun testReserveRejectsExistingReservationId() = runBlocking {
        repository.receive(productA, 10, at).assertOk()
        val reservation = reservationOf(productA to 1)
        repository.reserve(reservation, at).assertOk()

        assertFailsWith<IllegalStateException> {
            repository.reserve(reservation, at)
        }
        assertStock(productA, 10, 1)
    }

    @Test
    fun testFindAvailabilityReturnsOnlyRequestedProducts() = runBlocking {
        val unstocked = ProductId.random()
        repository.receive(productA, 5, at).assertOk()
        repository.receive(productB, 3, at).assertOk()

        assertEquals(
            mapOf(productA to 5, unstocked to 0),
            repository.findAvailability(setOf(productA, unstocked), at)
        )
    }

    @Test
    fun testFindAvailabilitySubtractsHeldAndSoldStock() = runBlocking {
        repository.receive(productA, 10, at).assertOk()
        repository.reserve(reservationOf(productA to 2), at).assertOk()
        val committed = completing(reservationOf(productA to 3))
        repository.commit(committed.id, at).assertOk()

        assertEquals(mapOf(productA to 5), repository.findAvailability(setOf(productA), at))
    }

    @Test
    fun testFindAvailabilityCountsExpiredStockWithoutChangingAnything() = runBlocking {
        repository.receive(productA, 10, at).assertOk()
        repository.receive(productB, 10, at).assertOk()
        val expiring = reservationOf(productA to 2, productB to 1)
        repository.reserve(expiring, at).assertOk()
        val longer = reservationOf(productA to 3).copy(expiresAt = afterExpiry + 1.minutes)
        repository.reserve(longer, at).assertOk()
        val eventsBefore = repository.findEvents(productA, 1)

        assertEquals(
            mapOf(productA to 5, productB to 9),
            repository.findAvailability(setOf(productA, productB), at)
        )
        assertEquals(
            mapOf(productA to 7, productB to 10),
            repository.findAvailability(setOf(productA, productB), expiresAt)
        )

        assertStock(productA, 10, 5)
        assertStock(productB, 10, 1)
        assertEquals(eventsBefore, repository.findEvents(productA, 1))
        assertEquals(ReservationStatus.Active, repository.findReservation(expiring.id)?.status)
    }

    @Test
    fun testFindAvailabilityKeepsCompletingStockHeldAfterExpiry() = runBlocking {
        repository.receive(productA, 10, at).assertOk()
        val _ = completing(reservationOf(productA to 2))

        assertEquals(mapOf(productA to 8), repository.findAvailability(setOf(productA), afterExpiry))
    }

    @Test
    fun testFindEventsStartsFromSequenceNumber() = runBlocking {
        repository.receive(productA, 1, at).assertOk()
        repository.receive(productA, 2, at).assertOk()
        repository.receive(productA, 3, at).assertOk()

        assertEquals(
            listOf(2, 3),
            repository.findEvents(productA, 2).map { it.sequenceNumber }
        )
    }

    @Test
    fun testReserveHoldsStockForEveryLine() = runBlocking {
        repository.receive(productA, 5, at).assertOk()
        repository.receive(productB, 5, at).assertOk()
        val reservation = reservationOf(productA to 2, productB to 3)

        assertEquals(reservation, repository.reserve(reservation, at).unwrap())

        assertStock(productA, 5, 2)
        assertStock(productB, 5, 3)
        assertEquals(reservation, repository.findReservation(reservation.id))
    }

    @Test
    fun testReserveWithOneShortLineChangesNothing() = runBlocking {
        val unstocked = ProductId.random()
        repository.receive(productA, 5, at).assertOk()
        repository.receive(productB, 1, at).assertOk()
        val reservation = reservationOf(productA to 2, productB to 3, unstocked to 1)

        val result = repository.reserve(reservation, at)

        assertInventoryError(
            InsufficientStock(
                listOf(StockShortage(productB, 3, 1), StockShortage(unstocked, 1, 0))
            ),
            result
        )
        assertStock(productA, 5, 0)
        assertStock(productB, 1, 0)
        assertNull(repository.findItem(unstocked))
        assertNull(repository.findReservation(reservation.id))
        assertEquals(1, repository.findEvents(productA, 1).size)
    }

    @Test
    fun testConcurrentReservationsNeverOversell() = runBlocking {
        repository.receive(productA, 10, at).assertOk()

        val results = withContext(Dispatchers.Default) {
            (1..50).map {
                async { repository.reserve(reservationOf(productA to 1), at) }
            }.awaitAll()
        }

        assertEquals(10, results.count { it.isOk })
        assertEquals(40, results.count { it.getError() is InsufficientStock })
        assertStock(productA, 10, 10)
    }

    @Test
    fun testCartCanHaveOnlyOneOpenReservation() = runBlocking {
        val cartId = CartId.random()
        repository.receive(productA, 10, at).assertOk()
        val first = reservationOf(productA to 1, cartId = cartId)
        repository.reserve(first, at).assertOk()

        val result = repository.reserve(reservationOf(productA to 1, cartId = cartId), at)

        assertInventoryError(ActiveReservationExists(first), result)
        assertStock(productA, 10, 1)
    }

    @Test
    fun testCartCanReserveAgainOnceReleased() = runBlocking {
        val cartId = CartId.random()
        repository.receive(productA, 10, at).assertOk()
        val first = reservationOf(productA to 1, cartId = cartId)
        repository.reserve(first, at).assertOk()
        repository.release(first.id, ReleaseReason.CANCELLED, at).assertOk()

        val second = reservationOf(productA to 2, cartId = cartId)

        assertEquals(second, repository.reserve(second, at).unwrap())
        assertStock(productA, 10, 2)
    }

    @Test
    fun testCartCanReserveAgainOnceCommitted() = runBlocking {
        val cartId = CartId.random()
        repository.receive(productA, 10, at).assertOk()
        val first = completing(reservationOf(productA to 1, cartId = cartId))
        repository.commit(first.id, at).assertOk()

        val second = reservationOf(productA to 2, cartId = cartId)

        assertEquals(second, repository.reserve(second, at).unwrap())
        assertStock(productA, 9, 2)
    }

    @Test
    fun testReserveExpiresDueReservationsFirst() = runBlocking {
        val cartId = CartId.random()
        repository.receive(productA, 1, at).assertOk()
        val first = reservationOf(productA to 1, cartId = cartId)
        repository.reserve(first, at).assertOk()

        val second = reservationOf(productA to 1, cartId = cartId)

        assertEquals(second, repository.reserve(second, afterExpiry).unwrap())
        assertStock(productA, 1, 1)
        assertEquals(
            ReservationStatus.Released(ReleaseReason.EXPIRED),
            repository.findReservation(first.id)?.status
        )
    }

    @Test
    fun testFindActiveReservation() = runBlocking {
        val cartId = CartId.random()
        repository.receive(productA, 10, at).assertOk()
        val reservation = reservationOf(productA to 1, cartId = cartId)

        assertNull(repository.findActiveReservation(cartId, at))

        repository.reserve(reservation, at).assertOk()

        assertEquals(reservation, repository.findActiveReservation(cartId, at))
        assertNull(repository.findActiveReservation(CartId.random(), at))
        assertNull(repository.findActiveReservation(cartId, expiresAt))

        repository.release(reservation.id, ReleaseReason.CANCELLED, at).assertOk()

        assertNull(repository.findActiveReservation(cartId, at))
    }

    @Test
    fun testBeginCompletionMovesActiveToCompleting() = runBlocking {
        repository.receive(productA, 10, at).assertOk()
        val reservation = reservationOf(productA to 2)
        repository.reserve(reservation, at).assertOk()

        val completing = repository.beginCompletion(reservation.id, at).unwrap()

        assertEquals(ReservationStatus.Completing, completing.status)
        assertEquals(completing, repository.findReservation(reservation.id))
        assertStock(productA, 10, 2)
    }

    @Test
    fun testAbandoningCompletionMakesItActiveAgainStillHoldingItsStock() = runBlocking {
        repository.receive(productA, 10, at).assertOk()
        val reservation = completing(reservationOf(productA to 2))

        assertEquals(ReservationStatus.Active, repository.abandonCompletion(reservation.id).unwrap().status)
        assertStock(productA, 10, 2)
        assertEquals(ReservationStatus.Completing, repository.beginCompletion(reservation.id, at).unwrap().status)
    }

    @Test
    fun testAbandonedCompletionCanExpire() = runBlocking {
        repository.receive(productA, 10, at).assertOk()
        val reservation = completing(reservationOf(productA to 2))

        repository.abandonCompletion(reservation.id).assertOk()

        assertEquals(1, repository.expireReservations(expiresAt))
        assertStock(productA, 10, 0)
    }

    @Test
    fun testAbandoningCompletionOfAClosedOrUnknownReservationFails() = runBlocking {
        repository.receive(productA, 10, at).assertOk()
        val reservation = completing(reservationOf(productA to 2))
        repository.commit(reservation.id, at).assertOk()
        val unknown = ReservationId.random()

        assertInventoryError(
            ReservationClosed(ReservationStatus.Committed),
            repository.abandonCompletion(reservation.id)
        )
        assertInventoryError(ReservationNotFound(unknown), repository.abandonCompletion(unknown))
    }

    @Test
    fun testAbandoningCompletionOfAnActiveReservationIsABug() = runBlocking {
        repository.receive(productA, 10, at).assertOk()
        val reservation = reservationOf(productA to 2)
        repository.reserve(reservation, at).assertOk()

        assertFailsWith<IllegalStateException> { repository.abandonCompletion(reservation.id) }
        Unit
    }

    @Test
    fun testBeginCompletionAfterExpiryReleasesStock() = runBlocking {
        repository.receive(productA, 10, at).assertOk()
        val reservation = reservationOf(productA to 2)
        repository.reserve(reservation, at).assertOk()

        val result = repository.beginCompletion(reservation.id, expiresAt)

        assertInventoryError(
            ReservationClosed(ReservationStatus.Released(ReleaseReason.EXPIRED)),
            result
        )
        assertStock(productA, 10, 0)
    }

    @Test
    fun testBeginCompletionRejectsReservationNotActive() = runBlocking {
        repository.receive(productA, 10, at).assertOk()
        val unknownId = ReservationId.random()
        val inProgress = completing(reservationOf(productA to 1))
        val committed = completing(reservationOf(productA to 1))
        repository.commit(committed.id, at).assertOk()
        val released = reservationOf(productA to 1)
        repository.reserve(released, at).assertOk()
        repository.release(released.id, ReleaseReason.CANCELLED, at).assertOk()

        assertInventoryError(
            ReservationNotFound(unknownId),
            repository.beginCompletion(unknownId, at)
        )
        assertInventoryError(
            ReservationInProgress(inProgress.id),
            repository.beginCompletion(inProgress.id, at)
        )
        assertInventoryError(
            ReservationClosed(ReservationStatus.Committed),
            repository.beginCompletion(committed.id, at)
        )
        assertInventoryError(
            ReservationClosed(ReservationStatus.Released(ReleaseReason.CANCELLED)),
            repository.beginCompletion(released.id, at)
        )
    }

    @Test
    fun testCommitDecrementsStockOnce() = runBlocking {
        repository.receive(productA, 10, at).assertOk()
        repository.receive(productB, 10, at).assertOk()
        val reservation = completing(reservationOf(productA to 2, productB to 3))

        val committed = repository.commit(reservation.id, at).unwrap()

        assertEquals(ReservationStatus.Committed, committed.status)
        assertStock(productA, 8, 0)
        assertStock(productB, 7, 0)

        assertEquals(committed, repository.commit(reservation.id, at).unwrap())

        assertStock(productA, 8, 0)
        assertStock(productB, 7, 0)
    }

    @Test
    fun testCommitRejectsReservationThatCannotBeCommitted() = runBlocking {
        repository.receive(productA, 10, at).assertOk()
        val unknownId = ReservationId.random()
        val active = reservationOf(productA to 1)
        repository.reserve(active, at).assertOk()
        val released = reservationOf(productA to 1)
        repository.reserve(released, at).assertOk()
        repository.release(released.id, ReleaseReason.CANCELLED, at).assertOk()

        assertInventoryError(ReservationNotFound(unknownId), repository.commit(unknownId, at))
        assertInventoryError(
            ReservationClosed(ReservationStatus.Released(ReleaseReason.CANCELLED)),
            repository.commit(released.id, at)
        )
        assertFailsWith<IllegalStateException> {
            repository.commit(active.id, at)
        }
        assertStock(productA, 10, 1)
    }

    @Test
    fun testReleaseReturnsStock() = runBlocking {
        repository.receive(productA, 10, at).assertOk()
        repository.receive(productB, 10, at).assertOk()
        val reservation = reservationOf(productA to 2, productB to 3)
        repository.reserve(reservation, at).assertOk()

        val released = repository.release(reservation.id, ReleaseReason.CANCELLED, at).unwrap()

        assertEquals(ReservationStatus.Released(ReleaseReason.CANCELLED), released.status)
        assertStock(productA, 10, 0)
        assertStock(productB, 10, 0)
    }

    @Test
    fun testReleaseAgainChangesNothingAndKeepsOriginalReason() = runBlocking {
        repository.receive(productA, 10, at).assertOk()
        val reservation = reservationOf(productA to 2)
        repository.reserve(reservation, at).assertOk()
        val _ = repository.expireReservations(afterExpiry)

        val released = repository.release(reservation.id, ReleaseReason.CANCELLED, at).unwrap()

        assertEquals(ReservationStatus.Released(ReleaseReason.EXPIRED), released.status)
        assertStock(productA, 10, 0)
    }

    @Test
    fun testCompletingReservationCannotBeReleasedForAnyReason() = runBlocking {
        repository.receive(productA, 10, at).assertOk()
        val reservation = completing(reservationOf(productA to 2))

        ReleaseReason.entries.forEach { reason ->
            assertInventoryError(ReservationInProgress(reservation.id), repository.release(reservation.id, reason, at))
        }
        assertEquals(ReservationStatus.Completing, repository.findReservation(reservation.id)?.status)
        assertStock(productA, 10, 2)
    }

    @Test
    fun testReleaseRejectsUnknownAndCommittedReservations() = runBlocking {
        repository.receive(productA, 10, at).assertOk()
        val unknownId = ReservationId.random()
        val committed = completing(reservationOf(productA to 2))
        repository.commit(committed.id, at).assertOk()

        assertInventoryError(
            ReservationNotFound(unknownId),
            repository.release(unknownId, ReleaseReason.CANCELLED, at)
        )
        assertInventoryError(
            ReservationClosed(ReservationStatus.Committed),
            repository.release(committed.id, ReleaseReason.CANCELLED, at)
        )
        assertStock(productA, 8, 0)
    }

    @Test
    fun testExpireReservationsReleasesOnlyDueActiveReservations() = runBlocking {
        repository.receive(productA, 10, at).assertOk()
        val due = reservationOf(productA to 1)
        repository.reserve(due, at).assertOk()
        val notDue = reservationOf(productA to 2).copy(expiresAt = afterExpiry + 1.minutes)
        repository.reserve(notDue, at).assertOk()

        assertEquals(1, repository.expireReservations(afterExpiry))

        assertEquals(
            ReservationStatus.Released(ReleaseReason.EXPIRED),
            repository.findReservation(due.id)?.status
        )
        assertEquals(ReservationStatus.Active, repository.findReservation(notDue.id)?.status)
        assertStock(productA, 10, 2)
        assertEquals(0, repository.expireReservations(afterExpiry))
    }

    @Test
    fun testCompletingReservationSurvivesExpiry() = runBlocking {
        val cartId = CartId.random()
        repository.receive(productA, 10, at).assertOk()
        val reservation = completing(reservationOf(productA to 2, cartId = cartId))

        assertEquals(0, repository.expireReservations(afterExpiry))

        assertStock(productA, 10, 2)
        assertEquals(reservation, repository.findActiveReservation(cartId, afterExpiry))

        repository.commit(reservation.id, afterExpiry).assertOk()

        assertStock(productA, 8, 0)
    }

    @Test
    fun testRemoveTakesStockAndRecordsIt() = runBlocking {
        repository.receive(productA, 10, at).assertOk()

        repository.remove(productA, 4, at).assertOk()

        assertStock(productA, 6, 0)
        assertEquals(
            StockRemoved(
                productId = productA,
                sequenceNumber = 2,
                createdAt = at,
                quantity = 4
            ),
            repository.findEvents(productA, 2).single()
        )
    }

    @Test
    fun testRemoveCannotTakeReservedStock() = runBlocking {
        repository.receive(productA, 10, at).assertOk()
        repository.reserve(reservationOf(productA to 4), at).assertOk()

        assertEquals(
            InsufficientStock(listOf(StockShortage(productA, 7, 6))),
            repository.remove(productA, 7, at).getError()
        )
        assertStock(productA, 10, 4)
    }

    @Test
    fun testRemoveFromProductThatHasNeverHadStockReportsNoneAvailable() = runBlocking {
        assertEquals(
            InsufficientStock(listOf(StockShortage(productA, 1, 0))),
            repository.remove(productA, 1, at).getError()
        )
        assertNull(repository.findItem(productA))
    }

    @Test
    fun testRemoveReleasesDueReservationsFirst() = runBlocking {
        repository.receive(productA, 10, at).assertOk()
        val reservation = reservationOf(productA to 4)
        repository.reserve(reservation, at).assertOk()

        repository.remove(productA, 10, afterExpiry).assertOk()

        assertStock(productA, 0, 0)
        assertEquals(
            ReservationStatus.Released(ReleaseReason.EXPIRED),
            repository.findReservation(reservation.id)?.status
        )
    }

    @Test
    fun testFailedRemoveStillReleasesDueReservations() = runBlocking {
        repository.receive(productA, 2, at).assertOk()
        val reservation = reservationOf(productA to 2)
        repository.reserve(reservation, at).assertOk()

        val _ = repository.remove(productA, 3, afterExpiry).getError()

        assertStock(productA, 2, 0)
    }

    @Test
    fun testRemovedStockCannotBeReserved() = runBlocking {
        repository.receive(productA, 3, at).assertOk()
        repository.remove(productA, 2, at).assertOk()

        assertEquals(
            InsufficientStock(listOf(StockShortage(productA, 2, 1))),
            repository.reserve(reservationOf(productA to 2), at).getError()
        )
    }

    @Test
    fun testFindStockReadsLevelsWithoutChangingAnything() = runBlocking {
        repository.receive(productA, 10, at).assertOk()
        repository.reserve(reservationOf(productA to 4), at).assertOk()

        assertEquals(
            mapOf(productA to StockLevel(10, 4), productB to StockLevel(0, 0)),
            repository.findStock(setOf(productA, productB), at)
        )
        assertEquals(StockLevel(10, 0), repository.findStock(setOf(productA), afterExpiry)[productA])
        assertStock(productA, 10, 4)
    }

    @Test
    fun testReplayingLedgerGivesCurrentState() = runBlocking {
        repository.receive(productA, 10, at).assertOk()
        repository.receive(productB, 10, at).assertOk()
        repository.remove(productB, 1, at).assertOk()
        val committed = completing(reservationOf(productA to 2, productB to 1))
        repository.commit(committed.id, at).assertOk()
        val released = reservationOf(productA to 3)
        repository.reserve(released, at).assertOk()
        repository.release(released.id, ReleaseReason.CANCELLED, at).assertOk()
        val expired = reservationOf(productA to 1, productB to 1)
        repository.reserve(expired, at).assertOk()
        val _ = repository.expireReservations(afterExpiry)
        val open = reservationOf(productA to 4)
        repository.reserve(open, afterExpiry.plus(1.minutes)).assertOk()

        listOf(productA, productB).forEach { productId ->
            val replayed = repository.findEvents(productId, 1)
                .fold(InventoryItem.create(productId)) { item, event -> item.applyEvent(event) }

            assertEquals(repository.findItem(productId), replayed)
        }
    }

    @Test
    fun testEventsAreEmittedInOrder() = runBlocking {
        repository.receive(productA, 10, at).assertOk()
        val reservation = completing(reservationOf(productA to 2))
        repository.commit(reservation.id, at).assertOk()

        assertEquals(
            listOf(
                StockReceived(
                    productId = productA,
                    sequenceNumber = 1,
                    createdAt = at,
                    quantity = 10
                ),
                StockReserved(
                    productId = productA,
                    sequenceNumber = 2,
                    createdAt = at,
                    quantity = 2,
                    reservationId = reservation.id
                ),
                StockCommitted(
                    productId = productA,
                    sequenceNumber = 3,
                    createdAt = at,
                    quantity = 2,
                    reservationId = reservation.id
                )
            ),
            repository.events.take(3).toList()
        )
    }

    @Test
    fun testRejectedChangesEmitNoEvents() = runBlocking {
        repository.receive(productA, 1, at).assertOk()

        assertInventoryError(
            InsufficientStock(listOf(StockShortage(productA, 2, 1))),
            repository.reserve(reservationOf(productA to 2), at)
        )

        assertEquals(
            listOf<InventoryEvent>(
                StockReceived(
                    productId = productA,
                    sequenceNumber = 1,
                    createdAt = at,
                    quantity = 1
                )
            ),
            repository.events.replayCache
        )
    }

    @Test
    fun testReservationRejectsInvalidLines() {
        assertFailsWith<IllegalArgumentException> { reservationOf() }
        assertFailsWith<IllegalArgumentException> { reservationOf(productA to 0) }
        assertFailsWith<IllegalArgumentException> { reservationOf(productA to 1, productA to 2) }
    }

    @Test
    fun testReturnedStockComesBackForEveryProductOnce() = runBlocking {
        val returnId = ReturnId.random()
        repository.receive(productA, 5, at).assertOk()

        repository.returnStock(returnId, mapOf(productA to 2, productB to 1), at).assertOk()

        assertEquals(7, repository.findItem(productA)?.onHand)
        assertEquals(1, repository.findItem(productB)?.onHand)
        assertInventoryError(StockAlreadyReturned(returnId), repository.returnStock(returnId, mapOf(productA to 2), at))
        assertEquals(7, repository.findItem(productA)?.onHand)
    }

    @Test
    fun testAReturnThatOneProductRefusesChangesNoProduct() = runBlocking {
        val returnId = ReturnId.random()

        assertInventoryError(
            InvalidStockQuantity(0),
            repository.returnStock(returnId, mapOf(productA to 1, productB to 0), at)
        )
        assertNull(repository.findItem(productA))
    }
}
