package io.dfox.commerce.api

import io.dfox.commerce.service.catalog.showcase.ShowcaseView
import java.util.Locale
import kotlin.uuid.Uuid

/**
 * A showcase, with the products it shows.
 *
 * @property name what it's found by
 * @property version what a change to it sends back
 * @property products its products, in the order they show
 */
data class Showcase(
    val name: String,
    val version: Int,
    val products: List<Product>
)

/**
 * Maps a showcase for clients.
 *
 * @param languages the languages the client asked for, in order of preference
 * @return its [Showcase], with each product's text in the first of [languages] it has
 */
fun ShowcaseView.toApi(languages: List<Locale.LanguageRange>): Showcase =
    Showcase(
        name = showcase.name.value,
        version = showcase.version,
        products = products.map { product -> product.toApi(languages) }
    )

/**
 * A request to show a product after a showcase's other products.
 *
 * @property version the showcase's version that was read
 * @property productId the product
 */
data class AddShowcaseProduct(val version: Int, val productId: Uuid)

/**
 * A request to stop showing a product in a showcase.
 *
 * @property version the showcase's version that was read
 */
data class RemoveShowcaseProduct(val version: Int)

/**
 * A request to put a showcase's products in a new order.
 *
 * @property version the showcase's version that was read
 * @property products every one of the showcase's products, in their new order
 */
data class ReorderShowcase(val version: Int, val products: List<Uuid>)
