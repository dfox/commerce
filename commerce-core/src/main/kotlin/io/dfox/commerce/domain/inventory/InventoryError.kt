package io.dfox.commerce.domain.inventory

import io.dfox.commerce.domain.inventory.published.RestockId
import io.dfox.commerce.domain.inventory.published.ReservationId
import io.dfox.commerce.domain.DomainError
import io.dfox.commerce.domain.catalog.published.ProductId


sealed interface InventoryError : DomainError

data class StockShortage(
    val productId: ProductId,
    val requested: Int,
    val available: Int
)

data class InvalidStockQuantity(val quantity: Int): InventoryError

data class StockLimitExceeded(
    val productId: ProductId,
    val onHand: Int,
    val received: Int
): InventoryError

data class InsufficientStock(val shortages: List<StockShortage>): InventoryError

/** The restock has already happened, which a repeated step can find */
data class StockAlreadyReturned(val restockId: RestockId): RestockRepositoryError

data class ReservationNotFound(val reservationId: ReservationId): ReservationRepositoryError

/** The reservation has already been committed or released. */
data class ReservationClosed(val status: ReservationStatus): InventoryError

/** The reservation is pinned, because its holder is buying it, so it can't be released */
data class ReservationBeingBought(val reservationId: ReservationId): InventoryError

/** The holder already has a reservation that's holding or held, and hasn't run out */
data class ActiveReservationExists(val existing: Reservation): ReservationRepositoryError

/** What saving a reservation can refuse */
sealed interface ReservationRepositoryError : InventoryError

data class ReservationAlreadyExists(val reservationId: ReservationId): ReservationRepositoryError

/** The reservation changed since [expected], when the command was handled */
data class ReservationVersionConflict(
    val reservationId: ReservationId,
    val expected: Int,
    val actual: Int
): ReservationRepositoryError

/** What recording a finished restock can refuse */
sealed interface RestockRepositoryError : InventoryError
