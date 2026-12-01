package io.dfox.commerce.domain.catalog.published

import io.dfox.commerce.domain.IdFactory
import kotlin.uuid.Uuid

/**
 * The ID of a [Product][io.dfox.commerce.domain.catalog.product.Product].
 *
 * @property value the UUID it wraps
 */
@JvmInline
value class ProductId(val value: Uuid) {
    /**
     * Writes the ID as it goes over the wire and into logs.
     *
     * @return the UUID as text
     */
    override fun toString() = value.toString()

    /** Makes product IDs, at random or from text */
    companion object : IdFactory<ProductId>(::ProductId)
}
