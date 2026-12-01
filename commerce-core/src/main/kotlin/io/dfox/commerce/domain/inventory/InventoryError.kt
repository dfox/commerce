package io.dfox.commerce.domain.inventory

import io.dfox.commerce.domain.inventory.published.RestockId
import io.dfox.commerce.domain.inventory.published.ReservationId
import io.dfox.commerce.domain.DomainError
import io.dfox.commerce.domain.catalog.published.ProductId


/** Why stock or a reservation refused a change */
sealed interface InventoryError : DomainError

/**
 * A product without enough available stock for what was asked.
 *
 * @property productId the product
 * @property requested how many were asked for
 * @property available how many are available
 */
data class StockShortage(
    val productId: ProductId,
    val requested: Int,
    val available: Int
)

/**
 * A quantity of stock must be at least one.
 *
 * @property quantity the quantity asked for
 */
data class InvalidStockQuantity(val quantity: Int): InventoryError

/**
 * Receiving the stock would take a product past the most it can count.
 *
 * @property productId the product
 * @property onHand how many it has
 * @property received how many more were to come in
 */
data class StockLimitExceeded(
    val productId: ProductId,
    val onHand: Int,
    val received: Int
): InventoryError

/**
 * There isn't enough stock for what was asked.
 *
 * @property shortages each product that's short
 */
data class InsufficientStock(val shortages: List<StockShortage>): InventoryError

/**
 * The restock has already happened, which a repeated step can find.
 *
 * @property restockId the restock
 */
data class StockAlreadyReturned(val restockId: RestockId): RestockRepositoryError

/**
 * The reservation doesn't exist.
 *
 * @property reservationId the reservation's ID
 */
data class ReservationNotFound(val reservationId: ReservationId): ReservationRepositoryError

/**
 * The reservation can't change, since it has already been committed or released, or its time ran
 * out.
 *
 * @property status how it ended
 */
data class ReservationClosed(val status: ReservationStatus): InventoryError

/**
 * The reservation is pinned, because its holder is buying it, so it can't be released.
 *
 * @property reservationId the reservation's ID
 */
data class ReservationBeingBought(val reservationId: ReservationId): InventoryError

/**
 * The holder already has a reservation that's holding or held, and hasn't run out.
 *
 * @property existing that reservation
 */
data class ActiveReservationExists(val existing: Reservation): ReservationRepositoryError

/** Why a [ReservationRepository] couldn't save a reservation's event */
sealed interface ReservationRepositoryError : InventoryError

/**
 * A new reservation's ID was already taken.
 *
 * @property reservationId the ID
 */
data class ReservationAlreadyExists(val reservationId: ReservationId): ReservationRepositoryError

/**
 * Another change to the reservation was saved first, so the event doesn't follow on from it.
 *
 * @property reservationId the reservation's ID
 * @property currentVersion the version the reservation is at now
 * @property sequenceNumber the event's sequence number, which doesn't follow [currentVersion]
 */
data class ReservationVersionConflict(
    val reservationId: ReservationId,
    val currentVersion: Int,
    val sequenceNumber: Int
): ReservationRepositoryError

/** Why a [RestockRepository] couldn't record a finished restock */
sealed interface RestockRepositoryError : InventoryError
