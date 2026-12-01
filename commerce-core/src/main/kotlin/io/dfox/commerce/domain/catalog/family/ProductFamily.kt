package io.dfox.commerce.domain.catalog.family

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import com.github.michaelbull.result.andThen
import com.github.michaelbull.result.map
import com.github.michaelbull.result.mapError
import io.dfox.commerce.domain.catalog.attribute.AttributeId
import io.dfox.commerce.domain.catalog.product.Product
import io.dfox.commerce.domain.catalog.product.ProductAttributes
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.catalog.published.ProductTextInput
import io.dfox.commerce.domain.catalog.published.ProductTranslations
import kotlin.time.Instant

/**
 * Products that are versions of one thing, such as a dog lead in four colours, which the shop shows
 * as one. A product names its family too, and it's only in the family once both say so, since
 * they're saved one after the other, as [has] checks. Families, like products, are never deleted.
 *
 * @property id the family's ID
 * @property version the sequence number of its latest event
 * @property createdAt when it was made
 * @property translations the text the shop shows for its products together
 * @property attributes what its products differ by, in the order a shopper chooses them
 * @property products its products, in its order, each with its values, which it keeps so that it can
 * refuse a second product with the same values itself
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

    /** Makes families, from their events or from what a store kept */
    companion object {
        /** The most attributes a family's products can differ by */
        const val MAX_ATTRIBUTES = 4

        /** The most products a family can have */
        const val MAX_PRODUCTS = 100

        /**
         * Makes a new family, with no products.
         *
         * @param id the family's ID
         * @param texts its text for each language tag
         * @param attributes what its products will differ by, in the order a shopper chooses them
         * @param createdAt when it was made
         * @return the event that makes it, or [InvalidProductFamilyText] or
         * [InvalidProductFamilyAttributes]
         */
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

        /**
         * Turns a family's creation into the family.
         *
         * @param event the family's creation
         * @return the family it makes
         */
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
         * Rebuilds a family from its events, which is how a past version is loaded.
         *
         * @param events the family's events, from its creation, in order
         * @return the family as [events] leave it, or null if there are none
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
         * Rebuilds a family that a store kept, from the properties of the one it saved. Only stores
         * may call this (enforced by SourceRulesTest), since everything else changes a family
         * through its events.
         *
         * @param id the family's ID
         * @param version the sequence number of its latest event
         * @param createdAt when it was made
         * @param translations its text
         * @param attributes what its products differ by
         * @param products its products, with their values
         * @return the family
         * @throws IllegalArgumentException if what was kept isn't a valid family, which only
         * corrupted state could cause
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

    /**
     * Says whether a product is in the family, which takes both of them saying so.
     *
     * @param product the product
     * @return true if [product] names the family and the family lists it
     */
    fun has(product: Product): Boolean = product.familyId == id && valuesOf(product.id) != null

    /**
     * Finds the values the family lists a product with.
     *
     * @param productId the product
     * @return its values, or null if the family doesn't list it
     */
    fun valuesOf(productId: ProductId): VariantValues? =
        products.find { it.productId == productId }?.values

    /**
     * Changes the family's text, in every language at once.
     *
     * @param texts its text for each language tag, which replaces all it has
     * @param updatedAt when it changed
     * @return [ProductFamilyTextUpdated], or null if it's the text it has already, or
     * [InvalidProductFamilyText]
     */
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
     * Lists a product after the family's other products, as long as none of them has the same
     * values.
     *
     * @param productId the product
     * @param values its value for each attribute the family's products differ by
     * @param addedAt when it was added
     * @return [ProductFamilyProductAdded], or null if it's listed with [values] already, so that
     * adding a product can be tried again after it stopped part way, or a [ProductFamilyError]
     * saying why it can't be added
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

    /**
     * Gives one of the family's products other values, as long as no other product has them.
     *
     * @param productId the product
     * @param values its new values
     * @param changedAt when they changed
     * @return [ProductFamilyValuesChanged], or null if they're the values it has already, or a
     * [ProductFamilyError] saying why they can't change
     */
    fun changeValues(
        productId: ProductId,
        values: VariantValues,
        changedAt: Instant
    ): Result<ProductFamilyValuesChanged?, ProductFamilyError> {
        val listed = valuesOf(productId)
        val sameValues = products.find { it.values == values }
        return when {
            listed == null -> Err(ProductNotInFamily(id, productId))
            listed == values -> Ok(null)
            values.ids != attributes.toSet() -> Err(VariantAttributesMismatch(id, attributes, values.ids))
            sameValues != null -> Err(DuplicateVariant(id, sameValues.productId, values))
            else -> Ok(
                ProductFamilyValuesChanged(
                    familyId = id,
                    sequenceNumber = version + 1,
                    createdAt = changedAt,
                    productId,
                    values
                )
            )
        }
    }

    /**
     * Changes what the family's products differ by. A product keeps its values for the attributes
     * it differs by now, and takes the rest from its own attributes, where it must have exactly one
     * value for each. No two can end up the same.
     *
     * @param attributes what the products will differ by, in the order a shopper chooses them
     * @param productAttributes each product's own attributes
     * @param changedAt when they changed
     * @return [ProductFamilyAttributesChanged], or null if the products differ by [attributes]
     * already, or a [ProductFamilyError] saying why they can't
     */
    fun changeAttributes(
        attributes: List<AttributeId>,
        productAttributes: Map<ProductId, ProductAttributes>,
        changedAt: Instant
    ): Result<ProductFamilyAttributesChanged?, ProductFamilyError> =
        when {
            !areValid(attributes) -> Err(InvalidProductFamilyAttributes(attributes, MAX_ATTRIBUTES))
            attributes == this.attributes -> Ok(null)
            else -> productsDifferingBy(attributes, productAttributes).map { changed ->
                ProductFamilyAttributesChanged(
                    familyId = id,
                    sequenceNumber = version + 1,
                    createdAt = changedAt,
                    attributes,
                    products = changed
                )
            }
        }

    /** Each product with its values for [attributes], or the first that has none for one, or the same as another's */
    private fun productsDifferingBy(
        attributes: List<AttributeId>,
        productAttributes: Map<ProductId, ProductAttributes>
    ): Result<List<FamilyProduct>, ProductFamilyError> =
        products.fold(Ok(emptyList<FamilyProduct>()) as Result<List<FamilyProduct>, ProductFamilyError>) { done, product ->
            done.andThen { earlier ->
                val known = (productAttributes[product.productId] ?: ProductAttributes.NONE).withValues(product.values)
                VariantValues.of(known, attributes.toSet())
                    .mapError { missing -> VariantValuesMissing(id, product.productId, missing) }
                    .andThen { values ->
                        val same = earlier.find { it.values == values }
                        if (same == null) {
                            Ok(earlier + FamilyProduct(product.productId, values))
                        }
                        else {
                            Err(DuplicateVariant(id, same.productId, values))
                        }
                    }
            }
        }

    /**
     * Stops listing a product, such as when it turns out to be in another family.
     *
     * @param productId the product
     * @param removedAt when it was removed
     * @return [ProductFamilyProductRemoved], or [ProductNotInFamily]
     */
    fun removeProduct(productId: ProductId, removedAt: Instant): Result<ProductFamilyProductRemoved, ProductFamilyError> =
        if (valuesOf(productId) != null) {
            Ok(ProductFamilyProductRemoved(id, sequenceNumber = version + 1, createdAt = removedAt, productId))
        }
        else {
            Err(ProductNotInFamily(id, productId))
        }

    /**
     * Applies one of the family's events, which is how it changes, both live and when its events
     * are replayed.
     *
     * @param event the event, which must be the family's next
     * @return the family after the event
     * @throws IllegalStateException if the event is another family's, or isn't the next
     */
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
                is ProductFamilyValuesChanged ->
                    copy(
                        version = version + 1,
                        products = products.map { if (it.productId == event.productId) it.copy(values = event.values) else it }
                    )
                is ProductFamilyAttributesChanged ->
                    copy(version = version + 1, attributes = event.attributes, products = event.products)
                is ProductFamilyProductRemoved ->
                    copy(version = version + 1, products = products.filterNot { it.productId == event.productId })
                is ProductFamilyCreated ->
                    throw IllegalStateException("Cannot apply ProductFamilyCreated to existing family")
            }
        }
}
