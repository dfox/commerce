package io.dfox.commerce.api

import io.dfox.commerce.service.backoffice.SalesView
import java.util.Locale

/** What each product has sold, best seller first, from the [orders] counted so far */
data class Sales(val orders: Int, val products: List<ProductSales>)

fun SalesView.toApi(languages: List<Locale.LanguageRange>): Sales =
    Sales(orders, products.map { it.toApi(languages) })
