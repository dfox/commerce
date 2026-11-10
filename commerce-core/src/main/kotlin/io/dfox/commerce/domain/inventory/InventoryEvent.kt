package io.dfox.commerce.domain.inventory

import io.dfox.commerce.domain.inventory.published.RestockId
import io.dfox.commerce.domain.inventory.published.ReservationId
import io.dfox.commerce.domain.catalog.published.ProductId
import kotlin.time.Instant
import io.dfox.commerce.domain.DomainEvent

/** A change to one product's stock. A product's sequence numbers start at 1. */
sealed interface InventoryEvent : DomainEvent {
    val productId: ProductId
    val sequenceNumber: Int
    val createdAt: Instant
    val quantity: Int
}

data class StockReceived(
    override val productId: ProductId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    override val quantity: Int
): InventoryEvent

/** Stock left the business without being sold, such as a correction after a count. */
data class StockRemoved(
    override val productId: ProductId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    override val quantity: Int
): InventoryEvent

/**
 * [quantity] is held for [reservationId] until [expiresAt]. The product knows when its own hold
 * runs out, so the stock comes back on its own, even if nothing records the reservation's end.
 */
data class StockReserved(
    override val productId: ProductId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    override val quantity: Int,
    val reservationId: ReservationId,
    val expiresAt: Instant
): InventoryEvent

/** [quantity] came back under [restockId], such as from a customer's return, so it's back on hand */
data class StockReturned(
    override val productId: ProductId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    override val quantity: Int,
    val restockId: RestockId
): InventoryEvent

data class StockReleased(
    override val productId: ProductId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    override val quantity: Int,
    val reservationId: ReservationId,
    val reason: ReleaseReason
): InventoryEvent

/** The hold for [reservationId] stops expiring, because its holder is buying it */
data class StockPinned(
    override val productId: ProductId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    override val quantity: Int,
    val reservationId: ReservationId
): InventoryEvent

/** The hold for [reservationId] can expire again, such as after a payment that didn't go through */
data class StockUnpinned(
    override val productId: ProductId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    override val quantity: Int,
    val reservationId: ReservationId
): InventoryEvent

data class StockCommitted(
    override val productId: ProductId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    override val quantity: Int,
    val reservationId: ReservationId
): InventoryEvent
