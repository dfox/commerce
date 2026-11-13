package io.dfox.commerce.service.reporting

import io.dfox.commerce.domain.Money

/** How many [orders] the sales have counted, and the [revenue] from them, less refunds */
data class SalesSummary(val orders: Int, val revenue: Money)
