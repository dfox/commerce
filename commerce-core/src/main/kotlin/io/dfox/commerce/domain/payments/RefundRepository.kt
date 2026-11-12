package io.dfox.commerce.domain.payments

import com.github.michaelbull.result.Result
import io.dfox.commerce.domain.payments.published.PaymentsIntegrationEvent

/**
 * What came of each refund, by the caller's reference. Recording an outcome also publishes it, in
 * the same step, which is how sales hears of it.
 */
interface RefundRepository {
    /** The outcome recorded for [reference], or null if there's none yet */
    suspend fun findByReference(reference: String): PaymentsIntegrationEvent?

    /** Records [event], an outcome, unless its reference has one already, which a repeated handler can find */
    suspend fun save(event: PaymentsIntegrationEvent): Result<Unit, RefundRepositoryError>
}
