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

data class StockReserved(
    override val productId: ProductId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    override val quantity: Int,
    val reservationId: ReservationId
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

data class StockCommitted(
    override val productId: ProductId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    override val quantity: Int,
    val reservationId: ReservationId
): InventoryEvent
