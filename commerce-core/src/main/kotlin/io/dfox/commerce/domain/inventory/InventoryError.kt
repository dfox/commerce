package io.dfox.commerce.domain.inventory

import io.dfox.commerce.domain.DomainError
import io.dfox.commerce.domain.product.ProductId
import io.dfox.commerce.domain.order.ReturnId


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

/** The return's stock has already come back, which a repeated step can find */
data class StockAlreadyReturned(val returnId: ReturnId): InventoryError

data class ReservationNotFound(val reservationId: ReservationId): InventoryError

/** The reservation has already been committed or released. */
data class ReservationClosed(val status: ReservationStatus): InventoryError

data class ReservationInProgress(val reservationId: ReservationId): InventoryError

data class ActiveReservationExists(val existing: Reservation): InventoryError
