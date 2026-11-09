package io.dfox.commerce.domain.order

import io.dfox.commerce.domain.cart.CartId
import io.dfox.commerce.domain.product.ProductId
import kotlin.time.Instant
import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.product.ProductTranslations
import io.dfox.commerce.domain.product.Sku

/**
 * What was bought, as it was at the time, so that later changes to the product don't alter it. It
 * keeps every translation, so that it can be shown in any language afterwards.
 */
data class OrderLine(
    val productId: ProductId,
    val sku: Sku,
    val translations: ProductTranslations,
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

/** A completed purchase. An order's ID is the ID of the checkout that it came from. */
@ConsistentCopyVisibility
data class Order private constructor(
    val id: OrderId,
    val cartId: CartId,
    val placedAt: Instant,
    val lines: List<OrderLine>
) {
    init {
        if (lines.isEmpty()) {
            throw IllegalArgumentException("Order has no lines: $id")
        }
    }

    val total: Money
        get() = lines.map { it.lineTotal }.reduce(Money::plus)

    companion object {
        fun place(id: OrderId, cartId: CartId, lines: List<OrderLine>, placedAt: Instant) =
            OrderPlaced(
                orderId = id,
                createdAt = placedAt,
                cartId,
                lines
            )

        fun applyPlaced(event: OrderPlaced) =
            Order(
                id = event.orderId,
                cartId = event.cartId,
                placedAt = event.createdAt,
                lines = event.lines
            )
    }
}
