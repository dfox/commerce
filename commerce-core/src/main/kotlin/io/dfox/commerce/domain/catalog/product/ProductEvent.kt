package io.dfox.commerce.domain.catalog.product

import io.dfox.commerce.domain.catalog.family.ProductFamilyId
import io.dfox.commerce.domain.catalog.published.PhotoId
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
    val price: Money,
    val photos: List<PhotoId>
): ProductEvent {
    constructor(
        productId: ProductId,
        createdAt: Instant,
        sku: Sku,
        translations: ProductTranslations,
        attributes: ProductAttributes,
        price: Money,
        photos: List<PhotoId> = emptyList()
    ): this(
        productId,
        sequenceNumber = 0,
        createdAt,
        sku,
        translations,
        attributes,
        price,
        photos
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

/** [photoId] was added after the product's other photos */
data class ProductPhotoAdded(
    override val productId: ProductId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    val photoId: PhotoId
): ProductEvent

/** [photoId] no longer shows with the product, though its file is kept, for earlier versions */
data class ProductPhotoRemoved(
    override val productId: ProductId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    val photoId: PhotoId
): ProductEvent

/** The product's photos are now in the order of [photos], which holds every one of them */
data class ProductPhotosReordered(
    override val productId: ProductId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    val photos: List<PhotoId>
): ProductEvent

/** The product is in [familyId]. Holds all its attributes after the change, with the family's values for it. */
data class ProductJoinedFamily(
    override val productId: ProductId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    val familyId: ProductFamilyId,
    val attributes: ProductAttributes
): ProductEvent
