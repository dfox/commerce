package io.dfox.commerce.infrastructure.payments

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import io.dfox.commerce.domain.payments.RefundAlreadyRecorded
import io.dfox.commerce.domain.payments.RefundRepository
import io.dfox.commerce.domain.payments.RefundRepositoryError
import io.dfox.commerce.domain.payments.published.PaymentsIntegrationEvent
import io.dfox.commerce.infrastructure.messaging.InMemoryOutbox
import io.dfox.commerce.infrastructure.messaging.Outbox
import java.util.concurrent.ConcurrentHashMap

/** Each outcome is recorded and published to payments' [outbox] in one step, inside [ConcurrentHashMap.compute] */
class InMemoryRefundRepository(
    private val outbox: Outbox<PaymentsIntegrationEvent> = InMemoryOutbox("payments")
) : RefundRepository {

    private val outcomes = ConcurrentHashMap<String, PaymentsIntegrationEvent>()

    override suspend fun findByReference(reference: String): PaymentsIntegrationEvent? = outcomes[reference]

    override suspend fun save(outcome: PaymentsIntegrationEvent): Result<Unit, RefundRepositoryError> {
        var result: Result<Unit, RefundRepositoryError> = Ok(Unit)
        val _ = outcomes.compute(outcome.reference) { _, existing ->
            if (existing != null) {
                result = Err(RefundAlreadyRecorded(outcome.reference))
                existing
            }
            else {
                outbox.append(outcome)
                outcome
            }
        }
        return result
    }
}
