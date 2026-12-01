package io.dfox.commerce.domain.catalog.published

import io.dfox.commerce.domain.IdFactory
import kotlin.uuid.Uuid

/**
 * The ID of a photo. A photo never changes, so an ID always means the same file.
 *
 * @property value the UUID it wraps
 */
@JvmInline
value class PhotoId(val value: Uuid) {
    /**
     * Writes the ID as it goes over the wire and into logs.
     *
     * @return the UUID as text
     */
    override fun toString() = value.toString()

    /** Makes photo IDs, at random or from text */
    companion object : IdFactory<PhotoId>(::PhotoId)
}
