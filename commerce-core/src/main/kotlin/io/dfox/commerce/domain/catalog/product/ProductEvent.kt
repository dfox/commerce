package io.dfox.commerce.domain.catalog.product

import io.dfox.commerce.domain.catalog.published.Sku
import io.dfox.commerce.domain.catalog.published.ProductTranslations
import io.dfox.commerce.domain.catalog.published.ProductId
import kotlin.time.Instant
import io.dfox.commerce.domain.DomainEvent
import io.dfox.commerce.domain.Money

/** A change to one product. A product's sequence numbers start at 0, with [ProductCreated]. */
sealed interface ProductEvent : DomainEvent {
    val productId: ProductId
    val sequenceNumber: Int
    val createdAt: Instant
}

@ConsistentCopyVisibility
data class ProductCreated private constructor(
    override val productId: ProductId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    val sku: Sku,
    val translations: ProductTranslations,
    val attributes: ProductAttributes,
    val price: Money
): ProductEvent {
    constructor(
        productId: ProductId,
        createdAt: Instant,
        sku: Sku,
        translations: ProductTranslations,
        attributes: ProductAttributes,
        price: Money
    ): this(
        productId,
        sequenceNumber = 0,
        createdAt,
        sku,
        translations,
        attributes,
        price
    )
}

/** Holds the product's values after the change. A SKU can't change, so it isn't included. */
data class ProductUpdated(
    override val productId: ProductId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    val translations: ProductTranslations,
    val attributes: ProductAttributes,
    val price: Money
): ProductEvent
