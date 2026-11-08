package io.dfox.commerce.domain.order

import kotlin.time.Instant
import kotlin.uuid.Uuid
import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.product.ProductTranslations

/**
 * What was bought, as it was at the time, so that later changes to the product don't alter it. It
 * keeps every translation, so that it can be shown in any language afterwards.
 */
data class OrderLine(
    val productId: Uuid,
    val sku: String,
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
    val id: Uuid,
    val cartId: Uuid,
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
        fun place(id: Uuid, cartId: Uuid, lines: List<OrderLine>, placedAt: Instant) =
            OrderPlaced(id, placedAt, cartId, lines)

        fun applyPlaced(event: OrderPlaced) =
            Order(event.orderId, event.cartId, event.createdAt, event.lines)
    }
}
