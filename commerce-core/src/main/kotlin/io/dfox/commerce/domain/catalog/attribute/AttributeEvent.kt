package io.dfox.commerce.domain.catalog.attribute

import io.dfox.commerce.domain.DomainEvent
import kotlin.time.Instant

/** A change to one attribute. An attribute's sequence numbers start at 0, with [AttributeCreated]. */
sealed interface AttributeEvent : DomainEvent {
    val attributeId: AttributeId
    val sequenceNumber: Int
    val createdAt: Instant
}

@ConsistentCopyVisibility
data class AttributeCreated private constructor(
    override val attributeId: AttributeId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    val names: AttributeNames
): AttributeEvent {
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

/** Holds every name the attribute has after the change */
data class AttributeRenamed(
    override val attributeId: AttributeId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    val names: AttributeNames
): AttributeEvent
