package io.dfox.commerce.api

import io.dfox.commerce.domain.sales.checkout.CheckoutStatus
import io.dfox.commerce.service.sales.checkout.CheckoutView
import java.util.Locale
import kotlin.time.Instant
import kotlin.uuid.Uuid

/**
 * One product being bought in a checkout.
 *
 * @property productId the product
 * @property sku its SKU, or empty if the product no longer exists
 * @property name its name, in the language the client asked for, or empty if the product no longer
 * exists
 * @property quantity how many
 * @property unitPrice what one costs, as fixed when the checkout started
 * @property lineTotal what they all cost, as fixed when the checkout started
 */
data class CheckoutItem(
    val productId: Uuid,
    val sku: String,
    val name: String,
    val quantity: Int,
    val unitPrice: Money,
    val lineTotal: Money
)

/**
 * A checkout of a cart. Prices are those fixed when it started, not the products' current ones.
 *
 * @property id the checkout's ID
 * @property cartId the cart
 * @property status ACTIVE, COMPLETING or COMPLETED, or for a checkout that ended, why: CANCELLED,
 * EXPIRED or CART_CHANGED
 * @property expiresAt when it runs out, unless it's being paid for
 * @property items what's being bought
 * @property total what the shopper pays
 */
data class Checkout(
    val id: Uuid,
    val cartId: Uuid,
    val status: String,
    val expiresAt: Instant,
    val items: List<CheckoutItem>,
    val total: Money
)

/**
 * Maps a checkout for clients.
 *
 * @param languages the languages the client asked for, in order of preference
 * @return its [Checkout], with each product named in the first of [languages] it has
 */
fun CheckoutView.toApi(languages: List<Locale.LanguageRange>): Checkout {
    val apiItems = checkout.lines.map { line ->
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
    return with(checkout) { Checkout(
        id = id.value,
        cartId = cartId.value,
        status = status.toApi(),
        expiresAt,
        items = apiItems,
        total = total.toApi()
    ) }
}

/** The stable code for the status */
private fun CheckoutStatus.toApi(): String =
    when (this) {
        CheckoutStatus.Active -> "ACTIVE"
        CheckoutStatus.Completing -> "COMPLETING"
        CheckoutStatus.Completed -> "COMPLETED"
        is CheckoutStatus.Ended -> reason.name
    }
