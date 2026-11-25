package io.dfox.commerce.domain.catalog.family

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import com.github.michaelbull.result.map
import com.github.michaelbull.result.mapError
import io.dfox.commerce.domain.catalog.attribute.AttributeId
import io.dfox.commerce.domain.catalog.product.Product
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.catalog.published.ProductTextInput
import io.dfox.commerce.domain.catalog.published.ProductTranslations
import kotlin.time.Instant

/**
 * Products that are versions of one thing, such as a dog lead in four colours, with the text the
 * shop shows for them together. [attributes] are what the products differ by, in the order a
 * shopper chooses them. It lists its products with their values, so that it can refuse a second
 * one with the same values itself. A product names its family too, and it's only in the family
 * once both say so, since they're saved one after the other. Families, like products, are never
 * deleted. [version] is the sequence number of its latest event.
 */
@ConsistentCopyVisibility
data class ProductFamily private constructor(
    val id: ProductFamilyId,
    val version: Int,
    val createdAt: Instant,
    val translations: ProductTranslations,
    val attributes: List<AttributeId>,
    val products: List<FamilyProduct>
) {
    init {
        if (!areValid(attributes)) {
            throw IllegalArgumentException("Invalid attributes: $attributes")
        }
        if (products.size > MAX_PRODUCTS
            || products.distinctBy { it.productId }.size != products.size
            || products.distinctBy { it.values }.size != products.size
            || products.any { it.values.ids != attributes.toSet() }
        ) {
            throw IllegalArgumentException("Invalid products: $products")
        }
    }

    companion object {
        const val MAX_ATTRIBUTES = 4
        const val MAX_PRODUCTS = 100

        fun create(
            id: ProductFamilyId,
            texts: Map<String, ProductTextInput>,
            attributes: List<AttributeId>,
            createdAt: Instant
        ): Result<ProductFamilyCreated, ProductFamilyError> =
            if (areValid(attributes)) {
                textOf(texts).map { translations ->
                    ProductFamilyCreated(
                        familyId = id,
                        createdAt,
                        translations,
                        attributes
                    )
                }
            }
            else {
                Err(InvalidProductFamilyAttributes(attributes, MAX_ATTRIBUTES))
            }

        fun applyCreate(event: ProductFamilyCreated): ProductFamily =
            ProductFamily(
                id = event.familyId,
                version = 0,
                createdAt = event.createdAt,
                translations = event.translations,
                attributes = event.attributes,
                products = emptyList()
            )

        /**
         * The family as [events] leave it, which is how a past version is loaded. Null if there
         * are no events.
         *
         * @throws IllegalStateException if the events don't start with [ProductFamilyCreated] and follow on
         */
        fun replay(events: List<ProductFamilyEvent>): ProductFamily? {
            val first = events.firstOrNull() ?: return null
            if (first !is ProductFamilyCreated) {
                throw IllegalStateException("History doesn't start with ProductFamilyCreated: ${first.familyId}")
            }
            return events.drop(1).fold(applyCreate(first), ProductFamily::applyEvent)
        }

        /**
         * A family a store kept, from the properties of one it saved. Only stores may call this
         * (enforced by SourceRulesTest), since everything else changes a family through its events.
         */
        fun restore(
            id: ProductFamilyId,
            version: Int,
            createdAt: Instant,
            translations: ProductTranslations,
            attributes: List<AttributeId>,
            products: List<FamilyProduct>
        ): ProductFamily {
            if (version < 0) {
                throw IllegalArgumentException("Invalid version: $version")
            }
            return ProductFamily(
                id,
                version,
                createdAt,
                translations,
                attributes,
                products
            )
        }

        private fun areValid(attributes: List<AttributeId>): Boolean =
            attributes.size in 1..MAX_ATTRIBUTES && attributes.toSet().size == attributes.size

        private fun textOf(texts: Map<String, ProductTextInput>): Result<ProductTranslations, ProductFamilyError> =
            ProductTranslations.parse(texts).mapError(::InvalidProductFamilyText)
    }

    /** Whether [product] is in the family, which takes both of them saying so */
    fun has(product: Product): Boolean = product.familyId == id && valuesOf(product.id) != null

    /** The values the family lists [productId] with, or null if it doesn't list it */
    fun valuesOf(productId: ProductId): VariantValues? =
        products.find { it.productId == productId }?.values

    /** Changes the family's text, or gives no event, as null, if it's what it has already */
    fun updateText(
        texts: Map<String, ProductTextInput>,
        updatedAt: Instant
    ): Result<ProductFamilyTextUpdated?, ProductFamilyError> =
        textOf(texts).map { valid ->
            if (valid == translations) {
                null
            }
            else {
                ProductFamilyTextUpdated(
                    familyId = id,
                    sequenceNumber = version + 1,
                    createdAt = updatedAt,
                    translations = valid
                )
            }
        }

    /**
     * Lists [productId] after the family's other products, as long as none of them has the same
     * [values]. Gives no event, as null, if it's listed with those values already, so that adding
     * a product can be tried again after it stopped part way.
     */
    fun addProduct(
        productId: ProductId,
        values: VariantValues,
        addedAt: Instant
    ): Result<ProductFamilyProductAdded?, ProductFamilyError> {
        val listed = valuesOf(productId)
        val sameValues = products.find { it.values == values }
        return when {
            listed == values -> Ok(null)
            listed != null -> Err(ProductAlreadyInFamily(id, productId, listed))
            values.ids != attributes.toSet() -> Err(VariantAttributesMismatch(id, attributes, values.ids))
            sameValues != null -> Err(DuplicateVariant(id, sameValues.productId, values))
            products.size >= MAX_PRODUCTS -> Err(ProductFamilyFull(id, MAX_PRODUCTS))
            else -> Ok(
                ProductFamilyProductAdded(
                    familyId = id,
                    sequenceNumber = version + 1,
                    createdAt = addedAt,
                    productId,
                    values
                )
            )
        }
    }

    /** Stops listing [productId], such as when it turns out to be in another family */
    fun removeProduct(productId: ProductId, removedAt: Instant): Result<ProductFamilyProductRemoved, ProductFamilyError> =
        if (valuesOf(productId) != null) {
            Ok(ProductFamilyProductRemoved(id, sequenceNumber = version + 1, createdAt = removedAt, productId))
        }
        else {
            Err(ProductNotInFamily(id, productId))
        }

    fun applyEvent(event: ProductFamilyEvent): ProductFamily =
        if (event.familyId != id) {
            throw IllegalStateException(
                "Event belongs to another family: " +
                "Family: $id, " +
                "Event family: ${event.familyId}"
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
                is ProductFamilyTextUpdated -> copy(version = version + 1, translations = event.translations)
                is ProductFamilyProductAdded ->
                    copy(version = version + 1, products = products + FamilyProduct(event.productId, event.values))
                is ProductFamilyProductRemoved ->
                    copy(version = version + 1, products = products.filterNot { it.productId == event.productId })
                is ProductFamilyCreated ->
                    throw IllegalStateException("Cannot apply ProductFamilyCreated to existing family")
            }
        }
}
