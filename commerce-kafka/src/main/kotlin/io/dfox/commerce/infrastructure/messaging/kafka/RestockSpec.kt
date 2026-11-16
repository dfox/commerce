package io.dfox.commerce.infrastructure.messaging.kafka

import io.dfox.commerce.domain.inventory.published.InventoryIntegrationEvent
import io.dfox.commerce.infrastructure.avro.InventoryAvro
import io.dfox.commerce.infrastructure.messaging.TopicSpecs

/**
 * Each finished restock, which is what inventory tells the other contexts, so its topic is where
 * it's saved, and saving it is publishing it. A restock is only ever created, so one that's
 * recorded already is refused as an aggregate that exists.
 */
internal object RestockSpec {
    val spec = AggregateSpec<InventoryIntegrationEvent, InventoryIntegrationEvent>(
        name = TopicSpecs.inventory.name,
        events = InventoryAvro,
        state = StoredEvent(InventoryAvro),
        keyOf = InventoryIntegrationEvent::key,
        sequenceNumberOf = { 0 },
        creates = { true },
        versionOf = { 0 },
        apply = { _, event -> event }
    )
}
