package io.dfox.commerce.domain.catalog.showcase

import io.dfox.commerce.domain.IdFactory
import kotlin.uuid.Uuid

/**
 * The ID of a [Showcase].
 *
 * @property value the UUID it wraps
 */
@JvmInline
value class ShowcaseId(val value: Uuid) {
    /**
     * Writes the ID as it goes over the wire and into logs.
     *
     * @return the UUID as text
     */
    override fun toString() = value.toString()

    /** Makes showcase IDs, at random or from text */
    companion object : IdFactory<ShowcaseId>(::ShowcaseId)
}
