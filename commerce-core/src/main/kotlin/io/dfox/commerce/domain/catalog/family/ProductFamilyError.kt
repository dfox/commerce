package io.dfox.commerce.domain.catalog.family

import io.dfox.commerce.domain.DomainError
import io.dfox.commerce.domain.catalog.attribute.AttributeId
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.validation.ValidationError

sealed interface ProductFamilyError : DomainError
sealed interface ProductFamilyRepositoryError : ProductFamilyError

data class ProductFamilyAlreadyExists(val familyId: ProductFamilyId): ProductFamilyRepositoryError

data class ProductFamilyNotFound(val familyId: ProductFamilyId): ProductFamilyRepositoryError

/** Another change was saved first, so the family is at [currentVersion], which an event numbered [sequenceNumber] doesn't follow */
data class ProductFamilyVersionConflict(
    val familyId: ProductFamilyId,
    val currentVersion: Int,
    val sequenceNumber: Int
): ProductFamilyRepositoryError

data class InvalidProductFamilyText(val errors: List<ValidationError>): ProductFamilyError

/** A family's products differ by 1 to [maxAttributes] attributes, each named once, as [attributes] aren't */
data class InvalidProductFamilyAttributes(val attributes: List<AttributeId>, val maxAttributes: Int): ProductFamilyError

/** The family lists [productId] already, with [values], which adding it again can't change */
data class ProductAlreadyInFamily(
    val familyId: ProductFamilyId,
    val productId: ProductId,
    val values: VariantValues
): ProductFamilyError

data class ProductNotInFamily(val familyId: ProductFamilyId, val productId: ProductId): ProductFamilyError

data class ProductFamilyFull(val familyId: ProductFamilyId, val maxProducts: Int): ProductFamilyError

/** A product needs a value for each of the family's [attributes], and no other, as [requested] doesn't */
data class VariantAttributesMismatch(
    val familyId: ProductFamilyId,
    val attributes: List<AttributeId>,
    val requested: Set<AttributeId>
): ProductFamilyError

/** [productId], another of the family's products, has the same [values] */
data class DuplicateVariant(
    val familyId: ProductFamilyId,
    val productId: ProductId,
    val values: VariantValues
): ProductFamilyError

/** [productId] needs exactly one value of its own for each of [attributes], which it's to differ by */
data class VariantValuesMissing(
    val familyId: ProductFamilyId,
    val productId: ProductId,
    val attributes: Set<AttributeId>
): ProductFamilyError
