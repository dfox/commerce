package io.dfox.commerce.domain

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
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
    init {
        val problems = findProblems(sku, translations, price.minorUnits)
        if (problems.isNotEmpty()) {
            throw IllegalStateException("Invalid product $id: $problems")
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

        /** $1,000,000.00, which keeps a line total within range even at the largest quantity */
        const val MAX_PRICE_MINOR_UNITS = 100_000_000L

        private val SKU_FORMAT = Regex("\\S+")

        private fun findProblems(
            sku: String,
            translations: ProductTranslations,
            priceMinorUnits: Long
        ): List<ProductProblem> =
            listOfNotNull(
                ProductProblem.INVALID_SKU.takeUnless {
                    sku.length <= MAX_SKU_LENGTH && SKU_FORMAT.matches(sku)
                }
            ) + findDetailProblems(translations, priceMinorUnits)

        private fun findDetailProblems(
            translations: ProductTranslations,
            priceMinorUnits: Long
        ): List<ProductProblem> {
            val texts = translations.byLanguage.values
            return listOfNotNull(
                ProductProblem.INVALID_NAME.takeUnless {
                    Language.DEFAULT in translations.byLanguage &&
                        texts.all { it.name.isNotBlank() && it.name.length <= MAX_NAME_LENGTH }
                },
                ProductProblem.INVALID_DESCRIPTION.takeUnless {
                    texts.all { it.description.length <= MAX_DESCRIPTION_LENGTH }
                },
                ProductProblem.INVALID_PRICE.takeUnless {
                    priceMinorUnits in 0..MAX_PRICE_MINOR_UNITS
                },
                ProductProblem.INVALID_LANGUAGE.takeUnless {
                    translations.byLanguage.keys.all { it.isValid }
                }
            )
        }

        fun create(
            id: Uuid,
            sku: String,
            translations: ProductTranslations,
            priceMinorUnits: Long,
            createdAt: Instant
        ): Result<ProductCreated, ProductError> {
            val problems = findProblems(sku, translations, priceMinorUnits)
            return if (problems.isNotEmpty()) {
                Err(InvalidProduct(problems))
            }
            else {
                Ok(ProductCreated(id, createdAt, sku, translations, Money.usd(priceMinorUnits)))
            }
        }

        fun applyCreate(event: ProductCreated) =
            Product(event.productId, 0, event.sku, event.translations, event.price)
    }

    fun update(
        translations: ProductTranslations,
        priceMinorUnits: Long,
        updatedAt: Instant
    ): Result<ProductUpdated, ProductError> {
        val problems = findDetailProblems(translations, priceMinorUnits)
        return if (problems.isNotEmpty()) {
            Err(InvalidProduct(problems))
        }
        else {
            Ok(ProductUpdated(id, version + 1, updatedAt, translations, Money.usd(priceMinorUnits)))
        }
    }

    fun applyEvent(event: ProductEvent): Product {
        if (event.productId != id) {
            throw IllegalStateException(
                "Event belongs to another product: " +
                "Product: $id, " +
                "Event product: ${event.productId}"
            )
        }
        if (event.sequenceNumber != version + 1) {
            throw IllegalStateException(
                "Invalid sequence number: " +
                "Version: $version, " +
                "SequenceNumber: ${event.sequenceNumber}"
            )
        }
        return when (event) {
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
