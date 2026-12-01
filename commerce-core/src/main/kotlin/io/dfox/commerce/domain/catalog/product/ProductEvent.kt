package io.dfox.commerce.domain.catalog.product

import io.dfox.commerce.domain.catalog.family.ProductFamilyId
import io.dfox.commerce.domain.catalog.published.PhotoId
import io.dfox.commerce.domain.catalog.published.Sku
import io.dfox.commerce.domain.catalog.published.ProductTranslations
import io.dfox.commerce.domain.catalog.published.ProductId
import kotlin.time.Instant
import io.dfox.commerce.domain.DomainEvent
import io.dfox.commerce.domain.Money

/** Something that happened to a product */
sealed interface ProductEvent : DomainEvent {
    /** The product it happened to */
    val productId: ProductId

    /** Where it comes in the product's events, starting at 0 for its creation */
    val sequenceNumber: Int

    /** When it happened */
    val createdAt: Instant
}

/**
 * A product was made.
 *
 * @property sku the code the shop knows it by
 * @property translations its name and description in each language
 * @property attributes its values for each attribute
 * @property price what it costs
 * @property photos photos it was made with, though nothing gives any, and they aren't saved or
 * applied, so photos are added afterwards with [ProductPhotoAdded]
 */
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
    /**
     * Makes the event, which is always a product's first.
     *
     * @param productId the new product's ID
     * @param createdAt when it was made
     * @param sku its SKU
     * @param translations its text
     * @param attributes its values for each attribute
     * @param price what it costs
     * @param photos photos it was made with, which aren't saved or applied
     */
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

/**
 * A product's text, attributes or price changed. A SKU can't change, so it isn't included.
 *
 * @property translations its text after the change
 * @property attributes its attributes after the change
 * @property price its price after the change
 */
data class ProductUpdated(
    override val productId: ProductId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    val translations: ProductTranslations,
    val attributes: ProductAttributes,
    val price: Money
): ProductEvent

/**
 * A photo shows after the product's other photos.
 *
 * @property photoId the photo
 */
data class ProductPhotoAdded(
    override val productId: ProductId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    val photoId: PhotoId
): ProductEvent

/**
 * A photo no longer shows with the product, though its file is kept, for earlier versions.
 *
 * @property photoId the photo
 */
data class ProductPhotoRemoved(
    override val productId: ProductId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    val photoId: PhotoId
): ProductEvent

/**
 * The product's photos were put in a new order.
 *
 * @property photos every one of them, in their new order
 */
data class ProductPhotosReordered(
    override val productId: ProductId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    val photos: List<PhotoId>
): ProductEvent

/**
 * The product joined a family, which it stays in.
 *
 * @property familyId the family
 * @property attributes all its attributes after the change, with the family's values for it
 */
data class ProductJoinedFamily(
    override val productId: ProductId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    val familyId: ProductFamilyId,
    val attributes: ProductAttributes
): ProductEvent
