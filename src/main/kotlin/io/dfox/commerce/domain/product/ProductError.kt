package io.dfox.commerce.domain.product


sealed interface ProductError
sealed interface ProductRepositoryError : ProductError

data class ProductAlreadyExists(val productId: ProductId): ProductRepositoryError

data class ProductNotFound(val productId: ProductId): ProductRepositoryError

data class DuplicateSku(val sku: String): ProductRepositoryError

data class ProductVersionConflict(
    val productId: ProductId,
    val currentVersion: Int,
    val sequenceNumber: Int
): ProductRepositoryError
