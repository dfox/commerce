package io.dfox.commerce.api

import java.util.Locale
import java.math.BigDecimal
import io.dfox.commerce.domain.inventory.StockLevel
import io.dfox.commerce.service.backoffice.AdminProductView
import kotlin.uuid.Uuid

data class Stock(
    val onHand: Int,
    val reserved: Int,
    val available: Int
)

/**
 * What an admin sees of a product. [name] and [description] are for showing it, in the language
 * that the client asked for, and [translations] holds the text in every language for editing it.
 * [attributes] are in the order of their names, and [photos] in the order they show. [version] is
 * sent back with a change to it. [familyId] is the family it's in, or null if it's in none.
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
 * [translations] is keyed by language tag. [attributes] are each attribute's values, and an
 * attribute that isn't listed, or has no values, isn't one the product has. [price] is in the
 * store currency's main unit, such as `"19.99"`, and a JSON number is read exactly too.
 */
data class CreateProduct(
    val sku: String,
    val translations: Map<String, ProductText>,
    val attributes: List<ProductAttributeInput>,
    val price: BigDecimal
)

/** [version] is the one that was read, and the rest are as in [CreateProduct]. */
data class UpdateProduct(
    val version: Int,
    val translations: Map<String, ProductText>,
    val attributes: List<ProductAttributeInput>,
    val price: BigDecimal
)

data class ChangeStock(val quantity: Int)

fun StockLevel.toApi(): Stock = Stock(onHand, reserved, available)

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
