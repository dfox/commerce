package io.dfox.commerce.infrastructure.payments

import io.dfox.commerce.infrastructure.avro.PaymentsAvro
import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import io.dfox.commerce.domain.payments.RefundAlreadyRecorded
import io.dfox.commerce.domain.payments.RefundRepository
import io.dfox.commerce.domain.payments.RefundRepositoryError
import io.dfox.commerce.domain.payments.published.PaymentsIntegrationEvent
import io.dfox.commerce.infrastructure.messaging.AggregateLog
import io.dfox.commerce.infrastructure.messaging.InMemoryEventLog
import io.dfox.commerce.infrastructure.messaging.StoreBatch
import io.dfox.commerce.infrastructure.messaging.EventSourcedAggregateRepository
import io.dfox.commerce.infrastructure.messaging.TopicSpecs
import io.dfox.commerce.infrastructure.store.InMemoryStore
import io.dfox.commerce.infrastructure.store.Store
import io.dfox.commerce.infrastructure.store.ValueSpec

/**
 * Each refund's outcome, by its reference. An outcome is what payments tells the other contexts,
 * so the payments topic is where it's saved, and saving it is publishing it.
 */
class EventSourcedRefundRepository(
    payments: AggregateLog<PaymentsIntegrationEvent> = AggregateLog(InMemoryEventLog(TopicSpecs.payments)),
    store: Store = InMemoryStore()
) : EventSourcedAggregateRepository<String, PaymentsIntegrationEvent, RefundRepositoryError>(
    aggregates = payments,
    store,
    keyOf = PaymentsIntegrationEvent::reference,
    mapping = PaymentsAvro,
    family = RefundRepositoryError::class
), RefundRepository {

    override suspend fun findByReference(reference: String): PaymentsIntegrationEvent? =
        read(reference) { store.find(OUTCOMES, reference) }

    override suspend fun save(event: PaymentsIntegrationEvent): Result<Unit, RefundRepositoryError> =
        saving(event) {
            if (store.find(OUTCOMES, event.reference) != null) {
                Err(RefundAlreadyRecorded(event.reference))
            }
            else {
                record(event)
                Ok(Unit)
            }
        }

    // The first outcome for a reference is the one that stands
    override suspend fun readAhead(events: List<PaymentsIntegrationEvent>, batch: StoreBatch) =
        batch.readAhead(OUTCOMES, events.map { it.reference })

    override suspend fun apply(event: PaymentsIntegrationEvent, batch: StoreBatch) {
        if (batch.find(OUTCOMES, event.reference) == null) {
            batch.put(OUTCOMES, event.reference, event)
        }
    }

    companion object {
        val OUTCOMES = ValueSpec<PaymentsIntegrationEvent>("refund-outcomes")
    }
}
