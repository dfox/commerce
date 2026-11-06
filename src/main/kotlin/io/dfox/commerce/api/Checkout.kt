package io.dfox.commerce.api

import io.dfox.commerce.domain.Product
import io.dfox.commerce.domain.Reservation
import io.dfox.commerce.domain.ReservationStatus
import kotlin.time.Instant
import kotlin.uuid.Uuid

data class CheckoutItem(
    val productId: Uuid,
    val sku: String,
    val name: String,
    val quantity: Int
)

/**
 * [status] is one of ACTIVE, COMPLETING or COMMITTED. A checkout that was released has the reason
 * as its status instead: CANCELLED, EXPIRED or CART_CHANGED.
 */
data class Checkout(
    val id: Uuid,
    val cartId: Uuid,
    val status: String,
    val expiresAt: Instant,
    val items: List<CheckoutItem>
)

fun Reservation.toApi(products: Map<Uuid, Product>): Checkout {
    val apiItems = lines.map { line ->
        val product = products[line.productId]
        CheckoutItem(
            line.productId,
            product?.sku.orEmpty(),
            product?.name.orEmpty(),
            line.quantity
        )
    }
    return Checkout(id, cartId, status.toApi(), expiresAt, apiItems)
}

private fun ReservationStatus.toApi(): String =
    when (this) {
        ReservationStatus.Active -> "ACTIVE"
        ReservationStatus.Completing -> "COMPLETING"
        ReservationStatus.Committed -> "COMMITTED"
        is ReservationStatus.Released -> reason.name
    }
