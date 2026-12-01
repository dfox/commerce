package io.dfox.commerce.domain.payments

import com.github.michaelbull.result.Result
import io.dfox.commerce.domain.payments.published.PaymentsIntegrationEvent

/**
 * What came of each refund, by the caller's reference. Recording an outcome also publishes it, in
 * the same step, which is how sales hears of it.
 */
interface RefundRepository {
    /**
     * Finds what came of a refund.
     *
     * @param reference the caller's name for the refund
     * @return the outcome, or null if there's none yet
     */
    suspend fun findByReference(reference: String): PaymentsIntegrationEvent?

    /**
     * Records what came of a refund, which publishes it.
     *
     * @param event the outcome
     * @return nothing if it's recorded, or [RefundAlreadyRecorded] if its reference has one
     * already, which a repeated handler can find
     */
    suspend fun save(event: PaymentsIntegrationEvent): Result<Unit, RefundRepositoryError>
}
