package io.dfox.commerce.service

import io.dfox.commerce.domain.ProductProblem
import kotlin.uuid.Uuid

sealed interface AdminServiceError : ServiceError

data class InvalidProduct(val problems: List<ProductProblem>): AdminServiceError

data class DuplicateSku(val sku: String): AdminServiceError

/** The product changed after the caller read it, so their change might undo someone else's. */
data class ProductChanged(val productId: Uuid): AdminServiceError

data class StockLimitExceeded(val onHand: Int, val received: Int): AdminServiceError
