package io.dfox.commerce.infrastructure.avro

import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.inventory.Hold
import io.dfox.commerce.domain.inventory.InventoryItem
import io.dfox.commerce.domain.inventory.published.ReservationId
import io.dfox.commerce.infrastructure.messaging.EventDecodeFailed
import org.apache.avro.specific.SpecificRecord
import io.dfox.commerce.avro.stored.Hold as AvroHold
import io.dfox.commerce.avro.stored.InventoryItem as AvroInventoryItem

/** The mapping for a product's stock, with what's held for each reservation */
object StoredInventoryItemAvro : StoredMapping<InventoryItem> {

    override fun toAvro(value: InventoryItem): SpecificRecord =
        AvroInventoryItem.newBuilder()
            .setProductId(value.productId.value.toAvro())
            .setVersion(value.version)
            .setOnHand(value.onHand)
            .setHolds(value.holds.map { (reservationId, hold) ->
                AvroHold.newBuilder()
                    .setReservationId(reservationId.value.toAvro())
                    .setQuantity(hold.quantity)
                    .setExpiresAt(hold.expiresAt.toAvro())
                    .setPinned(hold.pinned)
                    .build()
            })
            .setUpdatedAt(value.updatedAt?.toAvro())
            .build()

    override fun fromAvro(record: Any): Result<InventoryItem, EventDecodeFailed> =
        when (record) {
            is AvroInventoryItem -> Ok(
                InventoryItem.restore(
                    productId = ProductId(record.productId.toUuid()),
                    version = record.version,
                    onHand = record.onHand,
                    holds = record.holds.associate { hold ->
                        ReservationId(hold.reservationId.toUuid()) to
                            Hold(hold.quantity, hold.expiresAt.toInstant(), hold.pinned)
                    },
                    updatedAt = record.updatedAt?.toInstant()
                )
            )
            else -> unknown(record)
        }
}
