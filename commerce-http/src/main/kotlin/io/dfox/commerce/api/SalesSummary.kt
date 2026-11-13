package io.dfox.commerce.api

import io.dfox.commerce.service.reporting.SalesSummary as ServiceSalesSummary

/** How many [orders] the sales have counted, and the [revenue] from them, less refunds */
data class SalesSummary(val orders: Int, val revenue: Money)

fun ServiceSalesSummary.toApi(): SalesSummary = SalesSummary(orders, revenue.toApi())
