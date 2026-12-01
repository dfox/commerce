package io.dfox.commerce.service.backoffice

import io.dfox.commerce.service.ServiceError

/**
 * What the entity history service can't find. Each kind has its own not-found error in the domain,
 * but this service reads every kind the same way, so it says which entity it means.
 */
sealed interface EntityHistoryServiceError : ServiceError {
    /**
     * There's no such entity: it has had no events.
     *
     * @property entity the entity
     */
    data class EntityNotFound(val entity: EntityRef) : EntityHistoryServiceError

    /**
     * The entity exists, but has never been at the version, or has nothing left there, as a cart
     * has once it expires.
     *
     * @property entity the entity
     * @property version the version
     */
    data class VersionNotFound(val entity: EntityRef, val version: Int) : EntityHistoryServiceError
}
