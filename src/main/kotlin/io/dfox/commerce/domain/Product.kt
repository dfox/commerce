package io.dfox.commerce.domain

import com.github.michaelbull.result.Result
import com.github.michaelbull.result.andThen
import com.github.michaelbull.result.onErr
import io.dfox.commerce.domain.Money.Companion.USD
import io.dfox.commerce.validation.*
import java.math.BigDecimal
import kotlin.time.Instant
import kotlin.uuid.Uuid

/** A product's current state. [version] is the sequence number of its latest event. */
@ConsistentCopyVisibility
data class Product private constructor(
    val id: Uuid,
    val version: Int,
    val sku: String,
    val translations: ProductTranslations,
    val price: Money
) {
    // Translations and money are checked when they're made, so only the SKU can be invalid here
    init {
        skuChecks(sku).onErr { error ->
            throw IllegalStateException("Invalid product $id: $error")
        }
    }

    /** In the default language, for whatever isn't showing it to someone */
    val name: String
        get() = translations.defaultText().name

    /** In the default language, for whatever isn't showing it to someone */
    val description: String
        get() = translations.defaultText().description

    companion object {
        const val MAX_SKU_LENGTH = 64
        const val MAX_NAME_LENGTH = 200
        const val MAX_DESCRIPTION_LENGTH = 2000

        private val SKU_FORMAT = Regex("\\S+")

        private fun skuChecks(sku: String): Result<String, ValidationError> =
            maxLength(sku, MAX_SKU_LENGTH).andThen { matches(sku, SKU_FORMAT) }

        fun create(
            id: Uuid,
            sku: String,
            texts: Map<String, ProductTextInput>,
            price: BigDecimal,
            createdAt: Instant
        ): Result<ProductCreated, List<ValidationError>> =
            collect(
                skuChecks(sku).forField("sku"),
                ProductTranslations.parse(texts).forField("translations"),
                Money.of(price, USD).forField("price")
            ) { validSku, translations, money ->
                ProductCreated(id, createdAt, validSku, translations, money)
            }

        fun applyCreate(event: ProductCreated) =
            Product(event.productId, 0, event.sku, event.translations, event.price)
    }

    fun update(
        texts: Map<String, ProductTextInput>,
        price: BigDecimal,
        updatedAt: Instant
    ): Result<ProductUpdated, List<ValidationError>> =
        collect(
            ProductTranslations.parse(texts).forField("translations"),
            Money.of(price, USD).forField("price")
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
