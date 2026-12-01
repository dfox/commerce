package io.dfox.commerce.domain.sales.published

import io.dfox.commerce.domain.IdFactory
import kotlin.uuid.Uuid

/**
 * The ID of a [Checkout][io.dfox.commerce.domain.sales.checkout.Checkout].
 *
 * @property value the UUID it wraps
 */
@JvmInline
value class CheckoutId(val value: Uuid) {
    /**
     * Writes the ID as it goes over the wire and into logs.
     *
     * @return the UUID as text
     */
    override fun toString() = value.toString()

    /** Makes checkout IDs, at random or from text */
    companion object : IdFactory<CheckoutId>(::CheckoutId)
}
