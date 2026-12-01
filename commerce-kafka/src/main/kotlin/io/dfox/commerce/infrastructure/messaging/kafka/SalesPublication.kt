package io.dfox.commerce.infrastructure.messaging.kafka

import io.dfox.commerce.domain.sales.published.SalesIntegrationEvent
import io.dfox.commerce.infrastructure.avro.SalesAvro
import io.dfox.commerce.infrastructure.messaging.TopicSpecs

/**
 * Says what sales tells the other contexts of an aggregate's events, on the sales topic.
 *
 * @param translate the integration event for an event, or null if other contexts don't hear of it
 * @return the publication
 */
internal fun <E : Any> salesPublication(translate: (E) -> SalesIntegrationEvent?): Publication<E, SalesIntegrationEvent> =
    Publication(TopicSpecs.sales.name, SalesAvro, SalesIntegrationEvent::key, translate)
