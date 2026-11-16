package io.dfox.commerce.infrastructure.messaging.kafka

import io.dfox.commerce.infrastructure.avro.AvroMapping

/**
 * What other contexts hear of an aggregate's events: [translate] gives the integration event for
 * one, if they hear of it at all, which goes to [topic] under [keyOf], written as [mapping] writes
 * it. It's written in the same transaction as the event, so it's published exactly once, and no
 * translator has to read the aggregate's topic to publish it.
 */
internal class Publication<E : Any, I : Any>(
    val topic: String,
    val mapping: AvroMapping<I>,
    val keyOf: (I) -> String,
    val translate: (E) -> I?
)
