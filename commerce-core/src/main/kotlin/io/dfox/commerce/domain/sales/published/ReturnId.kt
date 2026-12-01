package io.dfox.commerce.domain.sales.published

import io.dfox.commerce.domain.IdFactory
import kotlin.uuid.Uuid

/**
 * The ID of a return. A return's ID is made from its order and the request that started it, so
 * asking again for the same return finds it rather than starting another.
 *
 * @property value the UUID it wraps
 */
@JvmInline
value class ReturnId(val value: Uuid) {
    /**
     * Writes the ID as it goes over the wire and into logs.
     *
     * @return the UUID as text
     */
    override fun toString() = value.toString()

    /** Makes return IDs, at random or from text */
    companion object : IdFactory<ReturnId>(::ReturnId)
}
