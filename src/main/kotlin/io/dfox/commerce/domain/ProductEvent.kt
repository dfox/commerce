package io.dfox.commerce.domain

import kotlin.time.Instant
import kotlin.uuid.Uuid

/** A change to one product. A product's sequence numbers start at 0, with [ProductCreated]. */
sealed interface ProductEvent : Event {
    val productId: Uuid
    val sequenceNumber: Int
    val createdAt: Instant
}

@ConsistentCopyVisibility
data class ProductCreated private constructor(
    override val productId: Uuid,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    val sku: String,
    val name: String,
    val description: String,
    val price: Money
): ProductEvent {
    constructor(
        productId: Uuid,
        createdAt: Instant,
        sku: String,
        name: String,
        description: String,
        price: Money
    ): this(productId, 0, createdAt, sku, name, description, price)
}

/** Holds the product's values after the change. A SKU can't change, so it isn't included. */
data class ProductUpdated(
    override val productId: Uuid,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    val name: String,
    val description: String,
    val price: Money
): ProductEvent

sealed interface ProductError

enum class ProductProblem {
    INVALID_SKU,
    INVALID_NAME,
    INVALID_DESCRIPTION,
    INVALID_PRICE
}

/** Lists every problem, so that they can all be fixed at once. */
data class InvalidProduct(val problems: List<ProductProblem>): ProductError

sealed interface ProductRepositoryError : ProductError

data class ProductAlreadyExists(val productId: Uuid): ProductRepositoryError

data class ProductNotFound(val productId: Uuid): ProductRepositoryError

data class DuplicateSku(val sku: String): ProductRepositoryError

data class ProductVersionConflict(
    val productId: Uuid,
    val currentVersion: Int,
    val sequenceNumber: Int
): ProductRepositoryError
