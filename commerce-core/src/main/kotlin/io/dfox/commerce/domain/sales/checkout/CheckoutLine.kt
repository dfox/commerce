package io.dfox.commerce.domain.sales.checkout

import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.catalog.published.ProductId

/** [unitPrice] is what the shopper pays, whatever happens to the product's price after the checkout starts */
data class CheckoutLine(val productId: ProductId, val quantity: Int, val unitPrice: Money) {
    init {
        if (quantity < 1) {
            throw IllegalArgumentException("Invalid quantity: $quantity")
        }
    }

    val lineTotal: Money
        get() = unitPrice * quantity
}
