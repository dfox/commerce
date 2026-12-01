package io.dfox.commerce.api

import io.dfox.commerce.service.backoffice.ProductVersionView
import java.util.Locale
import kotlin.time.Instant

/**
 * One version of a product, for the admin.
 *
 * @property version the version
 * @property changedAt when it was made
 * @property sku the code the shop knows it by
 * @property name its name, in the language the client asked for
 * @property description its description, in the language the client asked for
 * @property price what it cost
 * @property changes what's different from the version before, which is empty for the first version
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

/**
 * Maps a product's version for the admin.
 *
 * @param languages the languages the client asked for, in order of preference
 * @return its [AdminProductVersion], with its text in the first of [languages] it has
 */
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
