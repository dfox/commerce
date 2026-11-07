package io.dfox.commerce.api

import io.dfox.commerce.domain.Language
import kotlin.uuid.Uuid
import io.dfox.commerce.domain.Product as DomainProduct

/** [name] and [description] are in the language that the client asked for, if the product has it. */
data class Product(
    val id: Uuid,
    val sku: String,
    val name: String,
    val description: String,
    val price: Money,
    val available: Int
)

fun DomainProduct.toApi(available: Int, languages: List<Language>): Product {
    val text = translations.textFor(languages)
    return Product(id, sku, text.name, text.description, price.toApi(), available)
}
