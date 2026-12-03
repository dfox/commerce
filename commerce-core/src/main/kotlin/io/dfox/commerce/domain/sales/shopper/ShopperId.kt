package io.dfox.commerce.domain.sales.shopper

import io.dfox.commerce.domain.IdFactory
import kotlin.uuid.Uuid

/**
 * The ID of a [Shopper]. An anonymous shopper's is random, and a signed-in shopper's is the one
 * their identity provider gives them, so the domain never knows which kind it has.
 *
 * @property value the UUID it wraps
 */
@JvmInline
value class ShopperId(val value: Uuid) {
    /**
     * Writes the ID as it goes over the wire and into logs.
     *
     * @return the UUID as text
     */
    override fun toString() = value.toString()

    /** Makes shopper IDs, at random or from text */
    companion object : IdFactory<ShopperId>(::ShopperId)
}
