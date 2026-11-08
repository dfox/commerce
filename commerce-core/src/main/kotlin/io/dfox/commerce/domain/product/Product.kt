package io.dfox.commerce.domain.product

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
            price: BigDecimal,
            createdAt: Instant
        ): Result<ProductCreated, List<ValidationError>> =
            collect(
                field(Product::sku, Sku.of(sku)),
                field(Product::translations, ProductTranslations.parse(texts).asOneError()),
                field(Product::price, Money.of(price, USD))
            ) { validSku, translations, money ->
                ProductCreated(id, createdAt, validSku, translations, money)
            }

        fun applyCreate(event: ProductCreated): Product =
            Product(event.productId, 0, event.sku, event.translations, event.price)
    }

    fun update(
        texts: Map<String, ProductTextInput>,
        price: BigDecimal,
        updatedAt: Instant
    ): Result<ProductUpdated, List<ValidationError>> =
        collect(
            field(Product::translations, ProductTranslations.parse(texts).asOneError()),
            field(Product::price, Money.of(price, USD))
        ) { translations, money ->
            ProductUpdated(id, version + 1, updatedAt, translations, money)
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
                    price = event.price
                )
                is ProductCreated ->
                    throw IllegalStateException("Cannot apply ProductCreated to existing product")
            }
        }
}
