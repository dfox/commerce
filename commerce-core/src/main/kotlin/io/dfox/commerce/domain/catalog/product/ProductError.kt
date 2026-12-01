package io.dfox.commerce.domain.catalog.product

import io.dfox.commerce.domain.catalog.family.ProductFamilyId
import io.dfox.commerce.domain.catalog.published.PhotoId
import io.dfox.commerce.domain.catalog.published.Sku
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.DomainError


/** Why a product refused a change */
sealed interface ProductError : DomainError

/** Why a [ProductRepository] couldn't save a product's event */
sealed interface ProductRepositoryError : ProductError

/**
 * A new product's ID was already taken.
 *
 * @property productId the ID
 */
data class ProductAlreadyExists(val productId: ProductId): ProductRepositoryError

/**
 * An event was for a product that doesn't exist.
 *
 * @property productId the product's ID
 */
data class ProductNotFound(val productId: ProductId): ProductRepositoryError

/**
 * Another product already has the SKU.
 *
 * @property sku the SKU
 */
data class DuplicateSku(val sku: Sku): ProductRepositoryError

/**
 * Another change to the product was saved first, so the event doesn't follow on from it.
 *
 * @property productId the product's ID
 * @property currentVersion the version the product is at now
 * @property sequenceNumber the event's sequence number, which doesn't follow [currentVersion]
 */
data class ProductVersionConflict(
    val productId: ProductId,
    val currentVersion: Int,
    val sequenceNumber: Int
): ProductRepositoryError

/**
 * The product shows the photo already.
 *
 * @property productId the product's ID
 * @property photoId the photo
 */
data class PhotoAlreadyAdded(val productId: ProductId, val photoId: PhotoId): ProductError

/**
 * The product can't show any more photos.
 *
 * @property productId the product's ID
 * @property maxPhotos the most it can show
 */
data class PhotoLimitReached(val productId: ProductId, val maxPhotos: Int): ProductError

/**
 * The product doesn't show the photo.
 *
 * @property productId the product's ID
 * @property photoId the photo
 */
data class PhotoNotOnProduct(val productId: ProductId, val photoId: PhotoId): ProductError

/**
 * A new order must hold each of the product's photos once, and nothing else.
 *
 * @property productId the product's ID
 * @property photos the photos it shows
 * @property requested the order asked for, which didn't hold each of them once
 */
data class PhotoOrderMismatch(
    val productId: ProductId,
    val photos: List<PhotoId>,
    val requested: List<PhotoId>
): ProductError

/**
 * The product joined another family before, and a product is only ever in one.
 *
 * @property productId the product's ID
 * @property familyId the family it's in
 */
data class ProductInAnotherFamily(val productId: ProductId, val familyId: ProductFamilyId): ProductError
