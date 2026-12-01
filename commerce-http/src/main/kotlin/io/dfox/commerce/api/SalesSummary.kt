package io.dfox.commerce.api

import io.dfox.commerce.service.reporting.SalesSummary as ServiceSalesSummary

/**
 * What the sales have come to.
 *
 * @property orders how many orders they've counted
 * @property revenue the money from them, less refunds
 */
data class SalesSummary(val orders: Int, val revenue: Money)

/**
 * Maps the sales' summary for clients.
 *
 * @return its [SalesSummary]
 */
fun ServiceSalesSummary.toApi(): SalesSummary = SalesSummary(orders, revenue.toApi())
