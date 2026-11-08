package io.dfox.commerce.domain.inventory

import io.dfox.commerce.domain.cart.CartId
import io.dfox.commerce.domain.product.ProductId
import kotlin.time.Instant
import io.dfox.commerce.domain.Money

enum class ReleaseReason {
    CANCELLED,
    EXPIRED,
    CART_CHANGED
}

sealed interface ReservationStatus {
    data object Active : ReservationStatus

    /**
     * Payment and the cart update are in progress, so the reservation can't expire. A payment that
     * doesn't go through makes it active again.
     */
    data object Completing : ReservationStatus

    data object Committed : ReservationStatus

    data class Released(val reason: ReleaseReason) : ReservationStatus
}

/** [unitPrice] is what the shopper pays, whatever happens to the product's price after this. */
data class ReservationLine(val productId: ProductId, val quantity: Int, val unitPrice: Money) {
    init {
        if (quantity < 1) {
            throw IllegalArgumentException("Invalid quantity: $quantity")
        }
    }

    val lineTotal: Money
        get() = unitPrice * quantity
}

/** Stock held, at fixed prices, for a checkout of the cart at [cartVersion]. */
data class Reservation(
    val id: ReservationId,
    val cartId: CartId,
    val cartVersion: Int,
    val lines: List<ReservationLine>,
    val expiresAt: Instant,
    val status: ReservationStatus = ReservationStatus.Active
) {
    init {
        if (lines.isEmpty()) {
            throw IllegalArgumentException("Reservation has no lines: $id")
        }
        if (lines.distinctBy { it.productId }.size != lines.size) {
            throw IllegalArgumentException("Reservation repeats a product: $id")
        }
    }

    val total: Money
        get() = lines.map { it.lineTotal }.reduce(Money::plus)

    /** Each product held, once, since no line repeats one */
    val productIds: Set<ProductId>
        get() = lines.map { it.productId }.toSet()

    fun isExpiredAt(at: Instant): Boolean =
        status == ReservationStatus.Active && at >= expiresAt
}
