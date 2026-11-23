package io.dfox.commerce.api

import io.dfox.commerce.service.catalog.showcase.ShowcaseView
import java.util.Locale
import kotlin.uuid.Uuid

/** A showcase's [products], in the order they show. [version] is what a change to it sends back. */
data class Showcase(
    val name: String,
    val version: Int,
    val products: List<Product>
)

fun ShowcaseView.toApi(languages: List<Locale.LanguageRange>): Showcase =
    Showcase(
        name = showcase.name.value,
        version = showcase.version,
        products = products.map { product -> product.toApi(languages) }
    )

/** [version] is the showcase's version that was read */
data class AddShowcaseProduct(val version: Int, val productId: Uuid)

/** [version] is the showcase's version that was read */
data class RemoveShowcaseProduct(val version: Int)

/** [products] holds every one of the showcase's products, in their new order. [version] is the one that was read. */
data class ReorderShowcase(val version: Int, val products: List<Uuid>)
