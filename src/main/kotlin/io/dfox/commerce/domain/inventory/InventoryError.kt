package io.dfox.commerce.domain.inventory

import kotlin.uuid.Uuid

sealed interface InventoryError

data class StockShortage(
    val productId: Uuid,
    val requested: Int,
    val available: Int
)

data class InvalidStockQuantity(val quantity: Int): InventoryError

data class StockLimitExceeded(
    val productId: Uuid,
    val onHand: Int,
    val received: Int
): InventoryError

data class InsufficientStock(val shortages: List<StockShortage>): InventoryError

data class ReservationNotFound(val reservationId: Uuid): InventoryError

/** The reservation has already been committed or released. */
data class ReservationClosed(val status: ReservationStatus): InventoryError

data class ReservationInProgress(val reservationId: Uuid): InventoryError

data class ActiveReservationExists(val existing: Reservation): InventoryError
