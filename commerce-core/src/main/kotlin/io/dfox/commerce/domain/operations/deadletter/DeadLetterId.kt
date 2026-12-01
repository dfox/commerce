package io.dfox.commerce.domain.operations.deadletter

import io.dfox.commerce.domain.IdFactory
import kotlin.uuid.Uuid

/**
 * The ID of a [DeadLetter].
 *
 * @property value the UUID it wraps
 */
@JvmInline
value class DeadLetterId(val value: Uuid) {
    /**
     * Writes the ID as it goes over the wire and into logs.
     *
     * @return the UUID as text
     */
    override fun toString() = value.toString()

    /** Makes dead letter IDs, at random or from text */
    companion object : IdFactory<DeadLetterId>(::DeadLetterId)
}
