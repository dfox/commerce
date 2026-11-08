package io.dfox.commerce.domain.inventory

import io.dfox.commerce.domain.product.ProductId
import com.github.michaelbull.result.getError
import com.github.michaelbull.result.unwrap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Instant

class InventoryItemTest {

    private val productId = ProductId.random()
    private val reservationId = ReservationId.random()
    private val at = Instant.parse("2026-01-01T12:00:00Z")

    private fun received(sequenceNumber: Int, quantity: Int) =
        StockReceived(productId, sequenceNumber, at, quantity)

    private fun reserved(sequenceNumber: Int, quantity: Int) =
        StockReserved(productId, sequenceNumber, at, quantity, reservationId)

    private fun released(sequenceNumber: Int, quantity: Int) =
        StockReleased(productId, sequenceNumber, at, quantity, reservationId, ReleaseReason.CANCELLED)

    private fun committed(sequenceNumber: Int, quantity: Int) =
        StockCommitted(productId, sequenceNumber, at, quantity, reservationId)

    // Version 2, with 10 on hand and 4 reserved
    private fun partlyReservedItem() = InventoryItem.create(productId)
        .applyEvent(received(1, 10))
        .applyEvent(reserved(2, 4))

    private fun assertStock(item: InventoryItem, version: Int, onHand: Int, reserved: Int) {
        assertEquals(version, item.version)
        assertEquals(onHand, item.onHand)
        assertEquals(reserved, item.reserved)
        assertEquals(onHand - reserved, item.available)
    }

    @Test
    fun testCreateHasNoStock() {
        assertStock(InventoryItem.create(productId), 0, 0, 0)
    }

    @Test
    fun testReceiveReturnsEventForNextVersion() {
        assertEquals(StockReceived(productId, 3, at, 5), partlyReservedItem().receive(5, at).unwrap())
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
        assertStock(InventoryItem.create(productId).applyEvent(received(1, 10)), 1, 10, 0)
    }

    @Test
    fun testStockReservedIncreasesReserved() {
        assertStock(partlyReservedItem(), 2, 10, 4)
    }

    @Test
    fun testStockReleasedDecreasesReserved() {
        assertStock(partlyReservedItem().applyEvent(released(3, 3)), 3, 10, 1)
    }

    @Test
    fun testStockCommittedDecreasesOnHandAndReserved() {
        assertStock(partlyReservedItem().applyEvent(committed(3, 3)), 3, 7, 1)
    }

    @Test
    fun testCanReserveEverythingAvailable() {
        assertStock(partlyReservedItem().applyEvent(reserved(3, 6)), 3, 10, 10)
    }

    @Test
    fun testRejectsReservingMoreThanAvailable() {
        assertFailsWith<IllegalStateException> {
            partlyReservedItem().applyEvent(reserved(3, 7))
        }
    }

    @Test
    fun testRejectsReservingWhenItWouldOverflow() {
        val item = InventoryItem.create(productId)
            .applyEvent(received(1, Int.MAX_VALUE))
            .applyEvent(reserved(2, Int.MAX_VALUE))

        assertFailsWith<IllegalStateException> {
            item.applyEvent(reserved(3, 1))
        }
    }

    @Test
    fun testRejectsReleasingMoreThanReserved() {
        assertFailsWith<IllegalStateException> {
            partlyReservedItem().applyEvent(released(3, 5))
        }
    }

    @Test
    fun testRejectsCommittingMoreThanReserved() {
        assertFailsWith<IllegalStateException> {
            partlyReservedItem().applyEvent(committed(3, 5))
        }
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

        assertEquals(StockRemoved(productId, 3, at, 6), removed)
        val updated = item.applyEvent(removed)
        assertEquals(4, updated.onHand)
        assertEquals(4, updated.reserved)
        assertEquals(0, updated.available)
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
            partlyReservedItem().applyEvent(StockRemoved(productId, 3, at, 7))
        }
    }

    @Test
    fun testRejectsEventForAnotherProduct() {
        assertFailsWith<IllegalStateException> {
            partlyReservedItem().applyEvent(StockReceived(ProductId.random(), 3, at, 1))
        }
    }
}
