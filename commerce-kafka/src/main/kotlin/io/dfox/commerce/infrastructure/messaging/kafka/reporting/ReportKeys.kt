package io.dfox.commerce.infrastructure.messaging.kafka.reporting

import io.dfox.commerce.domain.catalog.published.ProductId
import kotlin.uuid.Uuid

/**
 * The keys of the report, which every node reads into a store that keeps them in order of their
 * bytes: each product's line, each product's place among the best sellers, the orders, the
 * revenue, how far through each partition of sales' log it has got, and a mark that a rebuild has
 * caught up
 */
internal object ReportKeys {
    const val ORDERS = "orders"
    const val REVENUE = "revenue"
    const val READY = "ready"

    // Below and above every place among the best sellers
    const val FIRST_RANK = "rank/"
    const val LAST_RANK = "rank/\uffff"

    fun lineOf(productId: ProductId) = "line/$productId"

    /** The offset of the last record of [partition] of sales' log that the report has got to */
    fun positionOf(partition: Int) = "position/$partition"

    /**
     * Where the product is among the best sellers, the most [unitsSold] first, and the greatest ID
     * first among the same. Flipping the sign bit makes the number sort as unsigned hex, and
     * swapping each hex digit for its opposite reverses the order.
     */
    fun rankOf(productId: ProductId, unitsSold: Int): String {
        val sortable = "%016x".format(unitsSold.toLong() xor Long.MIN_VALUE) + productId.value.toHexString()
        return FIRST_RANK + sortable.map { digit -> "fedcba9876543210"[digit.digitToInt(16)] }.joinToString("") + "/" + productId
    }

    /** The product a place among the best sellers is for */
    fun productOf(rank: String): ProductId = ProductId(Uuid.parse(rank.substringAfterLast('/')))
}
