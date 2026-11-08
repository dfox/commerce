package io.dfox.commerce.domain.product

import io.dfox.commerce.domain.DomainError


sealed interface ProductError : DomainError
sealed interface ProductRepositoryError : ProductError

data class ProductAlreadyExists(val productId: ProductId): ProductRepositoryError

data class ProductNotFound(val productId: ProductId): ProductRepositoryError

data class DuplicateSku(val sku: Sku): ProductRepositoryError

data class ProductVersionConflict(
    val productId: ProductId,
    val currentVersion: Int,
    val sequenceNumber: Int
): ProductRepositoryError
