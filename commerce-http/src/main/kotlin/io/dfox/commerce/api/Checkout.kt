package io.dfox.commerce.api

import io.dfox.commerce.domain.product.ProductId
import io.dfox.commerce.domain.product.Product
import io.dfox.commerce.domain.inventory.Reservation
import io.dfox.commerce.domain.inventory.ReservationStatus
import java.util.Locale
import kotlin.time.Instant
import kotlin.uuid.Uuid

data class CheckoutItem(
    val productId: Uuid,
    val sku: String,
    val name: String,
    val quantity: Int,
    val unitPrice: Money,
    val lineTotal: Money
)

/**
 * [status] is one of ACTIVE, COMPLETING or COMMITTED. A checkout that was released has the reason
 * as its status instead: CANCELLED, EXPIRED or CART_CHANGED. Prices are those fixed when the
 * checkout started, not the products' current ones.
 */
data class Checkout(
    val id: Uuid,
    val cartId: Uuid,
    val status: String,
    val expiresAt: Instant,
    val items: List<CheckoutItem>,
    val total: Money
)

fun Reservation.toApi(products: Map<ProductId, Product>, languages: List<Locale.LanguageRange>): Checkout {
    val apiItems = lines.map { line ->
        val product = products[line.productId]
        CheckoutItem(
            line.productId.value,
            product?.sku?.value.orEmpty(),
            product?.translations?.textFor(languages)?.name.orEmpty(),
            line.quantity,
            line.unitPrice.toApi(),
            line.lineTotal.toApi()
        )
    }
    return Checkout(id.value, cartId.value, status.toApi(), expiresAt, apiItems, total.toApi())
}

private fun ReservationStatus.toApi(): String =
    when (this) {
        ReservationStatus.Active -> "ACTIVE"
        ReservationStatus.Completing -> "COMPLETING"
        ReservationStatus.Committed -> "COMMITTED"
        is ReservationStatus.Released -> reason.name
    }
