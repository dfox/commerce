package io.dfox.commerce.api

import io.dfox.commerce.service.backoffice.ProductSalesView
import java.util.Locale
import kotlin.uuid.Uuid

/** [revenue] is what the units sold for, at the prices each order paid */
data class ProductSales(
    val productId: Uuid,
    val sku: String,
    val name: String,
    val unitsSold: Int,
    val revenue: Money
)

fun ProductSalesView.toApi(languages: List<Locale.LanguageRange>): ProductSales =
    ProductSales(
        productId = product.id.value,
        sku = product.sku.value,
        name = product.translations.textFor(languages).name,
        unitsSold = unitsSold,
        revenue = revenue.toApi()
    )
