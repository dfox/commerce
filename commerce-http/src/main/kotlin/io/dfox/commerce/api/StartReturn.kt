package io.dfox.commerce.api

import io.dfox.commerce.domain.catalog.published.ProductId
import kotlin.uuid.Uuid

data class ReturnItem(val productId: Uuid, val quantity: Int)

/**
 * The items coming back from an order. [requestId] is the caller's key for the request, made once
 * and sent again with a retry, so a request repeated after a timeout starts only one return.
 */
data class StartReturn(val requestId: Uuid, val lines: List<ReturnItem>)

/** How many of each product, adding up a product that's listed more than once */
fun StartReturn.toQuantities(): Map<ProductId, Int> =
    lines.groupingBy { ProductId(it.productId) }.fold(0) { total, item -> total + item.quantity }
