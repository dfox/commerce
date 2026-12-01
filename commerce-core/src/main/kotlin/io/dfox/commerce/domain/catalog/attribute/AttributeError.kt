package io.dfox.commerce.domain.catalog.attribute

import io.dfox.commerce.domain.DomainError

/** Why an attribute refused a change */
sealed interface AttributeError : DomainError

/** Why an [AttributeRepository] couldn't save an attribute's event */
sealed interface AttributeRepositoryError : AttributeError

/**
 * A new attribute's ID was already taken.
 *
 * @property attributeId the ID
 */
data class AttributeAlreadyExists(val attributeId: AttributeId): AttributeRepositoryError

/**
 * An event was for an attribute that doesn't exist.
 *
 * @property attributeId the attribute's ID
 */
data class AttributeNotFound(val attributeId: AttributeId): AttributeRepositoryError

/**
 * Another change to the attribute was saved first, so the event doesn't follow on from it.
 *
 * @property attributeId the attribute's ID
 * @property currentVersion the version the attribute is at now
 * @property sequenceNumber the event's sequence number, which doesn't follow [currentVersion]
 */
data class AttributeVersionConflict(
    val attributeId: AttributeId,
    val currentVersion: Int,
    val sequenceNumber: Int
): AttributeRepositoryError
