package io.dfox.commerce.api

import io.dfox.commerce.domain.catalog.published.ProductId
import kotlin.uuid.Uuid

data class ReturnItem(val productId: Uuid, val quantity: Int)

/** The items coming back from an order */
data class StartReturn(val lines: List<ReturnItem>)

/** How many of each product, adding up a product that's listed more than once */
fun StartReturn.toQuantities(): Map<ProductId, Int> =
    lines.groupingBy { ProductId(it.productId) }.fold(0) { total, item -> total + item.quantity }
