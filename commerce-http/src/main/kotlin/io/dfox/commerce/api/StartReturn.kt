package io.dfox.commerce.api

import io.dfox.commerce.domain.catalog.published.ProductId
import kotlin.uuid.Uuid

/**
 * How many of a product are coming back.
 *
 * @property productId the product
 * @property quantity how many
 */
data class ReturnItem(val productId: Uuid, val quantity: Int)

/**
 * A request to start a return of items from an order.
 *
 * @property requestId the caller's key for the request, made once and sent again with a retry, so a
 * request repeated after a timeout starts only one return
 * @property lines the items coming back
 */
data class StartReturn(val requestId: Uuid, val lines: List<ReturnItem>)

/**
 * Adds up how many of each product are coming back.
 *
 * @return how many of each product, adding up a product that's listed more than once
 */
fun StartReturn.toQuantities(): Map<ProductId, Int> =
    lines.groupingBy { ProductId(it.productId) }.fold(0) { total, item -> total + item.quantity }
