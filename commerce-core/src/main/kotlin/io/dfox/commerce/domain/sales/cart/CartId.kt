package io.dfox.commerce.domain.sales.cart

import io.dfox.commerce.domain.IdFactory
import kotlin.uuid.Uuid

/**
 * The ID of a [Cart], which is all a shopper needs to use it, since every cart is a guest cart.
 *
 * @property value the UUID it wraps
 */
@JvmInline
value class CartId(val value: Uuid) {
    /**
     * Writes the ID as it goes over the wire and into logs.
     *
     * @return the UUID as text
     */
    override fun toString() = value.toString()

    /** Makes cart IDs, at random or from text */
    companion object : IdFactory<CartId>(::CartId)
}
