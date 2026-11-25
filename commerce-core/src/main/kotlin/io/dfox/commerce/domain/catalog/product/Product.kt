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
 * A product's current state. [version] is the sequence number of its latest event. [photos] are in
 * the order they show, the first being its main photo. [familyId] is the family it joined, or null
 * if it's sold on its own.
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

    /** In the default language, for whatever isn't showing it to someone */
    val name: String
        get() = translations.defaultText().name

    /** In the default language, for whatever isn't showing it to someone */
    val description: String
        get() = translations.defaultText().description

    companion object {
        const val MAX_NAME_LENGTH = 200
        const val MAX_DESCRIPTION_LENGTH = 2000
        const val MAX_PHOTOS = 8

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
         * A product a store kept, from the properties of one it saved. Only stores may call this
         * (enforced by SourceRulesTest), since everything else changes a product through its events.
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
         * The product as [events] leave it, which is how a past version is loaded. Null if there
         * are no events.
         *
         * @throws IllegalStateException if the events don't start with [ProductCreated] and follow on
         */
        fun replay(events: List<ProductEvent>): Product? = versions(events).lastOrNull()

        /**
         * Every version that [events] pass through, oldest first, one for each event. Empty if there
         * are no events.
         *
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
     * What's different about this version from [earlier]. Values are compared rather than events,
     * so an edit that changed nothing isn't reported. [price] is what the product costs now, which
     * a checkout can have fixed at something other than [Product.price]. Attributes and photos
     * aren't compared, since they're how a product is found and shown rather than what a shopper is
     * buying.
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
     * Changes the product's text, attributes and price, or gives no event, as null, if they're what
     * it has already, so saving a form unchanged records nothing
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

    /** Adds [photoId] after the product's other photos, unless it has it already or has [MAX_PHOTOS] */
    fun addPhoto(photoId: PhotoId, addedAt: Instant): Result<ProductPhotoAdded, ProductError> =
        when {
            photoId in photos -> Err(PhotoAlreadyAdded(id, photoId))
            photos.size >= MAX_PHOTOS -> Err(PhotoLimitReached(id, MAX_PHOTOS))
            else -> Ok(ProductPhotoAdded(id, sequenceNumber = version + 1, createdAt = addedAt, photoId))
        }

    /** Stops showing [photoId] with the product */
    fun removePhoto(photoId: PhotoId, removedAt: Instant): Result<ProductPhotoRemoved, ProductError> =
        if (photoId in photos) {
            Ok(ProductPhotoRemoved(id, sequenceNumber = version + 1, createdAt = removedAt, photoId))
        }
        else {
            Err(PhotoNotOnProduct(id, photoId))
        }

    /**
     * Shows the product's photos in the order of [order], which must hold each of them once, or
     * gives no event, as null, if that's the order they're in already
     */
    fun reorderPhotos(order: List<PhotoId>, reorderedAt: Instant): Result<ProductPhotosReordered?, ProductError> =
        when {
            order.size != photos.size || order.toSet() != photos.toSet() -> Err(PhotoOrderMismatch(id, photos, order))
            order == photos -> Ok(null)
            else -> Ok(ProductPhotosReordered(id, sequenceNumber = version + 1, createdAt = reorderedAt, order))
        }

    /**
     * Puts the product in [familyId], which it stays in, and gives it the family's [values] for it.
     * Gives no event, as null, if it's in that family already.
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
