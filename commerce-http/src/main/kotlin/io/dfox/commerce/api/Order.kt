package io.dfox.commerce.api

import java.util.Locale
import kotlin.time.Instant
import kotlin.uuid.Uuid
import io.dfox.commerce.domain.sales.order.Order as DomainOrder
import io.dfox.commerce.domain.sales.order.OrderLine as DomainOrderLine

/**
 * One product an order bought.
 *
 * @property productId the product
 * @property sku the code the shop knew it by
 * @property name its name when the order was placed, in the language the client asked for
 * @property quantity how many
 * @property unitPrice what the order paid for one
 * @property lineTotal what the order paid for them all
 * @property returnable how many can still be returned
 * @property photo the product's main photo when the order was placed, or null if it had none
 */
data class OrderLine(
    val productId: Uuid,
    val sku: String,
    val name: String,
    val quantity: Int,
    val unitPrice: Money,
    val lineTotal: Money,
    val returnable: Int,
    val photo: Photo?
)

/**
 * An order that a shopper placed.
 *
 * @property id the order's ID
 * @property cartId the cart it was bought from
 * @property placedAt when it was placed
 * @property lines what was bought
 * @property total what was paid, before any refund
 * @property returns its returns, in the order they were started
 */
data class Order(
    val id: Uuid,
    val cartId: Uuid,
    val placedAt: Instant,
    val lines: List<OrderLine>,
    val total: Money,
    val returns: List<OrderReturn>
)

/**
 * Maps one of an order's lines for clients.
 *
 * @param languages the languages the client asked for, in order of preference
 * @param returnable how many can still be returned
 * @return its [OrderLine], named in the first of [languages] the product had
 */
fun DomainOrderLine.toApi(languages: List<Locale.LanguageRange>, returnable: Int): OrderLine {
    val name = translations.textFor(languages).name
    return OrderLine(
        productId = productId.value,
        sku = sku.value,
        name,
        quantity,
        unitPrice = unitPrice.toApi(),
        lineTotal = lineTotal.toApi(),
        returnable,
        photo = photo?.toApi(name)
    )
}

/**
 * Maps an order for clients.
 *
 * @param languages the languages the client asked for, in order of preference
 * @return its [Order], with each product named in the first of [languages] it had
 */
fun DomainOrder.toApi(languages: List<Locale.LanguageRange>): Order =
    Order(
        id = id.value,
        cartId = cartId.value,
        placedAt,
        lines = lines.map { line -> line.toApi(languages, returnable = returnableQuantity(line.productId)) },
        total = total.toApi(),
        returns = returns.map { it.toApi() }
    )
