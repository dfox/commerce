package io.dfox.commerce.api

import io.dfox.commerce.service.backoffice.ProductVersionView
import java.util.Locale
import kotlin.time.Instant

/**
 * One version of a product, with [name] and [description] in the language the client asked for.
 * [changes] are what's different from the version before, which is empty for the first version.
 */
data class AdminProductVersion(
    val version: Int,
    val changedAt: Instant,
    val sku: String,
    val name: String,
    val description: String,
    val price: Money,
    val changes: List<ProductChange>
)

fun ProductVersionView.toApi(languages: List<Locale.LanguageRange>): AdminProductVersion {
    val text = product.translations.textFor(languages)
    return AdminProductVersion(
        version = product.version,
        changedAt = changedAt,
        sku = product.sku.value,
        name = text.name,
        description = text.description,
        price = product.price.toApi(),
        changes = changes.flatMap { it.toApi(languages) }
    )
}
