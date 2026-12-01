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
    /** How many orders have been placed */
    const val ORDERS = "orders"

    /** The revenue, less what's been refunded */
    const val REVENUE = "revenue"

    /** The mark that a rebuild has caught up */
    const val READY = "ready"

    /** Below every place among the best sellers */
    const val FIRST_RANK = "rank/"

    /** Above every place among the best sellers */
    const val LAST_RANK = "rank/\uffff"

    /**
     * Keys a product's line.
     *
     * @param productId the product
     * @return the key of its units sold and revenue
     */
    fun lineOf(productId: ProductId): String = "line/$productId"

    /**
     * Keys how far the report has got through a partition of sales' log.
     *
     * @param partition the partition
     * @return the key of the offset of the last record it has got to
     */
    fun positionOf(partition: Int): String = "position/$partition"

    /**
     * Makes a product's place among the best sellers, the most sold first, and the greatest ID first
     * among the same. Flipping the sign bit makes the number sort as unsigned hex, and swapping each hex
     * digit for its opposite reverses the order.
     *
     * @param productId the product
     * @param unitsSold how many it has sold
     * @return its place
     */
    fun rankOf(productId: ProductId, unitsSold: Int): String {
        val sortable = "%016x".format(unitsSold.toLong() xor Long.MIN_VALUE) + productId.value.toHexString()
        return FIRST_RANK + sortable.map { digit -> "fedcba9876543210"[digit.digitToInt(16)] }.joinToString("") + "/" + productId
    }

    /**
     * Reads the product a place among the best sellers is for.
     *
     * @param rank the place, as [rankOf] made it
     * @return the product
     */
    fun productOf(rank: String): ProductId = ProductId(Uuid.parse(rank.substringAfterLast('/')))
}
