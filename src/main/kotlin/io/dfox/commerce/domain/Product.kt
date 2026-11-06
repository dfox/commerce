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
    val name: String,
    val description: String,
    val price: Money
) {
    init {
        val problems = findProblems(sku, name, description, price.minorUnits)
        if (problems.isNotEmpty()) {
            throw IllegalStateException("Invalid product $id: $problems")
        }
    }

    companion object {
        const val MAX_SKU_LENGTH = 64
        const val MAX_NAME_LENGTH = 200
        const val MAX_DESCRIPTION_LENGTH = 2000

        /** $1,000,000.00, which keeps a line total within range even at the largest quantity */
        const val MAX_PRICE_MINOR_UNITS = 100_000_000L

        private val SKU_FORMAT = Regex("\\S+")

        private fun findProblems(
            sku: String,
            name: String,
            description: String,
            priceMinorUnits: Long
        ): List<ProductProblem> =
            listOfNotNull(
                ProductProblem.INVALID_SKU.takeUnless {
                    sku.length <= MAX_SKU_LENGTH && SKU_FORMAT.matches(sku)
                }
            ) + findDetailProblems(name, description, priceMinorUnits)

        private fun findDetailProblems(
            name: String,
            description: String,
            priceMinorUnits: Long
        ): List<ProductProblem> =
            listOfNotNull(
                ProductProblem.INVALID_NAME.takeUnless {
                    name.isNotBlank() && name.length <= MAX_NAME_LENGTH
                },
                ProductProblem.INVALID_DESCRIPTION.takeUnless {
                    description.length <= MAX_DESCRIPTION_LENGTH
                },
                ProductProblem.INVALID_PRICE.takeUnless {
                    priceMinorUnits in 0..MAX_PRICE_MINOR_UNITS
                }
            )

        fun create(
            id: Uuid,
            sku: String,
            name: String,
            description: String,
            priceMinorUnits: Long,
            createdAt: Instant
        ): Result<ProductCreated, ProductError> {
            val problems = findProblems(sku, name, description, priceMinorUnits)
            return if (problems.isNotEmpty()) {
                Err(InvalidProduct(problems))
            }
            else {
                Ok(ProductCreated(id, createdAt, sku, name, description, Money.usd(priceMinorUnits)))
            }
        }

        fun applyCreate(event: ProductCreated) =
            Product(event.productId, 0, event.sku, event.name, event.description, event.price)
    }

    fun update(
        name: String,
        description: String,
        priceMinorUnits: Long,
        updatedAt: Instant
    ): Result<ProductUpdated, ProductError> {
        val problems = findDetailProblems(name, description, priceMinorUnits)
        return if (problems.isNotEmpty()) {
            Err(InvalidProduct(problems))
        }
        else {
            Ok(ProductUpdated(id, version + 1, updatedAt, name, description, Money.usd(priceMinorUnits)))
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
                name = event.name,
                description = event.description,
                price = event.price
            )
            is ProductCreated ->
                throw IllegalStateException("Cannot apply ProductCreated to existing product")
        }
    }
}
