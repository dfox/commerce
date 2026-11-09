package io.dfox.commerce.api

import java.util.Locale
import kotlin.time.Instant
import kotlin.uuid.Uuid
import io.dfox.commerce.domain.order.Order as DomainOrder
import io.dfox.commerce.domain.order.OrderLine as DomainOrderLine

data class OrderLine(
    val productId: Uuid,
    val sku: String,
    val name: String,
    val quantity: Int,
    val unitPrice: Money,
    val lineTotal: Money
)

data class Order(
    val id: Uuid,
    val cartId: Uuid,
    val placedAt: Instant,
    val lines: List<OrderLine>,
    val total: Money
)

fun DomainOrderLine.toApi(languages: List<Locale.LanguageRange>): OrderLine =
    OrderLine(
        productId = productId.value,
        sku = sku.value,
        name = translations.textFor(languages).name,
        quantity,
        unitPrice = unitPrice.toApi(),
        lineTotal = lineTotal.toApi()
    )

fun DomainOrder.toApi(languages: List<Locale.LanguageRange>): Order =
    Order(
        id = id.value,
        cartId = cartId.value,
        placedAt,
        lines = lines.map { it.toApi(languages) },
        total = total.toApi()
    )
