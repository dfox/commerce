package io.dfox.commerce.domain.sales.published

import io.dfox.commerce.domain.IdFactory
import kotlin.uuid.Uuid

/**
 * The ID of an [Order][io.dfox.commerce.domain.sales.order.Order]. An order has its checkout's ID.
 *
 * @property value the UUID it wraps
 */
@JvmInline
value class OrderId(val value: Uuid) {
    /**
     * Writes the ID as it goes over the wire and into logs.
     *
     * @return the UUID as text
     */
    override fun toString() = value.toString()

    /** Makes order IDs, at random or from text */
    companion object : IdFactory<OrderId>(::OrderId)
}
