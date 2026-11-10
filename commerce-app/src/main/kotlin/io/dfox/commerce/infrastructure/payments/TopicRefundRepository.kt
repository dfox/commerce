package io.dfox.commerce.infrastructure.payments

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import io.dfox.commerce.domain.payments.RefundAlreadyRecorded
import io.dfox.commerce.domain.payments.RefundRepository
import io.dfox.commerce.domain.payments.RefundRepositoryError
import io.dfox.commerce.domain.payments.published.PaymentsIntegrationEvent
import io.dfox.commerce.infrastructure.messaging.AggregateLog
import io.dfox.commerce.infrastructure.messaging.InMemoryEventLog
import io.dfox.commerce.infrastructure.messaging.InMemoryLogTransactions
import io.dfox.commerce.infrastructure.messaging.TopicRepository
import io.dfox.commerce.infrastructure.messaging.TopicSpecs
import java.util.concurrent.ConcurrentHashMap

/**
 * Each refund's outcome, by its reference. An outcome is what payments tells the other contexts,
 * so the payments topic is where it's saved, and saving it is publishing it.
 */
class TopicRefundRepository(
    payments: AggregateLog<PaymentsIntegrationEvent> = AggregateLog(InMemoryEventLog(TopicSpecs.payments), InMemoryLogTransactions)
) : TopicRepository<String, PaymentsIntegrationEvent>(payments, PaymentsIntegrationEvent::reference), RefundRepository {

    private val outcomes = ConcurrentHashMap<String, PaymentsIntegrationEvent>()

    override suspend fun findByReference(reference: String): PaymentsIntegrationEvent? =
        read(reference) { outcomes[reference] }

    override suspend fun save(outcome: PaymentsIntegrationEvent): Result<Unit, RefundRepositoryError> =
        withLock(outcome.reference) {
            if (outcomes.containsKey(outcome.reference)) {
                Err(RefundAlreadyRecorded(outcome.reference))
            }
            else {
                record(outcome)
                Ok(Unit)
            }
        }

    override fun apply(event: PaymentsIntegrationEvent) {
        val _ = outcomes.putIfAbsent(event.reference, event)
    }

    override fun forget(key: String) {
        val _ = outcomes.remove(key)
    }
}
