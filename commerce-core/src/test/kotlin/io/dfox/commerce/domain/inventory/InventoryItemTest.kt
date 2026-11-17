package io.dfox.commerce.domain.inventory


import io.dfox.commerce.domain.inventory.published.RestockId
import io.dfox.commerce.domain.inventory.published.ReservationId
import io.dfox.commerce.domain.catalog.published.ProductId
import com.github.michaelbull.result.getError
import com.github.michaelbull.result.unwrap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertFailsWith
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

class InventoryItemTest {

    private val productId = ProductId.random()
    private val reservationId = ReservationId.random()
    private val at = Instant.parse("2026-01-01T12:00:00Z")

    private fun received(sequenceNumber: Int, quantity: Int) =
        StockReceived(
            productId,
            sequenceNumber,
            createdAt = at,
            quantity
        )

    private val expiresAt = at + 10.minutes

    private fun reserved(sequenceNumber: Int, quantity: Int, reservationId: ReservationId = this.reservationId) =
        StockReserved(
            productId,
            sequenceNumber,
            createdAt = at,
            quantity,
            reservationId,
            expiresAt
        )

    private fun pinned(sequenceNumber: Int, quantity: Int) =
        StockPinned(productId, sequenceNumber, createdAt = at, quantity, reservationId)

    private fun released(sequenceNumber: Int, quantity: Int) =
        StockReleased(
            productId,
            sequenceNumber,
            createdAt = at,
            quantity,
            reservationId,
            reason = ReleaseReason.REQUESTED
        )

    private fun committed(sequenceNumber: Int, quantity: Int) =
        StockCommitted(
            productId,
            sequenceNumber,
            createdAt = at,
            quantity,
            reservationId
        )

    // Version 2, with 10 on hand and 4 held for reservationId until expiresAt
    private fun partlyReservedItem() = InventoryItem.create(productId)
        .applyEvent(received(1, 10))
        .applyEvent(reserved(2, 4))

    private fun assertStock(item: InventoryItem, version: Int, onHand: Int, reserved: Int) {
        assertEquals(version, item.version)
        assertEquals(onHand, item.onHand)
        assertEquals(reserved, item.reserved)
        assertEquals(onHand - reserved, item.availableAt(at))
    }

    @Test
    fun testCreateHasNoStock() {
        assertStock(
            item = InventoryItem.create(productId),
            version = 0,
            onHand = 0,
            reserved = 0
        )
    }

    @Test
    fun testReceiveReturnsEventForNextVersion() {
        assertEquals(
            StockReceived(
                productId,
                sequenceNumber = 3,
                createdAt = at,
                quantity = 5
            ),
            partlyReservedItem().receive(5, at).unwrap()
        )
    }

    @Test
    fun testReceivingFirstStockReceivesItForAProductThatHasNeverHadAny() {
        assertEquals(
            StockReceived(productId, sequenceNumber = 1, createdAt = at, quantity = 5),
            InventoryItem.create(productId).receiveFirst(5, at).unwrap()
        )
    }

    @Test
    fun testReceivingFirstStockDoesNothingForAProductThatHasHadSome() {
        assertNull(partlyReservedItem().receiveFirst(5, at).unwrap())
    }

    @Test
    fun testReceiveRejectsQuantityBelowOne() {
        listOf(0, -1).forEach { quantity ->
            assertEquals(
                InvalidStockQuantity(quantity),
                partlyReservedItem().receive(quantity, at).getError()
            )
        }
    }

    @Test
    fun testReceiveRejectsMoreThanCanBeHeld() {
        assertEquals(
            StockLimitExceeded(productId, 10, Int.MAX_VALUE),
            partlyReservedItem().receive(Int.MAX_VALUE, at).getError()
        )
    }

    @Test
    fun testStockReceivedIncreasesOnHand() {
        assertStock(
            item = InventoryItem.create(productId).applyEvent(received(1, 10)),
            version = 1,
            onHand = 10,
            reserved = 0
        )
    }

    @Test
    fun testStockReservedIncreasesReserved() {
        assertStock(
            item = partlyReservedItem(),
            version = 2,
            onHand = 10,
            reserved = 4
        )
    }

    @Test
    fun testStockReleasedGivesBackTheWholeHold() {
        assertStock(
            item = partlyReservedItem().applyEvent(released(3, 4)),
            version = 3,
            onHand = 10,
            reserved = 0
        )
    }

    @Test
    fun testStockCommittedSellsThePinnedHold() {
        assertStock(
            item = partlyReservedItem().applyEvent(pinned(3, 4)).applyEvent(committed(4, 4)),
            version = 4,
            onHand = 6,
            reserved = 0
        )
    }

    @Test
    fun testCanReserveEverythingAvailable() {
        assertStock(
            item = partlyReservedItem().applyEvent(reserved(3, 6, ReservationId.random())),
            version = 3,
            onHand = 10,
            reserved = 10
        )
    }

    @Test
    fun testRejectsReservingMoreThanAvailable() {
        assertFailsWith<IllegalStateException> {
            partlyReservedItem().applyEvent(reserved(3, 7, ReservationId.random()))
        }
    }

    @Test
    fun testRejectsReservingWhenItWouldOverflow() {
        val item = InventoryItem.create(productId)
            .applyEvent(received(1, Int.MAX_VALUE))
            .applyEvent(reserved(2, Int.MAX_VALUE))

        assertFailsWith<IllegalStateException> {
            item.applyEvent(reserved(3, 1, ReservationId.random()))
        }
    }

    @Test
    fun testRejectsReleasingOtherThanWhatsHeld() {
        assertFailsWith<IllegalStateException> {
            partlyReservedItem().applyEvent(released(3, 5))
        }
    }

    @Test
    fun testRejectsSellingAHoldThatIsntPinned() {
        assertFailsWith<IllegalStateException> {
            partlyReservedItem().applyEvent(committed(3, 4))
        }
    }

    @Test
    fun testAHoldThatHasRunOutCountsAsAvailableBeforeItsReleased() {
        val item = partlyReservedItem()

        assertEquals(4, item.reserved)
        assertEquals(StockLevel(10, 0), item.stockAt(expiresAt))
        assertEquals(10, item.availableAt(expiresAt))
    }

    @Test
    fun testAPinnedHoldDoesntRunOut() {
        val item = partlyReservedItem().applyEvent(pinned(3, 4))

        assertEquals(6, item.availableAt(expiresAt + 1.minutes))
    }

    @Test
    fun testHoldingForTheSameReservationAgainDoesNothing() {
        assertEquals(null, partlyReservedItem().hold(reservationId, 4, expiresAt, at).unwrap())
    }

    @Test
    fun testHoldingMoreThanIsAvailableIsAShortage() {
        assertEquals(
            InsufficientStock(listOf(StockShortage(productId, 7, 6))),
            partlyReservedItem().hold(ReservationId.random(), 7, expiresAt, at).getError()
        )
    }

    @Test
    fun testAHoldThatHasRunOutCantBePinned() {
        assertEquals(
            ReservationClosed(ReservationStatus.Released(ReleaseReason.EXPIRED)),
            partlyReservedItem().pin(reservationId, expiresAt).getError()
        )
    }

    // Version 3, with 4 on hand, the first 4 held for reservationId until expiresAt, and the same 4
    // held for another reservation once that ran out
    private fun reheldItem() = InventoryItem.create(productId)
        .applyEvent(received(1, 4))
        .applyEvent(reserved(2, 4))
        .applyEvent(
            StockReserved(
                productId,
                sequenceNumber = 3,
                createdAt = expiresAt,
                quantity = 4,
                ReservationId.random(),
                expiresAt = expiresAt + 10.minutes
            )
        )

    @Test
    fun testAHoldThatHadRunOutByTheItemsLatestEventCantBePinnedWithAnEarlierTime() {
        assertEquals(
            ReservationClosed(ReservationStatus.Released(ReleaseReason.EXPIRED)),
            reheldItem().pin(reservationId, expiresAt - 1.minutes).getError()
        )
    }

    @Test
    fun testPinningStockThatAnotherHoldHasIsABug() {
        assertFailsWith<IllegalStateException> {
            reheldItem().applyEvent(StockPinned(productId, sequenceNumber = 4, createdAt = at, quantity = 4, reservationId))
        }
    }

    @Test
    fun testAPinWithAnEarlierTimeThanTheItemsLatestEventIsKeptIfNothingTookItsStock() {
        val item = partlyReservedItem()
            .applyEvent(received(3, 1).copy(createdAt = expiresAt))
            .applyEvent(StockPinned(productId, sequenceNumber = 4, createdAt = at, quantity = 4, reservationId))

        assertEquals(Hold(4, expiresAt, pinned = true), item.holds[reservationId])
        assertEquals(expiresAt, item.updatedAt)
    }

    @Test
    fun testReleasingOrSellingAHoldThatsGoneDoesNothing() {
        val other = ReservationId.random()

        assertEquals(null, partlyReservedItem().release(other, ReleaseReason.REQUESTED, at))
        assertEquals(null, partlyReservedItem().commit(other, at))
    }

    @Test
    fun testRejectsReceivingMoreThanCanBeHeld() {
        val item = InventoryItem.create(productId).applyEvent(received(1, Int.MAX_VALUE))

        assertFailsWith<IllegalStateException> {
            item.applyEvent(received(2, 1))
        }
    }

    @Test
    fun testRejectsQuantityBelowOne() {
        listOf(0, -1).forEach { quantity ->
            assertFailsWith<IllegalStateException> {
                partlyReservedItem().applyEvent(received(3, quantity))
            }
        }
    }

    @Test
    fun testRejectsUnexpectedSequenceNumber() {
        listOf(2, 4).forEach { sequenceNumber ->
            assertFailsWith<IllegalStateException> {
                partlyReservedItem().applyEvent(received(sequenceNumber, 1))
            }
        }
    }

    @Test
    fun testRemoveTakesFromOnHandAndLeavesReservedAlone() {
        val item = partlyReservedItem()

        val removed = item.remove(6, at).unwrap()

        assertEquals(
            StockRemoved(
                productId,
                sequenceNumber = 3,
                createdAt = at,
                quantity = 6
            ),
            removed
        )
        val updated = item.applyEvent(removed)
        assertEquals(4, updated.onHand)
        assertEquals(4, updated.reserved)
        assertEquals(0, updated.availableAt(at))
    }

    @Test
    fun testRemoveReportsInvalidQuantity() {
        assertEquals(InvalidStockQuantity(0), partlyReservedItem().remove(0, at).getError())
    }

    @Test
    fun testRemoveCannotTakeReservedStock() {
        assertEquals(
            InsufficientStock(listOf(StockShortage(productId, 7, 6))),
            partlyReservedItem().remove(7, at).getError()
        )
    }

    @Test
    fun testRemovingReservedStockInAnEventIsABug() {
        assertFailsWith<IllegalStateException> {
            partlyReservedItem().applyEvent(
                StockRemoved(
                    productId,
                    sequenceNumber = 3,
                    createdAt = at,
                    quantity = 7
                )
            )
        }
    }

    @Test
    fun testRejectsEventForAnotherProduct() {
        assertFailsWith<IllegalStateException> {
            partlyReservedItem().applyEvent(
                StockReceived(
                    productId = ProductId.random(),
                    sequenceNumber = 3,
                    createdAt = at,
                    quantity = 1
                )
            )
        }
    }

    @Test
    fun testRestockedStockComesBackOnHand() {
        val item = InventoryItem.create(productId).applyEvent(received(1, 5))

        val returned = item.applyEvent(item.returnStock(2, RestockId.random(), at).unwrap())

        assertEquals(7, returned.onHand)
    }

    @Test
    fun testRestockRejectsQuantityBelowOne() {
        assertEquals(
            InvalidStockQuantity(0),
            InventoryItem.create(productId).returnStock(0, RestockId.random(), at).getError()
        )
    }
}
