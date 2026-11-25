package io.dfox.commerce.domain.catalog.family

import io.dfox.commerce.domain.DomainEvent
import io.dfox.commerce.domain.catalog.attribute.AttributeId
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.catalog.published.ProductTranslations
import kotlin.time.Instant

/** A change to one family. A family's sequence numbers start at 0, with [ProductFamilyCreated]. */
sealed interface ProductFamilyEvent : DomainEvent {
    val familyId: ProductFamilyId
    val sequenceNumber: Int
    val createdAt: Instant
}

/** A family starts with no products, which will differ by [attributes], in the order a shopper chooses them */
@ConsistentCopyVisibility
data class ProductFamilyCreated private constructor(
    override val familyId: ProductFamilyId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    val translations: ProductTranslations,
    val attributes: List<AttributeId>
): ProductFamilyEvent {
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

/** Holds the family's text in every language after the change */
data class ProductFamilyTextUpdated(
    override val familyId: ProductFamilyId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    val translations: ProductTranslations
): ProductFamilyEvent

/** The family lists [productId] after its other products, which no other has the same [values] as */
data class ProductFamilyProductAdded(
    override val familyId: ProductFamilyId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    val productId: ProductId,
    val values: VariantValues
): ProductFamilyEvent

/** The family no longer lists [productId], so another product can have its values */
data class ProductFamilyProductRemoved(
    override val familyId: ProductFamilyId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    val productId: ProductId
): ProductFamilyEvent

/** The family's values for [productId], one of its products, are now [values] */
data class ProductFamilyValuesChanged(
    override val familyId: ProductFamilyId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    val productId: ProductId,
    val values: VariantValues
): ProductFamilyEvent

/** The family's products now differ by [attributes]. [products] holds every one, with its values for them. */
data class ProductFamilyAttributesChanged(
    override val familyId: ProductFamilyId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    val attributes: List<AttributeId>,
    val products: List<FamilyProduct>
): ProductFamilyEvent
