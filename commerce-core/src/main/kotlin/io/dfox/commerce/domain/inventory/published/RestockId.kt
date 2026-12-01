package io.dfox.commerce.domain.inventory.published

import io.dfox.commerce.domain.IdFactory
import kotlin.uuid.Uuid

/**
 * The ID of a restock. It names stock taken back into inventory, so that the same stock can't be
 * taken back twice.
 *
 * @property value the UUID it wraps
 */
@JvmInline
value class RestockId(val value: Uuid) {
    /**
     * Writes the ID as it goes over the wire and into logs.
     *
     * @return the UUID as text
     */
    override fun toString() = value.toString()

    /** Makes restock IDs, at random or from text */
    companion object : IdFactory<RestockId>(::RestockId)
}
