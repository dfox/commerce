package io.dfox.commerce.api

import java.util.Locale
import kotlin.uuid.Uuid
import io.dfox.commerce.domain.product.Product as DomainProduct

/** [name] and [description] are in the language that the client asked for, if the product has it. */
data class Product(
    val id: Uuid,
    val sku: String,
    val name: String,
    val description: String,
    val price: Money,
    val available: Int
)

fun DomainProduct.toApi(available: Int, languages: List<Locale.LanguageRange>): Product {
    val text = translations.textFor(languages)
    return Product(id.value, sku.value, text.name, text.description, price.toApi(), available)
}
