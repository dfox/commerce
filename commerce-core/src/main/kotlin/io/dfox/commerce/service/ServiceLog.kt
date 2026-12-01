package io.dfox.commerce.service

/**
 * Where a service reports what it did and every error it returned, for the people running it.
 * Whatever is behind it, such as a topic on a broker, is infrastructure's choice.
 */
interface ServiceLog {
    /**
     * Reports something a service did.
     *
     * @param event what it did
     */
    suspend fun recordEvent(event: ServiceEvent)

    /**
     * Reports an error a service returned, or a run of background work that failed.
     *
     * @param error the error
     */
    suspend fun recordError(error: ServiceError)
}
