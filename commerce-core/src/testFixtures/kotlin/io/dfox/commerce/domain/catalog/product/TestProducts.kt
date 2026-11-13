package io.dfox.commerce.domain.catalog.product

import io.dfox.commerce.domain.catalog.published.Sku
import io.dfox.commerce.domain.catalog.published.ProductTranslations
import io.dfox.commerce.domain.catalog.published.ProductTextInput
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.catalog.attribute.AttributeId
import com.github.michaelbull.result.unwrap
import java.math.BigDecimal
import kotlin.test.assertNotNull
import kotlin.time.Instant

private val savedAt = Instant.parse("2026-01-01T12:00:00Z")

/** Saves a new product at $10.00, unless the test cares about something else */
suspend fun ProductRepository.saveNew(
    id: ProductId,
    name: String = "Product $id",
    sku: String = "sku-$id",
    description: String = "A product",
    priceMinorUnits: Long = 1000,
    attributes: Map<AttributeId, List<String>> = emptyMap()
) {
    save(
        Product.create(
            id,
            sku,
            texts = ProductTranslations.default(name, description).unwrap().toInput(),
            attributes,
            price = cents(priceMinorUnits),
            createdAt = savedAt
        ).unwrap()
    ).unwrap()
}

suspend fun ProductRepository.changePrice(id: ProductId, priceMinorUnits: Long) {
    val product = assertNotNull(findById(id))
    val updated = product.update(
        texts = product.translations.toInput(),
        attributes = product.attributes.toInput(),
        price = cents(priceMinorUnits),
        updatedAt = savedAt
    ).unwrap()
    save(assertNotNull(updated)).unwrap()
}

/** The text as a client would give it, for a product to check again */
fun ProductTranslations.toInput(): Map<String, ProductTextInput> =
    byLocale.entries.associate { (locale, text) ->
        locale.toLanguageTag() to ProductTextInput(text.name, text.description)
    }

/** A price in dollars, written in cents so that tests can use whole numbers */
fun cents(cents: Long): BigDecimal = BigDecimal.valueOf(cents, 2)

/** A SKU that the test knows is valid */
fun sku(value: String): Sku = Sku.of(value).unwrap()
