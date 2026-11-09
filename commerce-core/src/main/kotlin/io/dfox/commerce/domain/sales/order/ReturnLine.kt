package io.dfox.commerce.domain.sales.order

import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.catalog.published.ProductId

/** Some of an order line coming back, refunded at [unitPrice], which is what the order paid */
data class ReturnLine(
    val productId: ProductId,
    val quantity: Int,
    val unitPrice: Money
) {
    init {
        if (quantity < 1) {
            throw IllegalArgumentException("Invalid quantity: $quantity")
        }
    }

    val lineTotal: Money
        get() = unitPrice * quantity
}
