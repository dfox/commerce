package io.dfox.commerce.domain.catalog.product

import io.dfox.commerce.domain.catalog.published.PhotoId
import io.dfox.commerce.domain.catalog.published.Sku
import io.dfox.commerce.domain.catalog.published.ProductTranslations
import io.dfox.commerce.domain.catalog.published.ProductTextInput
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.catalog.attribute.AttributeId
import io.dfox.commerce.domain.catalog.family.ProductFamilyId
import io.dfox.commerce.domain.catalog.family.VariantValues
import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import io.dfox.commerce.domain.Money.Companion.USD
import io.dfox.commerce.validation.*
import java.math.BigDecimal
import kotlin.time.Instant
import io.dfox.commerce.domain.Money

/**
 * A product the shop sells. Each colour or size of something is a product of its own, with its own
 * SKU, price and stock, which a [ProductFamily][io.dfox.commerce.domain.catalog.family.ProductFamily]
 * shows as one. Products are never deleted.
 *
 * @property id the product's ID
 * @property version the sequence number of its latest event
 * @property sku the code the shop knows it by, which can't change
 * @property translations its name and description in each language
 * @property attributes its values for each attribute it has
 * @property price what it costs
 * @property photos its photos, in the order they show, the first being its main photo
 * @property familyId the family it joined, or null if it's sold on its own
 */
@ConsistentCopyVisibility
data class Product private constructor(
    val id: ProductId,
    val version: Int,
    val sku: Sku,
    val translations: ProductTranslations,
    val attributes: ProductAttributes,
    val price: Money,
    val photos: List<PhotoId>,
    val familyId: ProductFamilyId?
) {
    init {
        if (photos.size > MAX_PHOTOS || photos.toSet().size != photos.size) {
            throw IllegalArgumentException("Invalid photos: $photos")
        }
    }

    /** Its name in the default language, for whatever isn't showing it to someone */
    val name: String
        get() = translations.defaultText().name

    /** Its description in the default language, for whatever isn't showing it to someone */
    val description: String
        get() = translations.defaultText().description

    /** Makes products, from their events or from what a store kept */
    companion object {
        /** The most characters a name may have */
        const val MAX_NAME_LENGTH = 200

        /** The most characters a description may have */
        const val MAX_DESCRIPTION_LENGTH = 2000

        /** The most photos a product can have */
        const val MAX_PHOTOS = 8

        /**
         * Makes a new product from input, reporting every problem at once.
         *
         * @param id the product's ID, which [ProductRepository.newId] chooses
         * @param sku the code the shop knows it by
         * @param texts its name and description for each language tag
         * @param attributes its values for each attribute it has
         * @param price what it costs, in dollars
         * @param createdAt when it was made
         * @param photos photos to make it with, though nothing gives any, and [applyCreate] doesn't
         * apply them, so photos are added afterwards
         * @return the event that makes it, or every [ValidationError] found, each under its field
         */
        fun create(
            id: ProductId,
            sku: String,
            texts: Map<String, ProductTextInput>,
            attributes: Map<AttributeId, List<String>>,
            price: BigDecimal,
            createdAt: Instant,
            photos: List<PhotoId> = emptyList()
        ): Result<ProductCreated, List<ValidationError>> =
            collect(
                field(Product::sku, Sku.of(sku)),
                field(Product::translations, ProductTranslations.parse(texts).asOneError()),
                field(Product::attributes, ProductAttributes.parse(attributes).asOneError()),
                field(Product::price, Money.of(price, USD)),
                Ok(photos)
            ) { validSku, translations, validAttributes, money, photos  ->
                ProductCreated(
                    productId = id,
                    createdAt,
                    sku = validSku,
                    translations,
                    attributes = validAttributes,
                    price = money,
                    photos
                )
            }

        /**
         * Turns a product's creation into the product.
         *
         * @param event the product's creation
         * @return the product it makes
         */
        fun applyCreate(event: ProductCreated): Product =
            Product(
                id = event.productId,
                version = 0,
                sku = event.sku,
                translations = event.translations,
                attributes = event.attributes,
                price = event.price,
                photos = emptyList(),
                familyId = null
            )

        /**
         * Rebuilds a product that a store kept, from the properties of the one it saved. Only stores
         * may call this (enforced by SourceRulesTest), since everything else changes a product
         * through its events.
         *
         * @param id the product's ID
         * @param version the sequence number of its latest event
         * @param sku its SKU
         * @param translations its text
         * @param attributes its values for each attribute
         * @param price what it costs
         * @param photos its photos, in order
         * @param familyId its family, or null if it's in none
         * @return the product
         * @throws IllegalArgumentException if what was kept isn't a valid product, which only
         * corrupted state could cause
         */
        fun restore(
            id: ProductId,
            version: Int,
            sku: Sku,
            translations: ProductTranslations,
            attributes: ProductAttributes,
            price: Money,
            photos: List<PhotoId>,
            familyId: ProductFamilyId?
        ): Product {
            if (version < 0) {
                throw IllegalArgumentException("Invalid version: $version")
            }
            return Product(
                id,
                version,
                sku,
                translations,
                attributes,
                price,
                photos,
                familyId
            )
        }

        /**
         * Rebuilds a product from its events, which is how a past version is loaded.
         *
         * @param events the product's events, from its creation, in order
         * @return the product as [events] leave it, or null if there are none
         * @throws IllegalStateException if the events don't start with [ProductCreated] and follow on
         */
        fun replay(events: List<ProductEvent>): Product? = versions(events).lastOrNull()

        /**
         * Rebuilds every version a product's events pass through, which is how its history is shown.
         *
         * @param events the product's events, from its creation, in order
         * @return each version, oldest first, one for each event, or an empty list if there are none
         * @throws IllegalStateException if the events don't start with [ProductCreated] and follow on
         */
        fun versions(events: List<ProductEvent>): List<Product> {
            val created = events.firstOrNull() ?: return emptyList()
            if (created !is ProductCreated) {
                throw IllegalStateException("History doesn't start with ProductCreated: ${created.productId}")
            }
            return events.drop(1).runningFold(applyCreate(created), Product::applyEvent)
        }
    }

    /**
     * Finds what's different about this version from an earlier one, such as what a cart shows
     * changed since an item was added. Values are compared rather than events, so an edit that
     * changed nothing isn't reported. Attributes and photos aren't compared, since they're how a
     * product is found and shown rather than what a shopper is buying.
     *
     * @param earlier the earlier version
     * @param price what the product costs now, which a checkout can have fixed at something other
     * than [Product.price]
     * @return each [ProductChange], or an empty list if nothing a shopper cares about changed
     * @throws IllegalArgumentException if [earlier] is another product's
     */
    fun changesSince(earlier: Product, price: Money = this.price): List<ProductChange> {
        if (earlier.id != id) {
            throw IllegalArgumentException("Compared with another product: Product: $id, Earlier: ${earlier.id}")
        }
        return listOfNotNull(
            if (price != earlier.price) ProductChange.PriceChanged(earlier.price, price) else null,
            if (translations != earlier.translations) {
                ProductChange.TranslationsChanged(earlier.translations, translations)
            }
            else {
                null
            }
        )
    }

    /**
     * Changes the product's text, attributes and price together, as the admin's form saves them.
     *
     * @param translations its name and description for each language tag
     * @param attributes its values for each attribute
     * @param price what it costs, in dollars
     * @param updatedAt when it changed
     * @return [ProductUpdated], or null if nothing changed, so saving a form unchanged records
     * nothing, or every [ValidationError] found
     */
    fun update(
        translations: Map<String, ProductTextInput>,
        attributes: Map<AttributeId, List<String>>,
        price: BigDecimal,
        updatedAt: Instant
    ): Result<ProductUpdated?, List<ValidationError>> =
        collect(
            field(Product::translations, ProductTranslations.parse(translations).asOneError()),
            field(Product::attributes, ProductAttributes.parse(attributes).asOneError()),
            field(Product::price, Money.of(price, USD))
        ) { validTranslations, validAttributes, validPrice ->

            if (validTranslations == this.translations
                && validAttributes == this.attributes
                && validPrice == this.price
            ) {
                null
            }
            else {
                ProductUpdated(
                    productId = id,
                    sequenceNumber = version + 1,
                    createdAt = updatedAt,
                    translations = validTranslations,
                    attributes = validAttributes,
                    price = validPrice
                )
            }
        }

    /**
     * Shows a photo after the product's other photos.
     *
     * @param photoId the photo, which must have been stored
     * @param addedAt when it was added
     * @return [ProductPhotoAdded], or [PhotoAlreadyAdded] or [PhotoLimitReached]
     */
    fun addPhoto(photoId: PhotoId, addedAt: Instant): Result<ProductPhotoAdded, ProductError> =
        when {
            photoId in photos -> Err(PhotoAlreadyAdded(id, photoId))
            photos.size >= MAX_PHOTOS -> Err(PhotoLimitReached(id, MAX_PHOTOS))
            else -> Ok(ProductPhotoAdded(id, sequenceNumber = version + 1, createdAt = addedAt, photoId))
        }

    /**
     * Stops showing a photo with the product. Its file is kept, since earlier versions show it.
     *
     * @param photoId the photo
     * @param removedAt when it was removed
     * @return [ProductPhotoRemoved], or [PhotoNotOnProduct]
     */
    fun removePhoto(photoId: PhotoId, removedAt: Instant): Result<ProductPhotoRemoved, ProductError> =
        if (photoId in photos) {
            Ok(ProductPhotoRemoved(id, sequenceNumber = version + 1, createdAt = removedAt, photoId))
        }
        else {
            Err(PhotoNotOnProduct(id, photoId))
        }

    /**
     * Puts the product's photos in a new order.
     *
     * @param order the photos in their new order, which must hold each of them once
     * @param reorderedAt when they were reordered
     * @return [ProductPhotosReordered], or null if that's the order they're in already, or
     * [PhotoOrderMismatch]
     */
    fun reorderPhotos(order: List<PhotoId>, reorderedAt: Instant): Result<ProductPhotosReordered?, ProductError> =
        when {
            order.size != photos.size || order.toSet() != photos.toSet() -> Err(PhotoOrderMismatch(id, photos, order))
            order == photos -> Ok(null)
            else -> Ok(ProductPhotosReordered(id, sequenceNumber = version + 1, createdAt = reorderedAt, order))
        }

    /**
     * Puts the product in a family, which it stays in, and gives it the values the family lists it
     * with.
     *
     * @param familyId the family
     * @param values the family's values for it, which replace its own for those attributes
     * @param joinedAt when it joined
     * @return [ProductJoinedFamily], or null if it's in that family already, or
     * [ProductInAnotherFamily]
     */
    fun joinFamily(
        familyId: ProductFamilyId,
        values: VariantValues,
        joinedAt: Instant
    ): Result<ProductJoinedFamily?, ProductError> =
        when (this.familyId) {
            familyId -> Ok(null)
            null -> Ok(
                ProductJoinedFamily(
                    productId = id,
                    sequenceNumber = version + 1,
                    createdAt = joinedAt,
                    familyId,
                    attributes = attributes.withValues(values)
                )
            )
            else -> Err(ProductInAnotherFamily(id, this.familyId))
        }

    /**
     * Applies one of the product's events, which is how it changes, both live and when its events
     * are replayed.
     *
     * @param event the event, which must be the product's next
     * @return the product after the event
     * @throws IllegalStateException if the event is another product's, or isn't the next
     */
    fun applyEvent(event: ProductEvent): Product =
        if (event.productId != id) {
            throw IllegalStateException(
                "Event belongs to another product: " +
                "Product: $id, " +
                "Event product: ${event.productId}"
            )
        }
        else if (event.sequenceNumber != version + 1) {
            throw IllegalStateException(
                "Invalid sequence number: " +
                "Version: $version, " +
                "SequenceNumber: ${event.sequenceNumber}"
            )
        }
        else {
            when (event) {
                is ProductUpdated -> copy(
                    version = version + 1,
                    translations = event.translations,
                    attributes = event.attributes,
                    price = event.price
                )
                is ProductPhotoAdded -> copy(version = version + 1, photos = photos + event.photoId)
                is ProductPhotoRemoved -> copy(version = version + 1, photos = photos - event.photoId)
                is ProductPhotosReordered -> copy(version = version + 1, photos = event.photos)
                is ProductJoinedFamily ->
                    copy(version = version + 1, familyId = event.familyId, attributes = event.attributes)
                is ProductCreated ->
                    throw IllegalStateException("Cannot apply ProductCreated to existing product")
            }
        }
}
