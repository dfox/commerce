package io.dfox.commerce.api

import io.dfox.commerce.service.backoffice.ProductSalesView
import java.util.Locale
import kotlin.uuid.Uuid

/**
 * What one product has sold.
 *
 * @property productId the product
 * @property sku the code the shop knows it by
 * @property name its name, in the language the client asked for
 * @property unitsSold how many it has sold, less refunds
 * @property revenue the money it has taken, at the prices each order paid, less refunds
 */
data class ProductSales(
    val productId: Uuid,
    val sku: String,
    val name: String,
    val unitsSold: Int,
    val revenue: Money
)

/**
 * Maps a product's sales for clients.
 *
 * @param languages the languages the client asked for, in order of preference
 * @return its [ProductSales], named in the first of [languages] the product has
 */
fun ProductSalesView.toApi(languages: List<Locale.LanguageRange>): ProductSales =
    ProductSales(
        productId = product.id.value,
        sku = product.sku.value,
        name = product.translations.textFor(languages).name,
        unitsSold = unitsSold,
        revenue = revenue.toApi()
    )
