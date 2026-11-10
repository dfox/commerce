package io.dfox.commerce.infrastructure.messaging.kafka

import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import io.dfox.commerce.domain.inventory.published.InventoryIntegrationEvent
import io.dfox.commerce.domain.inventory.published.RestockId
import io.dfox.commerce.domain.inventory.published.StockRestocked
import io.dfox.commerce.infrastructure.messaging.EventDecodeFailed
import org.apache.avro.specific.SpecificRecord
import io.dfox.commerce.avro.inventory.StockRestocked as AvroStockRestocked

/** Inventory's integration events, which other contexts read */
internal object InventoryAvro : AvroMapping<InventoryIntegrationEvent> {

    override fun toAvro(event: InventoryIntegrationEvent): SpecificRecord =
        when (event) {
            is StockRestocked -> AvroStockRestocked.newBuilder()
                .setRestockId(event.restockId.value.toAvro())
                .build()
        }

    override fun fromAvro(record: Any): Result<InventoryIntegrationEvent, EventDecodeFailed> =
        when (record) {
            is AvroStockRestocked -> Ok(StockRestocked(RestockId(record.restockId.toUuid())))
            else -> unknown(record)
        }
}
