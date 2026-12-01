package io.dfox.commerce.domain.catalog.family

import io.dfox.commerce.domain.DomainError
import io.dfox.commerce.domain.catalog.attribute.AttributeId
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.validation.ValidationError

/** Why a family refused a change */
sealed interface ProductFamilyError : DomainError

/** Why a [ProductFamilyRepository] couldn't save a family's event */
sealed interface ProductFamilyRepositoryError : ProductFamilyError

/**
 * A new family's ID was already taken.
 *
 * @property familyId the ID
 */
data class ProductFamilyAlreadyExists(val familyId: ProductFamilyId): ProductFamilyRepositoryError

/**
 * An event was for a family that doesn't exist.
 *
 * @property familyId the family's ID
 */
data class ProductFamilyNotFound(val familyId: ProductFamilyId): ProductFamilyRepositoryError

/**
 * Another change to the family was saved first, so the event doesn't follow on from it.
 *
 * @property familyId the family's ID
 * @property currentVersion the version the family is at now
 * @property sequenceNumber the event's sequence number, which doesn't follow [currentVersion]
 */
data class ProductFamilyVersionConflict(
    val familyId: ProductFamilyId,
    val currentVersion: Int,
    val sequenceNumber: Int
): ProductFamilyRepositoryError

/**
 * The family's text isn't valid.
 *
 * @property errors every problem with it
 */
data class InvalidProductFamilyText(val errors: List<ValidationError>): ProductFamilyError

/**
 * A family's products differ by one or more attributes, up to a limit, each named once.
 *
 * @property attributes the attributes asked for, which aren't valid
 * @property maxAttributes the most there can be
 */
data class InvalidProductFamilyAttributes(val attributes: List<AttributeId>, val maxAttributes: Int): ProductFamilyError

/**
 * The family lists the product already, with values that adding it again can't change.
 *
 * @property familyId the family's ID
 * @property productId the product
 * @property values the values it's listed with
 */
data class ProductAlreadyInFamily(
    val familyId: ProductFamilyId,
    val productId: ProductId,
    val values: VariantValues
): ProductFamilyError

/**
 * The family doesn't list the product.
 *
 * @property familyId the family's ID
 * @property productId the product
 */
data class ProductNotInFamily(val familyId: ProductFamilyId, val productId: ProductId): ProductFamilyError

/**
 * The family can't have any more products.
 *
 * @property familyId the family's ID
 * @property maxProducts the most it can have
 */
data class ProductFamilyFull(val familyId: ProductFamilyId, val maxProducts: Int): ProductFamilyError

/**
 * A product needs a value for each attribute the family's products differ by, and no other.
 *
 * @property familyId the family's ID
 * @property attributes what the family's products differ by
 * @property requested the attributes the product was given values for
 */
data class VariantAttributesMismatch(
    val familyId: ProductFamilyId,
    val attributes: List<AttributeId>,
    val requested: Set<AttributeId>
): ProductFamilyError

/**
 * Another of the family's products has the same values.
 *
 * @property familyId the family's ID
 * @property productId the other product
 * @property values the values they'd share
 */
data class DuplicateVariant(
    val familyId: ProductFamilyId,
    val productId: ProductId,
    val values: VariantValues
): ProductFamilyError

/**
 * A product needs exactly one value of its own for each attribute it's to differ by, and doesn't
 * have one.
 *
 * @property familyId the family's ID
 * @property productId the product
 * @property attributes the attributes it has no single value for
 */
data class VariantValuesMissing(
    val familyId: ProductFamilyId,
    val productId: ProductId,
    val attributes: Set<AttributeId>
): ProductFamilyError
