package io.dfox.commerce.api

import java.util.Locale
import kotlin.time.Instant
import kotlin.uuid.Uuid
import io.dfox.commerce.domain.sales.order.Order as DomainOrder
import io.dfox.commerce.domain.sales.order.OrderLine as DomainOrderLine

/**
 * [returnable] is how many can still be returned. [photo] is the product's main photo when the
 * order was placed, or null if it had none.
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

/** [returns] are in the order they were started. [total] is what was paid, before any refund. */
data class Order(
    val id: Uuid,
    val cartId: Uuid,
    val placedAt: Instant,
    val lines: List<OrderLine>,
    val total: Money,
    val returns: List<OrderReturn>
)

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

fun DomainOrder.toApi(languages: List<Locale.LanguageRange>): Order =
    Order(
        id = id.value,
        cartId = cartId.value,
        placedAt,
        lines = lines.map { line -> line.toApi(languages, returnable = returnableQuantity(line.productId)) },
        total = total.toApi(),
        returns = returns.map { it.toApi() }
    )
