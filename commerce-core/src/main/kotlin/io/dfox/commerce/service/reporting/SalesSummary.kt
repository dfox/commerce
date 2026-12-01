package io.dfox.commerce.service.reporting

import io.dfox.commerce.domain.Money

/**
 * The sales as a whole.
 *
 * @property orders how many orders have been counted
 * @property revenue the money taken from them, less refunds
 */
data class SalesSummary(val orders: Int, val revenue: Money)
