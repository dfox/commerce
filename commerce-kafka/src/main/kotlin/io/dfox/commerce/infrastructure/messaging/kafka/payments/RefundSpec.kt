package io.dfox.commerce.infrastructure.messaging.kafka.payments

import io.dfox.commerce.domain.payments.published.PaymentsIntegrationEvent
import io.dfox.commerce.infrastructure.avro.PaymentsAvro
import io.dfox.commerce.infrastructure.messaging.TopicSpecs
import io.dfox.commerce.infrastructure.messaging.kafka.AggregateSpec
import io.dfox.commerce.infrastructure.messaging.kafka.StoredEvent

/**
 * Each refund's outcome, by its reference, which is what payments tells the other contexts, so
 * its topic is where it's saved. The first outcome for a reference is the one that stands, so a
 * second is refused as an aggregate that exists.
 */
internal object RefundSpec {
    /** How refunds' outcomes are saved */
    val spec = AggregateSpec<PaymentsIntegrationEvent, PaymentsIntegrationEvent>(
        name = TopicSpecs.payments.name,
        events = PaymentsAvro,
        state = StoredEvent(PaymentsAvro),
        keyOf = PaymentsIntegrationEvent::reference,
        sequenceNumberOf = { 0 },
        creates = { true },
        versionOf = { 0 },
        apply = { _, event -> event }
    )
}
