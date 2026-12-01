package io.dfox.commerce.domain.inventory

import io.dfox.commerce.domain.inventory.published.RestockId
import io.dfox.commerce.domain.inventory.published.ReservationId
import io.dfox.commerce.domain.catalog.published.ProductId
import kotlin.time.Instant
import io.dfox.commerce.domain.DomainEvent

/**
 * Something that happened to a product's stock. Stock has no creation event, since a product that
 * never had stock has none, so a product's stock events start at 1.
 */
sealed interface InventoryEvent : DomainEvent {
    /** The product */
    val productId: ProductId

    /** Where it comes in the product's stock events, starting at 1 */
    val sequenceNumber: Int

    /** When it happened */
    val createdAt: Instant

    /** How many it was about */
    val quantity: Int
}

/** Stock arrived, such as a delivery */
data class StockReceived(
    override val productId: ProductId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    override val quantity: Int
): InventoryEvent

/** Stock left the business without being sold, such as a correction after a count */
data class StockRemoved(
    override val productId: ProductId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    override val quantity: Int
): InventoryEvent

/**
 * Stock is held for a reservation. The product knows when its own hold runs out, so the stock comes
 * back on its own, even if nothing records the reservation's end.
 *
 * @property reservationId the reservation
 * @property expiresAt when the hold runs out
 */
data class StockReserved(
    override val productId: ProductId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    override val quantity: Int,
    val reservationId: ReservationId,
    val expiresAt: Instant
): InventoryEvent

/**
 * Stock came back, such as from a customer's return, so it's back on hand.
 *
 * @property restockId the name it came back under, so it can't come back twice
 */
data class StockReturned(
    override val productId: ProductId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    override val quantity: Int,
    val restockId: RestockId
): InventoryEvent

/**
 * A reservation's hold was given back.
 *
 * @property reservationId the reservation
 * @property reason why
 */
data class StockReleased(
    override val productId: ProductId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    override val quantity: Int,
    val reservationId: ReservationId,
    val reason: ReleaseReason
): InventoryEvent

/**
 * A reservation's hold stops running out, because its holder is buying it.
 *
 * @property reservationId the reservation
 */
data class StockPinned(
    override val productId: ProductId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    override val quantity: Int,
    val reservationId: ReservationId
): InventoryEvent

/**
 * A reservation's hold can run out again, such as after a payment that didn't go through.
 *
 * @property reservationId the reservation
 */
data class StockUnpinned(
    override val productId: ProductId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    override val quantity: Int,
    val reservationId: ReservationId
): InventoryEvent

/**
 * A reservation's pinned hold was sold, so its stock has left.
 *
 * @property reservationId the reservation
 */
data class StockCommitted(
    override val productId: ProductId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    override val quantity: Int,
    val reservationId: ReservationId
): InventoryEvent
