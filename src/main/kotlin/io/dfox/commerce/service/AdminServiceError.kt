package io.dfox.commerce.service

import io.dfox.commerce.validation.ValidationError
import kotlin.uuid.Uuid

sealed interface AdminServiceError : ServiceError {
    /** Lists every problem, each tagged with its field, so that they can all be fixed at once. */
    data class InvalidProduct(val errors: List<ValidationError>): AdminServiceError

    data class DuplicateSku(val sku: String): AdminServiceError

    data class ProductChanged(val productId: Uuid): AdminServiceError

    data class ProductNotFound(val productId: Uuid): AdminServiceError

    data class InvalidQuantity(val quantity: Int): AdminServiceError

    data class StockLimitExceeded(val onHand: Int, val received: Int): AdminServiceError

    data class InsufficientStock(val shortages: List<ProductShortage>): AdminServiceError
}
