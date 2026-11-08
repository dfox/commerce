package io.dfox.commerce.service.admin

import io.dfox.commerce.domain.product.ProductId
import io.dfox.commerce.domain.product.Sku
import io.dfox.commerce.validation.ValidationError
import io.dfox.commerce.service.ProductShortage
import io.dfox.commerce.service.ServiceError

sealed interface AdminServiceError : ServiceError {
    /** Lists every problem, each tagged with its field, so that they can all be fixed at once. */
    data class InvalidProduct(val errors: List<ValidationError>): AdminServiceError

    data class DuplicateSku(val sku: Sku): AdminServiceError

    data class ProductChanged(val productId: ProductId): AdminServiceError

    data class ProductNotFound(val productId: ProductId): AdminServiceError

    data class InvalidQuantity(val quantity: Int): AdminServiceError

    data class StockLimitExceeded(val onHand: Int, val received: Int): AdminServiceError

    data class InsufficientStock(val shortages: List<ProductShortage>): AdminServiceError
}
