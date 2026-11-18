package io.dfox.commerce.service

import java.util.concurrent.CopyOnWriteArrayList

/** Keeps what a service reports, in order, so a test can check it */
class RecordingServiceLog : ServiceLog {
    private val recordedEvents = CopyOnWriteArrayList<ServiceEvent>()

    private val recordedErrors = CopyOnWriteArrayList<ServiceError>()

    val events: List<ServiceEvent>
        get() = recordedEvents.toList()

    val errors: List<ServiceError>
        get() = recordedErrors.toList()

    override suspend fun recordEvent(event: ServiceEvent) {
        recordedEvents.add(event)
    }

    override suspend fun recordError(error: ServiceError) {
        recordedErrors.add(error)
    }
}
