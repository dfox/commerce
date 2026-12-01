package io.dfox.commerce.domain.sales.order

import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.catalog.published.ProductId

/**
 * Some of one product coming back from an order.
 *
 * @property productId the product
 * @property quantity how many
 * @property unitPrice what each is refunded at, which is what the order paid
 */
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

    /** What the line is worth */
    val lineTotal: Money
        get() = unitPrice * quantity
}
