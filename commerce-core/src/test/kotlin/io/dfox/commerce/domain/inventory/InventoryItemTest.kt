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
    fun `create has no stock`() {
        assertStock(
            item = InventoryItem.create(productId),
            version = 0,
            onHand = 0,
            reserved = 0
        )
    }

    @Test
    fun `receive returns event for next version`() {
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
    fun `receiving first stock receives it for a product that has never had any`() {
        assertEquals(
            StockReceived(productId, sequenceNumber = 1, createdAt = at, quantity = 5),
            InventoryItem.create(productId).receiveFirst(5, at).unwrap()
        )
    }

    @Test
    fun `receiving first stock does nothing for a product that has had some`() {
        assertNull(partlyReservedItem().receiveFirst(5, at).unwrap())
    }

    @Test
    fun `receive rejects quantity below one`() {
        listOf(0, -1).forEach { quantity ->
            assertEquals(
                InvalidStockQuantity(quantity),
                partlyReservedItem().receive(quantity, at).getError()
            )
        }
    }

    @Test
    fun `receive rejects more than can be held`() {
        assertEquals(
            StockLimitExceeded(productId, 10, Int.MAX_VALUE),
            partlyReservedItem().receive(Int.MAX_VALUE, at).getError()
        )
    }

    @Test
    fun `stock received increases on hand`() {
        assertStock(
            item = InventoryItem.create(productId).applyEvent(received(1, 10)),
            version = 1,
            onHand = 10,
            reserved = 0
        )
    }

    @Test
    fun `stock reserved increases reserved`() {
        assertStock(
            item = partlyReservedItem(),
            version = 2,
            onHand = 10,
            reserved = 4
        )
    }

    @Test
    fun `stock released gives back the whole hold`() {
        assertStock(
            item = partlyReservedItem().applyEvent(released(3, 4)),
            version = 3,
            onHand = 10,
            reserved = 0
        )
    }

    @Test
    fun `stock committed sells the pinned hold`() {
        assertStock(
            item = partlyReservedItem().applyEvent(pinned(3, 4)).applyEvent(committed(4, 4)),
            version = 4,
            onHand = 6,
            reserved = 0
        )
    }

    @Test
    fun `can reserve everything available`() {
        assertStock(
            item = partlyReservedItem().applyEvent(reserved(3, 6, ReservationId.random())),
            version = 3,
            onHand = 10,
            reserved = 10
        )
    }

    @Test
    fun `rejects reserving more than available`() {
        assertFailsWith<IllegalStateException> {
            partlyReservedItem().applyEvent(reserved(3, 7, ReservationId.random()))
        }
    }

    @Test
    fun `rejects reserving when it would overflow`() {
        val item = InventoryItem.create(productId)
            .applyEvent(received(1, Int.MAX_VALUE))
            .applyEvent(reserved(2, Int.MAX_VALUE))

        assertFailsWith<IllegalStateException> {
            item.applyEvent(reserved(3, 1, ReservationId.random()))
        }
    }

    @Test
    fun `rejects releasing other than what's held`() {
        assertFailsWith<IllegalStateException> {
            partlyReservedItem().applyEvent(released(3, 5))
        }
    }

    @Test
    fun `rejects selling a hold that isn't pinned`() {
        assertFailsWith<IllegalStateException> {
            partlyReservedItem().applyEvent(committed(3, 4))
        }
    }

    @Test
    fun `a hold that has run out counts as available before it's released`() {
        val item = partlyReservedItem()

        assertEquals(4, item.reserved)
        assertEquals(StockLevel(10, 0), item.stockAt(expiresAt))
        assertEquals(10, item.availableAt(expiresAt))
    }

    @Test
    fun `a pinned hold doesn't run out`() {
        val item = partlyReservedItem().applyEvent(pinned(3, 4))

        assertEquals(6, item.availableAt(expiresAt + 1.minutes))
    }

    @Test
    fun `holding for the same reservation again does nothing`() {
        assertEquals(null, partlyReservedItem().hold(reservationId, 4, expiresAt, at).unwrap())
    }

    @Test
    fun `holding more than is available is a shortage`() {
        assertEquals(
            InsufficientStock(listOf(StockShortage(productId, 7, 6))),
            partlyReservedItem().hold(ReservationId.random(), 7, expiresAt, at).getError()
        )
    }

    @Test
    fun `a hold that has run out can't be pinned`() {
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
    fun `a hold that had run out by the items latest event can't be pinned with an earlier time`() {
        assertEquals(
            ReservationClosed(ReservationStatus.Released(ReleaseReason.EXPIRED)),
            reheldItem().pin(reservationId, expiresAt - 1.minutes).getError()
        )
    }

    @Test
    fun `pinning stock that another hold has is a bug`() {
        assertFailsWith<IllegalStateException> {
            reheldItem().applyEvent(StockPinned(productId, sequenceNumber = 4, createdAt = at, quantity = 4, reservationId))
        }
    }

    @Test
    fun `a pin with an earlier time than the items latest event is kept if nothing took its stock`() {
        val item = partlyReservedItem()
            .applyEvent(received(3, 1).copy(createdAt = expiresAt))
            .applyEvent(StockPinned(productId, sequenceNumber = 4, createdAt = at, quantity = 4, reservationId))

        assertEquals(Hold(4, expiresAt, pinned = true), item.holds[reservationId])
        assertEquals(expiresAt, item.updatedAt)
    }

    @Test
    fun `releasing or selling a hold that's gone does nothing`() {
        val other = ReservationId.random()

        assertEquals(null, partlyReservedItem().release(other, ReleaseReason.REQUESTED, at))
        assertEquals(null, partlyReservedItem().commit(other, at))
    }

    @Test
    fun `rejects receiving more than can be held`() {
        val item = InventoryItem.create(productId).applyEvent(received(1, Int.MAX_VALUE))

        assertFailsWith<IllegalStateException> {
            item.applyEvent(received(2, 1))
        }
    }

    @Test
    fun `rejects quantity below one`() {
        listOf(0, -1).forEach { quantity ->
            assertFailsWith<IllegalStateException> {
                partlyReservedItem().applyEvent(received(3, quantity))
            }
        }
    }

    @Test
    fun `rejects unexpected sequence number`() {
        listOf(2, 4).forEach { sequenceNumber ->
            assertFailsWith<IllegalStateException> {
                partlyReservedItem().applyEvent(received(sequenceNumber, 1))
            }
        }
    }

    @Test
    fun `remove takes from on hand and leaves reserved alone`() {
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
    fun `remove reports invalid quantity`() {
        assertEquals(InvalidStockQuantity(0), partlyReservedItem().remove(0, at).getError())
    }

    @Test
    fun `remove cannot take reserved stock`() {
        assertEquals(
            InsufficientStock(listOf(StockShortage(productId, 7, 6))),
            partlyReservedItem().remove(7, at).getError()
        )
    }

    @Test
    fun `removing reserved stock in an event is a bug`() {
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
    fun `rejects event for another product`() {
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
    fun `restocked stock comes back on hand`() {
        val item = InventoryItem.create(productId).applyEvent(received(1, 5))

        val returned = item.applyEvent(item.returnStock(2, RestockId.random(), at).unwrap())

        assertEquals(7, returned.onHand)
    }

    @Test
    fun `restock rejects quantity below one`() {
        assertEquals(
            InvalidStockQuantity(0),
            InventoryItem.create(productId).returnStock(0, RestockId.random(), at).getError()
        )
    }

    @Test
    fun `a hold must hold at least one`() {
        assertFailsWith<IllegalArgumentException> { Hold(0, expiresAt) }
    }

    @Test
    fun `restoring a negative version or negative stock is a bug`() {
        assertFailsWith<IllegalArgumentException> {
            InventoryItem.restore(productId, version = -1, onHand = 0, holds = emptyMap(), updatedAt = null)
        }
        assertFailsWith<IllegalArgumentException> {
            InventoryItem.restore(productId, version = 0, onHand = -1, holds = emptyMap(), updatedAt = null)
        }
    }

    @Test
    fun `restock rejects more than can be held`() {
        val item = InventoryItem.create(productId).applyEvent(received(1, Int.MAX_VALUE))

        assertEquals(
            StockLimitExceeded(productId, Int.MAX_VALUE, 1),
            item.returnStock(1, RestockId.random(), at).getError()
        )
    }

    @Test
    fun `returning more stock than can be held in an event is a bug`() {
        val item = InventoryItem.create(productId).applyEvent(received(1, Int.MAX_VALUE))

        assertFailsWith<IllegalStateException> {
            item.applyEvent(StockReturned(productId, sequenceNumber = 2, createdAt = at, quantity = 1, RestockId.random()))
        }
    }

    @Test
    fun `holding rejects quantity below one`() {
        assertEquals(InvalidStockQuantity(0), partlyReservedItem().hold(ReservationId.random(), 0, expiresAt, at).getError())
    }

    @Test
    fun `holding for a reservation that already holds in an event is a bug`() {
        assertFailsWith<IllegalStateException> { partlyReservedItem().applyEvent(reserved(3, 1)) }
    }

    @Test
    fun `selling a hold that isn't pinned is a bug`() {
        assertFailsWith<IllegalStateException> { partlyReservedItem().commit(reservationId, at) }
    }

    @Test
    fun `releasing a hold that isn't there is a bug`() {
        assertFailsWith<IllegalStateException> {
            InventoryItem.create(productId).applyEvent(received(1, 10)).applyEvent(released(2, 4))
        }
    }
}
