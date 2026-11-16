package io.dfox.commerce.service.backoffice

import io.dfox.commerce.service.ServiceError

/**
 * What the entity history service can't find. Each kind has its own not-found error in the domain,
 * but this service reads every kind the same way, so it says which entity it means.
 */
sealed interface EntityHistoryServiceError : ServiceError {
    /** There's no such entity, which includes a cart that has expired */
    data class EntityNotFound(val entity: EntityRef) : EntityHistoryServiceError

    /** The entity exists, but has never been at [version] */
    data class VersionNotFound(val entity: EntityRef, val version: Int) : EntityHistoryServiceError
}
