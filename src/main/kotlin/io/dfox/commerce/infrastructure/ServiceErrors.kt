package io.dfox.commerce.infrastructure

import io.dfox.commerce.service.ServiceError
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/** The errors that services returned to callers, published by whatever delivers them. */
class ServiceErrors {
    private val _errors = eventFlow<ServiceError>()

    val errors: SharedFlow<ServiceError> = _errors.asSharedFlow()

    fun publish(error: ServiceError) {
        val _ = _errors.tryEmit(error)
    }
}
