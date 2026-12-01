package io.dfox.commerce.api

import java.util.Locale
import java.math.BigDecimal
import io.dfox.commerce.domain.inventory.StockLevel
import io.dfox.commerce.service.backoffice.AdminProductView
import kotlin.uuid.Uuid

/**
 * A product's stock, with holds that have run out counted as available.
 *
 * @property onHand how many the shop has
 * @property reserved how many of them are held for reservations
 * @property available how many can still be held or removed
 */
data class Stock(
    val onHand: Int,
    val reserved: Int,
    val available: Int
)

/**
 * What an admin sees of a product.
 *
 * @property id the product's ID
 * @property version what a change to it sends back
 * @property sku the code the shop knows it by
 * @property name its name for showing it, in the language that the client asked for
 * @property description its description for showing it, in the same language as [name]
 * @property translations its text in every language, by language tag, for editing it
 * @property attributes its attributes' values, in the order of the attributes' names
 * @property price what it costs
 * @property stock its stock
 * @property photos its photos, in the order they show
 * @property familyId the family it's in, or null if it's in none
 */
data class AdminProduct(
    val id: Uuid,
    val version: Int,
    val sku: String,
    val name: String,
    val description: String,
    val translations: Map<String, ProductText>,
    val attributes: List<ProductAttribute>,
    val price: Money,
    val stock: Stock,
    val photos: List<Photo>,
    val familyId: Uuid?
)

/**
 * A request to make a product.
 *
 * @property sku the code the shop will know it by
 * @property translations its text in each language, by language tag
 * @property attributes each attribute's values, where an attribute that isn't listed, or has no
 * values, isn't one the product has
 * @property price what it costs, in the store currency's main unit, such as `"19.99"`, which a JSON
 * number is read exactly as too
 */
data class CreateProduct(
    val sku: String,
    val translations: Map<String, ProductText>,
    val attributes: List<ProductAttributeInput>,
    val price: BigDecimal
)

/**
 * A request to change a product.
 *
 * @property version the product's version that was read
 * @property translations as in [CreateProduct]
 * @property attributes as in [CreateProduct]
 * @property price as in [CreateProduct]
 */
data class UpdateProduct(
    val version: Int,
    val translations: Map<String, ProductText>,
    val attributes: List<ProductAttributeInput>,
    val price: BigDecimal
)

/**
 * A request to receive or remove a product's stock.
 *
 * @property quantity how many
 */
data class ChangeStock(val quantity: Int)

/**
 * Maps a product's stock for the admin.
 *
 * @return its [Stock]
 */
fun StockLevel.toApi(): Stock = Stock(onHand, reserved, available)

/**
 * Maps a product for the admin.
 *
 * @param languages the languages the client asked for, in order of preference
 * @return its [AdminProduct], with its text for showing in the first of [languages] it has
 */
fun AdminProductView.toApi(languages: List<Locale.LanguageRange>): AdminProduct {
    val text = product.translations.textFor(languages)
    return AdminProduct(
        id = product.id.value,
        version = product.version,
        sku = product.sku.value,
        name = text.name,
        description = text.description,
        translations = product.translations.toApi(),
        attributes = product.attributes.toApi(attributes, languages),
        price = product.price.toApi(),
        stock = stock.toApi(),
        photos = product.photos.toApi(text.name),
        familyId = product.familyId?.value
    )
}
