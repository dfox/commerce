package io.dfox.commerce.domain.catalog.attribute

import io.dfox.commerce.domain.IdFactory
import kotlin.uuid.Uuid

/**
 * The ID of an [Attribute].
 *
 * @property value the UUID it wraps
 */
@JvmInline
value class AttributeId(val value: Uuid) {
    /**
     * Writes the ID as it goes over the wire and into logs.
     *
     * @return the UUID as text
     */
    override fun toString() = value.toString()

    /** Makes attribute IDs, at random or from text */
    companion object : IdFactory<AttributeId>(::AttributeId)
}
