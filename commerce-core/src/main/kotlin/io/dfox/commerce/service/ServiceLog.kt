package io.dfox.commerce.service

/**
 * Where a service reports what it did and every error it returned, for the people running it.
 * Whatever is behind it, such as a topic on a broker, is infrastructure's choice.
 */
interface ServiceLog {
    suspend fun recordEvent(event: ServiceEvent)

    suspend fun recordError(error: ServiceError)
}
