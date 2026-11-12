package io.dfox.commerce.domain.catalog.product

import io.dfox.commerce.domain.catalog.published.Sku
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.DomainError


sealed interface ProductError : DomainError
sealed interface ProductRepositoryError : ProductError

data class ProductAlreadyExists(val productId: ProductId): ProductRepositoryError

data class ProductNotFound(val productId: ProductId): ProductRepositoryError

data class DuplicateSku(val sku: Sku): ProductRepositoryError

/** Another change was saved first, so the product is at [currentVersion], which an event numbered [sequenceNumber] doesn't follow */
data class ProductVersionConflict(
    val productId: ProductId,
    val currentVersion: Int,
    val sequenceNumber: Int
): ProductRepositoryError
