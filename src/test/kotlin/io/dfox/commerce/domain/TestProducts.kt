package io.dfox.commerce.domain

import com.github.michaelbull.result.unwrap
import kotlin.test.assertNotNull
import kotlin.time.Instant
import kotlin.uuid.Uuid

private val savedAt = Instant.parse("2026-01-01T12:00:00Z")

/** Saves a new product at $10.00, unless the test cares about something else */
suspend fun ProductRepository.saveNew(
    id: Uuid,
    name: String = "Product $id",
    sku: String = "sku-$id",
    description: String = "A product",
    priceMinorUnits: Long = 1000
) {
    save(Product.create(id, sku, ProductTranslations.default(name, description), priceMinorUnits, savedAt).unwrap()).unwrap()
}

suspend fun ProductRepository.changePrice(id: Uuid, priceMinorUnits: Long) {
    val product = assertNotNull(findById(id))
    save(product.update(product.translations, priceMinorUnits, savedAt).unwrap()).unwrap()
}
