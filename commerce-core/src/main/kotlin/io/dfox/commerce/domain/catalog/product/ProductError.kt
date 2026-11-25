package io.dfox.commerce.domain.catalog.product

import io.dfox.commerce.domain.catalog.family.ProductFamilyId
import io.dfox.commerce.domain.catalog.published.PhotoId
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

data class PhotoAlreadyAdded(val productId: ProductId, val photoId: PhotoId): ProductError

data class PhotoLimitReached(val productId: ProductId, val maxPhotos: Int): ProductError

data class PhotoNotOnProduct(val productId: ProductId, val photoId: PhotoId): ProductError

/** A new order must hold each of the product's [photos] once, and nothing else, as [requested] didn't */
data class PhotoOrderMismatch(
    val productId: ProductId,
    val photos: List<PhotoId>,
    val requested: List<PhotoId>
): ProductError

/** The product joined [familyId] before, and a product is only ever in one family */
data class ProductInAnotherFamily(val productId: ProductId, val familyId: ProductFamilyId): ProductError
