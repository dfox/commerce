package io.dfox.commerce.domain.catalog.attribute

import io.dfox.commerce.domain.DomainEvent
import kotlin.time.Instant

/** Something that happened to an attribute */
sealed interface AttributeEvent : DomainEvent {
    /** The attribute it happened to */
    val attributeId: AttributeId

    /** Where it comes in the attribute's events, starting at 0 for its creation */
    val sequenceNumber: Int

    /** When it happened */
    val createdAt: Instant
}

/**
 * An attribute was made.
 *
 * @property names its name in each language
 */
@ConsistentCopyVisibility
data class AttributeCreated private constructor(
    override val attributeId: AttributeId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    val names: AttributeNames
): AttributeEvent {
    /**
     * Makes the event, which is always an attribute's first.
     *
     * @param attributeId the new attribute's ID
     * @param createdAt when it was made
     * @param names its name in each language
     */
    constructor(
        attributeId: AttributeId,
        createdAt: Instant,
        names: AttributeNames
    ): this(
        attributeId,
        sequenceNumber = 0,
        createdAt,
        names
    )
}

/**
 * An attribute's names changed.
 *
 * @property names every name it has after the change
 */
data class AttributeRenamed(
    override val attributeId: AttributeId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    val names: AttributeNames
): AttributeEvent
