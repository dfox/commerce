package io.dfox.commerce.infrastructure.inventory

import io.dfox.commerce.infrastructure.messaging.kafka.inventory.StreamsInventoryRepository
import io.dfox.commerce.infrastructure.messaging.kafka.inventory.StreamsReservationRepository
import io.dfox.commerce.infrastructure.messaging.kafka.inventory.StreamsRestockRepository
import io.dfox.commerce.infrastructure.messaging.kafka.TestLogs
import io.dfox.commerce.service.inventory.Inventory

import kotlin.test.AfterTest
import io.dfox.commerce.infrastructure.messaging.TopicSpecs
import io.dfox.commerce.infrastructure.messaging.events
import io.dfox.commerce.domain.inventory.published.RestockId
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.inventory.*
import io.dfox.commerce.domain.inventory.published.*
import com.github.michaelbull.result.Result
import com.github.michaelbull.result.getError
import com.github.michaelbull.result.unwrap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

class InventoryTest {

    private val logs = TestLogs()
    private val aggregates = logs.aggregates()

    @AfterTest
    fun closeLogs() = logs.close()

    private val productA = ProductId.random()
    private val productB = ProductId.random()
    private val at = Instant.parse("2026-01-01T12:00:00Z")
    private val expiresAt = at + 10.minutes
    private val afterExpiry = expiresAt + 1.minutes

    private val stock = logs.log(TopicSpecs.stock)
    private val inventoryLog = logs.log(TopicSpecs.inventory)
    private val items = StreamsInventoryRepository(aggregates)
    private val repository = Inventory(items, StreamsReservationRepository(aggregates), StreamsRestockRepository(aggregates)) { at }

    private fun reservationOf(
        vararg lines: Pair<ProductId, Int>,
        holder: String = "holder-${ReservationId.random()}"
    ) = ReservationRequest(
        id = ReservationId.random(),
        holder,
        lines = lines.map { (productId, quantity) -> ReservationLine(productId, quantity) },
        expiresAt
    )

    private suspend fun assertStock(productId: ProductId, onHand: Int, reserved: Int) {
        val item = assertNotNull(items.findItem(productId))
        assertEquals(onHand, item.onHand)
        assertEquals(reserved, item.reserved)
    }

    private suspend fun pinned(reservation: ReservationRequest): Reservation {
        repository.reserve(reservation, at).assertOk()
        return repository.pin(reservation.id, at).unwrap()
    }

    /** [result] holds every line that [request] asked for */
    private fun assertHeld(request: ReservationRequest, result: Result<Reservation, InventoryError>) {
        val reservation = result.unwrap()
        assertEquals(request.id, reservation.id)
        assertEquals(request.lines, reservation.lines)
        assertEquals(ReservationStatus.Active, reservation.status)
    }

    private fun Result<*, InventoryError>.assertOk() {
        assertNull(getError())
    }

    private fun assertInventoryError(expected: InventoryError, result: Result<*, InventoryError>) {
        assertEquals(expected, result.getError())
    }

    @Test
    fun `unknown product has no stock or events`() = runBlocking {
        assertNull(items.findItem(productA))
        assertEquals(mapOf(productA to 0), repository.findAvailability(setOf(productA), at))
        assertEquals(emptyList(), repository.findEvents(productA, 1))
    }

    @Test
    fun `receive adds stock`() = runBlocking {
        repository.receive(productA, 5, at).assertOk()
        repository.receive(productA, 3, at).assertOk()

        assertStock(productA, 8, 0)
    }

    @Test
    fun `rejected receive changes nothing`() = runBlocking {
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
    fun `rejected receive does not create item`() = runBlocking {
        assertInventoryError(InvalidStockQuantity(0), repository.receive(productA, 0, at))

        assertNull(items.findItem(productA))
    }

    @Test
    fun `reserve rejects existing reservation ID`() = runBlocking {
        repository.receive(productA, 10, at).assertOk()
        val reservation = reservationOf(productA to 1)
        repository.reserve(reservation, at).assertOk()

        assertInventoryError(ReservationAlreadyExists(reservation.id), repository.reserve(reservation, at))
        assertStock(productA, 10, 1)
    }

    @Test
    fun `find availability returns only requested products`() = runBlocking {
        val unstocked = ProductId.random()
        repository.receive(productA, 5, at).assertOk()
        repository.receive(productB, 3, at).assertOk()

        assertEquals(
            mapOf(productA to 5, unstocked to 0),
            repository.findAvailability(setOf(productA, unstocked), at)
        )
    }

    @Test
    fun `find availability subtracts held and sold stock`() = runBlocking {
        repository.receive(productA, 10, at).assertOk()
        repository.reserve(reservationOf(productA to 2), at).assertOk()
        val committed = pinned(reservationOf(productA to 3))
        repository.commit(committed.id, at).assertOk()

        assertEquals(mapOf(productA to 5), repository.findAvailability(setOf(productA), at))
    }

    @Test
    fun `find availability counts expired stock without changing anything`() = runBlocking {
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
    fun `find availability keeps pinned stock held after expiry`() = runBlocking {
        repository.receive(productA, 10, at).assertOk()
        val _ = pinned(reservationOf(productA to 2))

        assertEquals(mapOf(productA to 8), repository.findAvailability(setOf(productA), afterExpiry))
    }

    @Test
    fun `find events starts from sequence number`() = runBlocking {
        repository.receive(productA, 1, at).assertOk()
        repository.receive(productA, 2, at).assertOk()
        repository.receive(productA, 3, at).assertOk()

        assertEquals(
            listOf(2, 3),
            repository.findEvents(productA, 2).map { it.sequenceNumber }
        )
    }

    @Test
    fun `reserve holds stock for every line`() = runBlocking {
        repository.receive(productA, 5, at).assertOk()
        repository.receive(productB, 5, at).assertOk()
        val reservation = reservationOf(productA to 2, productB to 3)

        assertHeld(reservation, repository.reserve(reservation, at))

        assertStock(productA, 5, 2)
        assertStock(productB, 5, 3)
        assertEquals(ReservationStatus.Active, repository.findReservation(reservation.id)?.status)
    }

    @Test
    fun `reserve with one short line changes nothing`() = runBlocking {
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
        assertNull(items.findItem(unstocked))
        // The attempt is recorded, and released at once, holding nothing
        assertEquals(
            ReservationStatus.Released(ReleaseReason.REQUESTED),
            repository.findReservation(reservation.id)?.status
        )
        assertEquals(1, repository.findEvents(productA, 1).size)
    }

    @Test
    fun `concurrent reservations never oversell`() = runBlocking {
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
    fun `a holder can have only one open reservation`() = runBlocking {
        val holder = "cart-1"
        repository.receive(productA, 10, at).assertOk()
        val first = reservationOf(productA to 1, holder = holder)
        repository.reserve(first, at).assertOk()

        val result = repository.reserve(reservationOf(productA to 1, holder = holder), at)

        assertEquals(first.id, (result.getError() as ActiveReservationExists).existing.id)
        assertStock(productA, 10, 1)
    }

    @Test
    fun `a holder can reserve again once released`() = runBlocking {
        val holder = "cart-1"
        repository.receive(productA, 10, at).assertOk()
        val first = reservationOf(productA to 1, holder = holder)
        repository.reserve(first, at).assertOk()
        repository.release(first.id, at).assertOk()

        val second = reservationOf(productA to 2, holder = holder)

        assertHeld(second, repository.reserve(second, at))
        assertStock(productA, 10, 2)
    }

    @Test
    fun `a holder can reserve again once committed`() = runBlocking {
        val holder = "cart-1"
        repository.receive(productA, 10, at).assertOk()
        val first = pinned(reservationOf(productA to 1, holder = holder))
        repository.commit(first.id, at).assertOk()

        val second = reservationOf(productA to 2, holder = holder)

        assertHeld(second, repository.reserve(second, at))
        assertStock(productA, 9, 2)
    }

    @Test
    fun `a reservation that has run out frees its holder and its stock before it's released`() = runBlocking {
        val holder = "cart-1"
        repository.receive(productA, 1, at).assertOk()
        val first = reservationOf(productA to 1, holder = holder)
        repository.reserve(first, at).assertOk()

        val second = reservationOf(productA to 1, holder = holder).copy(expiresAt = afterExpiry + 10.minutes)

        assertHeld(second, repository.reserve(second, afterExpiry))
        // The first still holds its stock until the sweep releases it, but none of it counts
        assertStock(productA, 1, 2)
        assertEquals(mapOf(productA to 0), repository.findAvailability(setOf(productA), afterExpiry))
        assertEquals(1, repository.expireReservations(afterExpiry))
        assertStock(productA, 1, 1)
        assertEquals(
            ReservationStatus.Released(ReleaseReason.EXPIRED),
            repository.findReservation(first.id)?.status
        )
    }

    @Test
    fun `pinning moves active to pinned`() = runBlocking {
        repository.receive(productA, 10, at).assertOk()
        val reservation = reservationOf(productA to 2)
        repository.reserve(reservation, at).assertOk()

        val completing = repository.pin(reservation.id, at).unwrap()

        assertEquals(ReservationStatus.Pinned, completing.status)
        assertEquals(completing, repository.findReservation(reservation.id))
        assertStock(productA, 10, 2)
    }

    @Test
    fun `unpinning makes it active again still holding its stock`() = runBlocking {
        repository.receive(productA, 10, at).assertOk()
        val reservation = pinned(reservationOf(productA to 2))

        assertEquals(ReservationStatus.Active, repository.unpin(reservation.id).unwrap().status)
        assertStock(productA, 10, 2)
        assertEquals(ReservationStatus.Pinned, repository.pin(reservation.id, at).unwrap().status)
    }

    @Test
    fun `an unpinned reservation can expire`() = runBlocking {
        repository.receive(productA, 10, at).assertOk()
        val reservation = pinned(reservationOf(productA to 2))

        repository.unpin(reservation.id).assertOk()

        assertEquals(1, repository.expireReservations(expiresAt))
        assertStock(productA, 10, 0)
    }

    @Test
    fun `unpinning a closed or unknown reservation fails`() = runBlocking {
        repository.receive(productA, 10, at).assertOk()
        val reservation = pinned(reservationOf(productA to 2))
        repository.commit(reservation.id, at).assertOk()
        val unknown = ReservationId.random()

        assertInventoryError(
            ReservationClosed(ReservationStatus.Committed),
            repository.unpin(reservation.id)
        )
        assertInventoryError(ReservationNotFound(unknown), repository.unpin(unknown))
    }

    @Test
    fun `unpinning an active reservation is a bug`() = runBlocking {
        repository.receive(productA, 10, at).assertOk()
        val reservation = reservationOf(productA to 2)
        repository.reserve(reservation, at).assertOk()

        assertFailsWith<IllegalStateException> { repository.unpin(reservation.id) }
        Unit
    }

    @Test
    fun `pinning after expiry releases stock`() = runBlocking {
        repository.receive(productA, 10, at).assertOk()
        val reservation = reservationOf(productA to 2)
        repository.reserve(reservation, at).assertOk()

        val result = repository.pin(reservation.id, expiresAt)

        assertInventoryError(
            ReservationClosed(ReservationStatus.Released(ReleaseReason.EXPIRED)),
            result
        )
        assertStock(productA, 10, 0)
    }

    @Test
    fun `pinning with a time read before another hold took the stock releases it and sells nothing twice`() = runBlocking {
        repository.receive(productA, 1, at).assertOk()
        repository.receive(productB, 1, at).assertOk()
        val first = reservationOf(productA to 1, productB to 1)
        repository.reserve(first, at).assertOk()
        val second = reservationOf(productB to 1).copy(expiresAt = afterExpiry + 10.minutes)
        repository.reserve(second, afterExpiry).assertOk()

        // Read just before the first ran out, and only reaching its products now
        val result = repository.pin(first.id, expiresAt - 1.minutes)

        assertInventoryError(
            ReservationClosed(ReservationStatus.Released(ReleaseReason.EXPIRED)),
            result
        )
        assertEquals(
            ReservationStatus.Released(ReleaseReason.EXPIRED),
            repository.findReservation(first.id)?.status
        )
        assertStock(productA, 1, 0)
        assertStock(productB, 1, 1)
        assertEquals(ReservationStatus.Pinned, repository.pin(second.id, afterExpiry).unwrap().status)
    }

    @Test
    fun `pinning rejects reservation not active`() = runBlocking {
        repository.receive(productA, 10, at).assertOk()
        val unknownId = ReservationId.random()
        val inProgress = pinned(reservationOf(productA to 1))
        val committed = pinned(reservationOf(productA to 1))
        repository.commit(committed.id, at).assertOk()
        val released = reservationOf(productA to 1)
        repository.reserve(released, at).assertOk()
        repository.release(released.id, at).assertOk()

        assertInventoryError(
            ReservationNotFound(unknownId),
            repository.pin(unknownId, at)
        )
        assertInventoryError(
            ReservationBeingBought(inProgress.id),
            repository.pin(inProgress.id, at)
        )
        assertInventoryError(
            ReservationClosed(ReservationStatus.Committed),
            repository.pin(committed.id, at)
        )
        assertInventoryError(
            ReservationClosed(ReservationStatus.Released(ReleaseReason.REQUESTED)),
            repository.pin(released.id, at)
        )
    }

    @Test
    fun `commit decrements stock once`() = runBlocking {
        repository.receive(productA, 10, at).assertOk()
        repository.receive(productB, 10, at).assertOk()
        val reservation = pinned(reservationOf(productA to 2, productB to 3))

        val committed = repository.commit(reservation.id, at).unwrap()

        assertEquals(ReservationStatus.Committed, committed.status)
        assertStock(productA, 8, 0)
        assertStock(productB, 7, 0)

        assertEquals(committed, repository.commit(reservation.id, at).unwrap())

        assertStock(productA, 8, 0)
        assertStock(productB, 7, 0)
    }

    @Test
    fun `finishing a pin while a commit is under way leaves the sold product alone`() = runBlocking {
        repository.receive(productA, 10, at).assertOk()
        repository.receive(productB, 10, at).assertOk()
        val reservation = pinned(reservationOf(productA to 2, productB to 3))
        // A commit that has sold productA, but not yet productB or the reservation
        items.change(productA, StockChange.Commit(reservation.id, at)).assertOk()

        assertEquals(reservation, repository.finishStep(reservation.id, at).unwrap())

        assertStock(productA, 8, 0)
        assertStock(productB, 10, 3)
        assertEquals(ReservationStatus.Committed, repository.commit(reservation.id, at).unwrap().status)
        assertStock(productB, 7, 0)
    }

    @Test
    fun `commit rejects reservation that cannot be committed`() = runBlocking {
        repository.receive(productA, 10, at).assertOk()
        val unknownId = ReservationId.random()
        val active = reservationOf(productA to 1)
        repository.reserve(active, at).assertOk()
        val released = reservationOf(productA to 1)
        repository.reserve(released, at).assertOk()
        repository.release(released.id, at).assertOk()

        assertInventoryError(ReservationNotFound(unknownId), repository.commit(unknownId, at))
        assertInventoryError(
            ReservationClosed(ReservationStatus.Released(ReleaseReason.REQUESTED)),
            repository.commit(released.id, at)
        )
        assertFailsWith<IllegalStateException> {
            repository.commit(active.id, at)
        }
        assertStock(productA, 10, 1)
    }

    @Test
    fun `release returns stock`() = runBlocking {
        repository.receive(productA, 10, at).assertOk()
        repository.receive(productB, 10, at).assertOk()
        val reservation = reservationOf(productA to 2, productB to 3)
        repository.reserve(reservation, at).assertOk()

        val released = repository.release(reservation.id, at).unwrap()

        assertEquals(ReservationStatus.Released(ReleaseReason.REQUESTED), released.status)
        assertStock(productA, 10, 0)
        assertStock(productB, 10, 0)
    }

    @Test
    fun `release again changes nothing and keeps original reason`() = runBlocking {
        repository.receive(productA, 10, at).assertOk()
        val reservation = reservationOf(productA to 2)
        repository.reserve(reservation, at).assertOk()
        val _ = repository.expireReservations(afterExpiry)

        val released = repository.release(reservation.id, at).unwrap()

        assertEquals(ReservationStatus.Released(ReleaseReason.EXPIRED), released.status)
        assertStock(productA, 10, 0)
    }

    @Test
    fun `a pinned reservation cannot be released`() = runBlocking {
        repository.receive(productA, 10, at).assertOk()
        val reservation = pinned(reservationOf(productA to 2))

        assertInventoryError(ReservationBeingBought(reservation.id), repository.release(reservation.id, at))
        assertEquals(ReservationStatus.Pinned, repository.findReservation(reservation.id)?.status)
        assertStock(productA, 10, 2)
    }

    @Test
    fun `release rejects unknown and committed reservations`() = runBlocking {
        repository.receive(productA, 10, at).assertOk()
        val unknownId = ReservationId.random()
        val committed = pinned(reservationOf(productA to 2))
        repository.commit(committed.id, at).assertOk()

        assertInventoryError(
            ReservationNotFound(unknownId),
            repository.release(unknownId, at)
        )
        assertInventoryError(
            ReservationClosed(ReservationStatus.Committed),
            repository.release(committed.id, at)
        )
        assertStock(productA, 8, 0)
    }

    @Test
    fun `expire reservations releases only due active reservations`() = runBlocking {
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
    fun `a pinned reservation survives expiry`() = runBlocking {
        repository.receive(productA, 10, at).assertOk()
        val reservation = pinned(reservationOf(productA to 2))

        assertEquals(0, repository.expireReservations(afterExpiry))

        assertStock(productA, 10, 2)
        assertEquals(reservation, repository.findReservation(reservation.id))

        repository.commit(reservation.id, afterExpiry).assertOk()

        assertStock(productA, 8, 0)
    }

    @Test
    fun `remove takes stock and records it`() = runBlocking {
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
    fun `remove cannot take reserved stock`() = runBlocking {
        repository.receive(productA, 10, at).assertOk()
        repository.reserve(reservationOf(productA to 4), at).assertOk()

        assertEquals(
            InsufficientStock(listOf(StockShortage(productA, 7, 6))),
            repository.remove(productA, 7, at).getError()
        )
        assertStock(productA, 10, 4)
    }

    @Test
    fun `remove from product that has never had stock reports none available`() = runBlocking {
        assertEquals(
            InsufficientStock(listOf(StockShortage(productA, 1, 0))),
            repository.remove(productA, 1, at).getError()
        )
        assertNull(items.findItem(productA))
    }

    @Test
    fun `remove can take stock whose hold has run out`() = runBlocking {
        repository.receive(productA, 10, at).assertOk()
        val reservation = reservationOf(productA to 4)
        repository.reserve(reservation, at).assertOk()

        repository.remove(productA, 10, afterExpiry).assertOk()

        // The hold that ran out stays until the sweep releases it, which gives back nothing on hand
        assertStock(productA, 0, 4)
        assertEquals(1, repository.expireReservations(afterExpiry))
        assertStock(productA, 0, 0)
        assertEquals(
            ReservationStatus.Released(ReleaseReason.EXPIRED),
            repository.findReservation(reservation.id)?.status
        )
    }

    @Test
    fun `removed stock cannot be reserved`() = runBlocking {
        repository.receive(productA, 3, at).assertOk()
        repository.remove(productA, 2, at).assertOk()

        assertEquals(
            InsufficientStock(listOf(StockShortage(productA, 2, 1))),
            repository.reserve(reservationOf(productA to 2), at).getError()
        )
    }

    @Test
    fun `find stock reads levels without changing anything`() = runBlocking {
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
    fun `replaying ledger gives current state`() = runBlocking {
        repository.receive(productA, 10, at).assertOk()
        repository.receive(productB, 10, at).assertOk()
        repository.remove(productB, 1, at).assertOk()
        val committed = pinned(reservationOf(productA to 2, productB to 1))
        repository.commit(committed.id, at).assertOk()
        val released = reservationOf(productA to 3)
        repository.reserve(released, at).assertOk()
        repository.release(released.id, at).assertOk()
        val expired = reservationOf(productA to 1, productB to 1)
        repository.reserve(expired, at).assertOk()
        val _ = repository.expireReservations(afterExpiry)
        val open = reservationOf(productA to 4)
        repository.reserve(open, afterExpiry.plus(1.minutes)).assertOk()

        listOf(productA, productB).forEach { productId ->
            val replayed = repository.findEvents(productId, 1)
                .fold(InventoryItem.create(productId)) { item, event -> item.applyEvent(event) }

            assertEquals(items.findItem(productId), replayed)
        }
    }

    @Test
    fun `events go to the stock topic in order`() = runBlocking {
        repository.receive(productA, 10, at).assertOk()
        val reservation = pinned(reservationOf(productA to 2))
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
                    reservationId = reservation.id,
                    expiresAt
                ),
                StockPinned(
                    productId = productA,
                    sequenceNumber = 3,
                    createdAt = at,
                    quantity = 2,
                    reservationId = reservation.id
                ),
                StockCommitted(
                    productId = productA,
                    sequenceNumber = 4,
                    createdAt = at,
                    quantity = 2,
                    reservationId = reservation.id
                )
            ),
            stock.events()
        )
    }

    @Test
    fun `rejected changes put no events in the stock topic`() = runBlocking {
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
            stock.events()
        )
    }

    @Test
    fun `reservation rejects invalid lines`() {
        assertFailsWith<IllegalArgumentException> { reservationOf() }
        assertFailsWith<IllegalArgumentException> { reservationOf(productA to 0) }
        assertFailsWith<IllegalArgumentException> { reservationOf(productA to 1, productA to 2) }
    }

    @Test
    fun `restocked stock comes back for every product once`() = runBlocking {
        val returnId = RestockId.random()
        repository.receive(productA, 5, at).assertOk()

        repository.returnStock(returnId, mapOf(productA to 2, productB to 1), at).assertOk()

        assertEquals(7, items.findItem(productA)?.onHand)
        assertEquals(1, items.findItem(productB)?.onHand)
        assertInventoryError(StockAlreadyReturned(returnId), repository.returnStock(returnId, mapOf(productA to 2), at))
        assertEquals(7, items.findItem(productA)?.onHand)
    }

    @Test
    fun `a restock that one product refuses changes no product`() = runBlocking {
        val returnId = RestockId.random()

        assertInventoryError(
            InvalidStockQuantity(0),
            repository.returnStock(returnId, mapOf(productA to 1, productB to 0), at)
        )
        assertNull(items.findItem(productA))
    }

    @Test
    fun `a restock that stopped part way finishes without returning any product twice`() = runBlocking {
        val restockId = RestockId.random()
        repository.receive(productA, 5, at).assertOk()
        // As if it stopped after productA took its part back
        items.change(productA, StockChange.Return(2, restockId, at)).assertOk()

        repository.returnStock(restockId, mapOf(productA to 2, productB to 1), at).assertOk()

        assertEquals(7, items.findItem(productA)?.onHand)
        assertEquals(1, items.findItem(productB)?.onHand)
        assertInventoryError(
            StockAlreadyReturned(restockId),
            items.change(productA, StockChange.Return(2, restockId, at))
        )
    }

    @Test
    fun `a restock is published once however many products it has`() = runBlocking {
        val restockId = RestockId.random()

        repository.returnStock(restockId, mapOf(productA to 1, productB to 2), at).assertOk()

        assertEquals(listOf<InventoryIntegrationEvent>(StockRestocked(restockId)), inventoryLog.events())
    }

    @Test
    fun `a pinned reservation does not stop its holder reserving again`() = runBlocking {
        repository.receive(productA, 10, at).assertOk()
        val first = pinned(reservationOf(productA to 1, holder = "cart-1"))

        repository.reserve(reservationOf(productA to 2, holder = "cart-1"), at).assertOk()
        repository.commit(first.id, at).assertOk()

        assertStock(productA, 9, 2)
    }
}
