package io.dfox.commerce.infrastructure.messaging.kafka

import io.dfox.commerce.domain.sales.published.SalesIntegrationEvent
import io.dfox.commerce.infrastructure.avro.SalesAvro
import io.dfox.commerce.infrastructure.messaging.TopicSpecs

/** What sales tells the other contexts of [translate]'s events, on the sales topic */
internal fun <E : Any> salesPublication(translate: (E) -> SalesIntegrationEvent?): Publication<E, SalesIntegrationEvent> =
    Publication(TopicSpecs.sales.name, SalesAvro, SalesIntegrationEvent::key, translate)
