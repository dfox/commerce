package io.dfox.commerce.domain.product

import kotlin.uuid.Uuid

sealed interface ProductError
sealed interface ProductRepositoryError : ProductError

data class ProductAlreadyExists(val productId: Uuid): ProductRepositoryError

data class ProductNotFound(val productId: Uuid): ProductRepositoryError

data class DuplicateSku(val sku: String): ProductRepositoryError

data class ProductVersionConflict(
    val productId: Uuid,
    val currentVersion: Int,
    val sequenceNumber: Int
): ProductRepositoryError
