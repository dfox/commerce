package io.dfox.commerce.infrastructure.messaging.kafka

import com.github.michaelbull.result.Result
import com.github.michaelbull.result.map
import io.dfox.commerce.domain.inventory.published.InventoryIntegrationEvent
import io.dfox.commerce.domain.inventory.published.StockRestocked
import io.dfox.commerce.infrastructure.avro.InventoryAvro
import io.dfox.commerce.infrastructure.avro.StoredMapping
import io.dfox.commerce.infrastructure.messaging.EventDecodeFailed
import io.dfox.commerce.infrastructure.messaging.TopicSpecs
import org.apache.avro.specific.SpecificRecord

/**
 * Each finished restock, which is what inventory tells the other contexts, so its topic is where
 * it's saved, and saving it is publishing it. A restock is only ever created, so one that's
 * recorded already is refused as an aggregate that exists.
 */
internal object RestockSpec {
    val spec = AggregateSpec<InventoryIntegrationEvent, StockRestocked>(
        name = TopicSpecs.inventory.name,
        events = InventoryAvro,
        state = StoredRestock,
        keyOf = InventoryIntegrationEvent::key,
        sequenceNumberOf = { 0 },
        creates = { true },
        versionOf = { 0 },
        apply = { _, event -> restockOf(event) }
    )

    private fun restockOf(event: InventoryIntegrationEvent): StockRestocked =
        when (event) {
            is StockRestocked -> event
        }

    /** A restock is kept as its own event */
    private object StoredRestock : StoredMapping<StockRestocked> {
        override fun toAvro(value: StockRestocked): SpecificRecord = InventoryAvro.toAvro(value)

        override fun fromAvro(record: Any): Result<StockRestocked, EventDecodeFailed> = InventoryAvro.fromAvro(record).map(::restockOf)
    }
}
