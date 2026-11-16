package io.dfox.commerce.domain.catalog.attribute

import com.github.michaelbull.result.Result
import com.github.michaelbull.result.map
import io.dfox.commerce.validation.ValidationError
import io.dfox.commerce.validation.asOneError
import io.dfox.commerce.validation.collect
import io.dfox.commerce.validation.field
import kotlin.time.Instant

/**
 * Something products can be described by and a shopper can narrow the product list by, such as
 * Color or Material. Only its name is kept here: each product has its own values for it. Like
 * products, attributes are never deleted, so a product that names one can rely on it existing.
 * [version] is the sequence number of its latest event.
 */
@ConsistentCopyVisibility
data class Attribute private constructor(
    val id: AttributeId,
    val version: Int,
    val createdAt: Instant,
    val names: AttributeNames
) {
    companion object {
        fun create(
            id: AttributeId,
            names: Map<String, String>,
            createdAt: Instant
        ): Result<AttributeCreated, List<ValidationError>> =
            namesOf(names).map { validNames -> AttributeCreated(attributeId = id, createdAt, validNames) }

        fun applyCreate(event: AttributeCreated): Attribute =
            Attribute(
                id = event.attributeId,
                version = 0,
                createdAt = event.createdAt,
                names = event.names
            )

        /**
         * The attribute as [events] leave it, which is how a past version is loaded. Null if
         * there are no events.
         *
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
         * An attribute a store kept, from the properties of one it saved. Only stores may call this
         * (enforced by SourceRulesTest), since everything else changes an attribute through its events.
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

    /** Gives the attribute [names], or no event, as null, if they're what it has already */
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
