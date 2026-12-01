package io.dfox.commerce.domain.catalog.attribute

import com.github.michaelbull.result.Result
import com.github.michaelbull.result.map
import io.dfox.commerce.validation.ValidationError
import io.dfox.commerce.validation.asOneError
import io.dfox.commerce.validation.collect
import io.dfox.commerce.validation.field
import kotlin.time.Instant

/**
 * Something products are described by, and a shopper can narrow the product list by, such as Color
 * or Material. Only its name is kept here: each product has its own values for it. Like products,
 * attributes are never deleted, so a product that names one can rely on it existing.
 *
 * @property id the attribute's ID
 * @property version the sequence number of its latest event
 * @property createdAt when it was made, which orders the list of attributes
 * @property names its name in each language
 */
@ConsistentCopyVisibility
data class Attribute private constructor(
    val id: AttributeId,
    val version: Int,
    val createdAt: Instant,
    val names: AttributeNames
) {
    /** Makes attributes, from their events or from what a store kept */
    companion object {
        /**
         * Makes a new attribute.
         *
         * @param id the attribute's ID
         * @param names its name for each language tag, such as `es`
         * @param createdAt when it was made
         * @return the event that makes it, or every [ValidationError] in [names], each under `names`
         */
        fun create(
            id: AttributeId,
            names: Map<String, String>,
            createdAt: Instant
        ): Result<AttributeCreated, List<ValidationError>> =
            namesOf(names).map { validNames -> AttributeCreated(attributeId = id, createdAt, validNames) }

        /**
         * Turns an attribute's creation into the attribute.
         *
         * @param event the attribute's creation
         * @return the attribute it makes
         */
        fun applyCreate(event: AttributeCreated): Attribute =
            Attribute(
                id = event.attributeId,
                version = 0,
                createdAt = event.createdAt,
                names = event.names
            )

        /**
         * Rebuilds an attribute from its events, which is how a past version is loaded.
         *
         * @param events the attribute's events, from its creation, in order
         * @return the attribute as [events] leave it, or null if there are none
         * @throws IllegalStateException if the events don't start with [AttributeCreated] and follow on
         */
        fun replay(events: List<AttributeEvent>): Attribute? {
            val first = events.firstOrNull() ?: return null
            if (first !is AttributeCreated) {
                throw IllegalStateException("History doesn't start with AttributeCreated: ${first.attributeId}")
            }
            return events.drop(1).fold(applyCreate(first), Attribute::applyEvent)
        }

        /** Every problem with [names], reported under `names`, such as `names.es` */
        private fun namesOf(names: Map<String, String>): Result<AttributeNames, List<ValidationError>> =
            collect(listOf(field(Attribute::names, AttributeNames.parse(names).asOneError()))) { (validNames) -> validNames }

        /**
         * Rebuilds an attribute that a store kept, from the properties of the one it saved. Only
         * stores may call this (enforced by SourceRulesTest), since everything else changes an
         * attribute through its events.
         *
         * @param id the attribute's ID
         * @param version the sequence number of its latest event
         * @param createdAt when it was made
         * @param names its name in each language
         * @return the attribute
         * @throws IllegalArgumentException if [version] is negative, which only corrupted state
         * could cause
         */
        fun restore(
            id: AttributeId,
            version: Int,
            createdAt: Instant,
            names: AttributeNames
        ): Attribute {
            if (version < 0) {
                throw IllegalArgumentException("Invalid version: $version")
            }
            return Attribute(id, version, createdAt, names)
        }
    }

    /**
     * Gives the attribute new names, in every language at once.
     *
     * @param names its name for each language tag, which replace every name it has
     * @param renamedAt when it changed
     * @return [AttributeRenamed], or null if [names] are what it has already, or every
     * [ValidationError] in [names]
     */
    fun rename(names: Map<String, String>, renamedAt: Instant): Result<AttributeRenamed?, List<ValidationError>> =
        namesOf(names).map { validNames ->
            if (validNames == this.names) {
                null
            }
            else {
                AttributeRenamed(
                    attributeId = id,
                    sequenceNumber = version + 1,
                    createdAt = renamedAt,
                    names = validNames
                )
            }
        }

    /**
     * Applies one of the attribute's events, which is how it changes, both live and when its events
     * are replayed.
     *
     * @param event the event, which must be the attribute's next
     * @return the attribute after the event
     * @throws IllegalStateException if the event is another attribute's, or isn't the next
     */
    fun applyEvent(event: AttributeEvent): Attribute =
        if (event.attributeId != id) {
            throw IllegalStateException(
                "Event belongs to another attribute: " +
                "Attribute: $id, " +
                "Event attribute: ${event.attributeId}"
            )
        }
        else if (event.sequenceNumber != version + 1) {
            throw IllegalStateException(
                "Invalid sequence number: " +
                "Version: $version, " +
                "SequenceNumber: ${event.sequenceNumber}"
            )
        }
        else {
            when (event) {
                is AttributeRenamed -> copy(version = version + 1, names = event.names)
                is AttributeCreated ->
                    throw IllegalStateException("Cannot apply AttributeCreated to existing attribute")
            }
        }
}
