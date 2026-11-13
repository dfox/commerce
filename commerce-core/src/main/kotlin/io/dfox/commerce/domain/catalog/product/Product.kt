package io.dfox.commerce.domain.catalog.product

import io.dfox.commerce.domain.catalog.published.Sku
import io.dfox.commerce.domain.catalog.published.ProductTranslations
import io.dfox.commerce.domain.catalog.published.ProductTextInput
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.catalog.attribute.AttributeId
import com.github.michaelbull.result.Result
import io.dfox.commerce.domain.Money.Companion.USD
import io.dfox.commerce.validation.*
import java.math.BigDecimal
import kotlin.time.Instant
import io.dfox.commerce.domain.Money
import kotlin.reflect.KProperty1

/** A product's current state. [version] is the sequence number of its latest event. */
@ConsistentCopyVisibility
data class Product private constructor(
    val id: ProductId,
    val version: Int,
    val sku: Sku,
    val translations: ProductTranslations,
    val attributes: ProductAttributes,
    val price: Money
) {
    /** In the default language, for whatever isn't showing it to someone */
    val name: String
        get() = translations.defaultText().name

    /** In the default language, for whatever isn't showing it to someone */
    val description: String
        get() = translations.defaultText().description

    companion object {
        const val MAX_NAME_LENGTH = 200
        const val MAX_DESCRIPTION_LENGTH = 2000

        fun create(
            id: ProductId,
            sku: String,
            texts: Map<String, ProductTextInput>,
            attributes: Map<AttributeId, List<String>>,
            price: BigDecimal,
            createdAt: Instant
        ): Result<ProductCreated, List<ValidationError>> =
            collect(
                field(Product::sku, Sku.of(sku)),
                field(Product::translations, ProductTranslations.parse(texts).asOneError()),
                field(Product::attributes, ProductAttributes.parse(attributes).asOneError()),
                field(Product::price, Money.of(price, USD))
            ) { validSku, translations, validAttributes, money ->
                ProductCreated(
                    productId = id,
                    createdAt,
                    sku = validSku,
                    translations,
                    attributes = validAttributes,
                    price = money
                )
            }

        fun applyCreate(event: ProductCreated): Product =
            Product(
                id = event.productId,
                version = 0,
                sku = event.sku,
                translations = event.translations,
                attributes = event.attributes,
                price = event.price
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
            price: Money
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
                price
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
     * a checkout can have fixed at something other than [Product.price]. Attributes aren't
     * compared, since they're how a product is found rather than what a shopper is buying.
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
        texts: Map<String, ProductTextInput>,
        attributes: Map<AttributeId, List<String>>,
        price: BigDecimal,
        updatedAt: Instant
    ): Result<ProductUpdated?, List<ValidationError>> =
        collect(
            field(Product::translations, ProductTranslations.parse(texts).asOneError()),
            field(Product::attributes, ProductAttributes.parse(attributes).asOneError()),
            field(Product::price, Money.of(price, USD))
        ) { translations, validAttributes, money ->
            if (translations == this.translations && validAttributes == this.attributes && money == this.price) {
                null
            }
            else {
                ProductUpdated(
                    productId = id,
                    sequenceNumber = version + 1,
                    createdAt = updatedAt,
                    translations,
                    attributes = validAttributes,
                    price = money
                )
            }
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
                is ProductCreated ->
                    throw IllegalStateException("Cannot apply ProductCreated to existing product")
            }
        }
}
