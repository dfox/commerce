package io.dfox.commerce.domain.catalog.attribute

import io.dfox.commerce.domain.DomainError

sealed interface AttributeError : DomainError
sealed interface AttributeRepositoryError : AttributeError

data class AttributeAlreadyExists(val attributeId: AttributeId): AttributeRepositoryError

data class AttributeNotFound(val attributeId: AttributeId): AttributeRepositoryError

/** Another change was saved first, so the attribute is at [currentVersion], which an event numbered [sequenceNumber] doesn't follow */
data class AttributeVersionConflict(
    val attributeId: AttributeId,
    val currentVersion: Int,
    val sequenceNumber: Int
): AttributeRepositoryError
