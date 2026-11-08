package io.dfox.commerce.domain.inventory

import kotlin.time.Instant
import kotlin.uuid.Uuid
import io.dfox.commerce.domain.Event

/** A change to one product's stock. A product's sequence numbers start at 1. */
sealed interface InventoryEvent : Event {
    val productId: Uuid
    val sequenceNumber: Int
    val createdAt: Instant
    val quantity: Int
}

data class StockReceived(
    override val productId: Uuid,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    override val quantity: Int
): InventoryEvent

/** Stock left the business without being sold, such as a correction after a count. */
data class StockRemoved(
    override val productId: Uuid,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    override val quantity: Int
): InventoryEvent

data class StockReserved(
    override val productId: Uuid,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    override val quantity: Int,
    val reservationId: Uuid
): InventoryEvent

data class StockReleased(
    override val productId: Uuid,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    override val quantity: Int,
    val reservationId: Uuid,
    val reason: ReleaseReason
): InventoryEvent

data class StockCommitted(
    override val productId: Uuid,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    override val quantity: Int,
    val reservationId: Uuid
): InventoryEvent
