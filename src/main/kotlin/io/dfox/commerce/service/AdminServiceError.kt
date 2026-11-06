package io.dfox.commerce.service

import io.dfox.commerce.domain.ProductProblem
import kotlin.uuid.Uuid

sealed interface AdminServiceError : ServiceError {
    data class InvalidProduct(val problems: List<ProductProblem>): AdminServiceError

    data class DuplicateSku(val sku: String): AdminServiceError

    data class ProductChanged(val productId: Uuid): AdminServiceError

    data class ProductNotFound(val productId: Uuid): AdminServiceError

    data class InvalidQuantity(val quantity: Int): AdminServiceError

    data class StockLimitExceeded(val onHand: Int, val received: Int): AdminServiceError

    data class InsufficientStock(val shortages: List<ProductShortage>): AdminServiceError
}
