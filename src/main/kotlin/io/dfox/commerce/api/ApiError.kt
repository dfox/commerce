package io.dfox.commerce.api

import kotlin.uuid.Uuid

/**
 * A failure the client can explain to the user. The client owns the wording, so this holds only
 * a stable [code] and the values needed to fill in the message.
 */
sealed class ApiError(val code: String) {
    data class InvalidQuantity(val quantity: Int): ApiError("INVALID_QUANTITY")

    data class QuantityLimitExceeded(
        val existingQuantity: Int,
        val requestedQuantity: Int
    ): ApiError("QUANTITY_LIMIT_EXCEEDED")

    data class InsufficientStock(val shortages: List<Shortage>): ApiError("INSUFFICIENT_STOCK")

    data object CartChanged: ApiError("CART_CHANGED")

    data object CartEmpty: ApiError("CART_EMPTY")

    data object CheckoutInProgress: ApiError("CHECKOUT_IN_PROGRESS")

    data object CheckoutCompleted: ApiError("CHECKOUT_COMPLETED")

    data object CheckoutCancelled: ApiError("CHECKOUT_CANCELLED")

    data object CheckoutExpired: ApiError("CHECKOUT_EXPIRED")

    /** Each of [problems] is the name of a domain ProductProblem. */
    data class InvalidProduct(val problems: List<String>): ApiError("INVALID_PRODUCT")

    data class DuplicateSku(val sku: String): ApiError("DUPLICATE_SKU")

    data object ProductChanged: ApiError("PRODUCT_CHANGED")

    data class StockLimitExceeded(val onHand: Int, val received: Int): ApiError("STOCK_LIMIT_EXCEEDED")

    data class Shortage(
        val productId: Uuid,
        val name: String,
        val available: Int
    )
}
