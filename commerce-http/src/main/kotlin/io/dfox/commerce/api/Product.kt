package io.dfox.commerce.api

import io.dfox.commerce.service.sales.cart.ProductView
import java.util.Locale
import kotlin.uuid.Uuid

/** [name] and [description] are in the language that the client asked for, if the product has it. */
data class Product(
    val id: Uuid,
    val sku: String,
    val name: String,
    val description: String,
    val price: Money,
    val available: Int
)

fun ProductView.toApi(languages: List<Locale.LanguageRange>): Product {
    val text = product.translations.textFor(languages)
    return Product(
        id = product.id.value,
        sku = product.sku.value,
        name = text.name,
        description = text.description,
        price = product.price.toApi(),
        available
    )
}
