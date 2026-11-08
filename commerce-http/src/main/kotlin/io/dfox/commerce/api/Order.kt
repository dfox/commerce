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
    OrderLine(productId.value, sku?.value.orEmpty(), translations.textFor(languages).name, quantity, unitPrice.toApi(), lineTotal.toApi())

fun DomainOrder.toApi(languages: List<Locale.LanguageRange>): Order =
    Order(id.value, cartId.value, placedAt, lines.map { it.toApi(languages) }, total.toApi())
