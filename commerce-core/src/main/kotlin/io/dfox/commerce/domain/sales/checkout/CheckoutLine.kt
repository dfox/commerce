package io.dfox.commerce.domain.sales.checkout

import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.catalog.published.ProductId

/**
 * Some of one product being bought.
 *
 * @property productId the product
 * @property quantity how many
 * @property unitPrice what the shopper pays for each, whatever happens to the product's price after
 * the checkout starts
 */
data class CheckoutLine(val productId: ProductId, val quantity: Int, val unitPrice: Money) {
    init {
        if (quantity < 1) {
            throw IllegalArgumentException("Invalid quantity: $quantity")
        }
    }

    /** What the line costs */
    val lineTotal: Money
        get() = unitPrice * quantity
}
