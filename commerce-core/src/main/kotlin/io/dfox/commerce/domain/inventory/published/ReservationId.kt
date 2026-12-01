package io.dfox.commerce.domain.inventory.published

import io.dfox.commerce.domain.IdFactory
import kotlin.uuid.Uuid

/**
 * The ID of a [Reservation][io.dfox.commerce.domain.inventory.Reservation]. A reservation is also
 * the checkout that holds it, so this is the checkout's ID too.
 *
 * @property value the UUID it wraps
 */
@JvmInline
value class ReservationId(val value: Uuid) {
    /**
     * Writes the ID as it goes over the wire and into logs.
     *
     * @return the UUID as text
     */
    override fun toString() = value.toString()

    /** Makes reservation IDs, at random or from text */
    companion object : IdFactory<ReservationId>(::ReservationId)
}
