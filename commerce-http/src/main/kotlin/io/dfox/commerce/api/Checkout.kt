package io.dfox.commerce.api

import io.dfox.commerce.domain.inventory.ReservationStatus
import io.dfox.commerce.service.checkout.CheckoutView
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

fun CheckoutView.toApi(languages: List<Locale.LanguageRange>): Checkout {
    val apiItems = reservation.lines.map { line ->
        val product = products[line.productId]
        CheckoutItem(
            productId = line.productId.value,
            sku = product?.sku?.value.orEmpty(),
            name = product?.translations?.textFor(languages)?.name.orEmpty(),
            quantity = line.quantity,
            unitPrice = line.unitPrice.toApi(),
            lineTotal = line.lineTotal.toApi()
        )
    }
    return with(reservation) { Checkout(
        id = id.value,
        cartId = cartId.value,
        status = status.toApi(),
        expiresAt,
        items = apiItems,
        total = total.toApi()
    ) }
}

private fun ReservationStatus.toApi(): String =
    when (this) {
        ReservationStatus.Active -> "ACTIVE"
        ReservationStatus.Completing -> "COMPLETING"
        ReservationStatus.Committed -> "COMMITTED"
        is ReservationStatus.Released -> reason.name
    }
