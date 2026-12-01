package io.dfox.commerce.domain.catalog.family

import io.dfox.commerce.domain.IdFactory
import kotlin.uuid.Uuid

/**
 * The ID of a [ProductFamily].
 *
 * @property value the UUID it wraps
 */
@JvmInline
value class ProductFamilyId(val value: Uuid) {
    /**
     * Writes the ID as it goes over the wire and into logs.
     *
     * @return the UUID as text
     */
    override fun toString() = value.toString()

    /** Makes family IDs, at random or from text */
    companion object : IdFactory<ProductFamilyId>(::ProductFamilyId)
}
