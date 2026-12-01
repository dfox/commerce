package io.dfox.commerce.infrastructure.messaging.kafka

import io.dfox.commerce.infrastructure.avro.AvroMapping

/**
 * What other contexts hear of an aggregate's events. It's written in the same transaction as the
 * event, so it's published exactly once, and no translator has to read the aggregate's topic to
 * publish it.
 *
 * @property topic the topic it goes to
 * @property mapping how it's written
 * @property keyOf the key it goes under
 * @property translate the integration event for an event, or null if other contexts don't hear of it
 */
internal class Publication<E : Any, I : Any>(
    val topic: String,
    val mapping: AvroMapping<I>,
    val keyOf: (I) -> String,
    val translate: (E) -> I?
)
