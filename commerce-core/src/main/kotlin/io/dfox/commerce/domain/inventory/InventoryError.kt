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
data class StockAlreadyReturned(val restockId: RestockId): InventoryError

data class ReservationNotFound(val reservationId: ReservationId): InventoryError

/** The reservation has already been committed or released. */
data class ReservationClosed(val status: ReservationStatus): InventoryError

/** The reservation is pinned, because its holder is buying it, so it can't be released */
data class ReservationPinned(val reservationId: ReservationId): InventoryError

data class ActiveReservationExists(val existing: Reservation): InventoryError
