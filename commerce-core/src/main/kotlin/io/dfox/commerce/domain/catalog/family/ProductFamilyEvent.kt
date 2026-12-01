package io.dfox.commerce.domain.catalog.family

import io.dfox.commerce.domain.DomainEvent
import io.dfox.commerce.domain.catalog.attribute.AttributeId
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.catalog.published.ProductTranslations
import kotlin.time.Instant

/** Something that happened to a family */
sealed interface ProductFamilyEvent : DomainEvent {
    /** The family it happened to */
    val familyId: ProductFamilyId

    /** Where it comes in the family's events, starting at 0 for its creation */
    val sequenceNumber: Int

    /** When it happened */
    val createdAt: Instant
}

/**
 * A family was made, with no products.
 *
 * @property translations its text
 * @property attributes what its products will differ by, in the order a shopper chooses them
 */
@ConsistentCopyVisibility
data class ProductFamilyCreated private constructor(
    override val familyId: ProductFamilyId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    val translations: ProductTranslations,
    val attributes: List<AttributeId>
): ProductFamilyEvent {
    /**
     * Makes the event, which is always a family's first.
     *
     * @param familyId the new family's ID
     * @param createdAt when it was made
     * @param translations its text
     * @param attributes what its products will differ by
     */
    constructor(
        familyId: ProductFamilyId,
        createdAt: Instant,
        translations: ProductTranslations,
        attributes: List<AttributeId>
    ): this(
        familyId,
        sequenceNumber = 0,
        createdAt,
        translations,
        attributes
    )
}

/**
 * The family's text changed.
 *
 * @property translations its text in every language after the change
 */
data class ProductFamilyTextUpdated(
    override val familyId: ProductFamilyId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    val translations: ProductTranslations
): ProductFamilyEvent

/**
 * The family lists a product after its other products.
 *
 * @property productId the product
 * @property values its values, which no other product has
 */
data class ProductFamilyProductAdded(
    override val familyId: ProductFamilyId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    val productId: ProductId,
    val values: VariantValues
): ProductFamilyEvent

/**
 * The family no longer lists a product, so another product can have its values.
 *
 * @property productId the product
 */
data class ProductFamilyProductRemoved(
    override val familyId: ProductFamilyId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    val productId: ProductId
): ProductFamilyEvent

/**
 * One of the family's products has other values.
 *
 * @property productId the product
 * @property values its values now
 */
data class ProductFamilyValuesChanged(
    override val familyId: ProductFamilyId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    val productId: ProductId,
    val values: VariantValues
): ProductFamilyEvent

/**
 * The family's products differ by other attributes.
 *
 * @property attributes what they differ by now, in the order a shopper chooses them
 * @property products every product, with its values for [attributes]
 */
data class ProductFamilyAttributesChanged(
    override val familyId: ProductFamilyId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    val attributes: List<AttributeId>,
    val products: List<FamilyProduct>
): ProductFamilyEvent
