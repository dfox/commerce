package io.dfox.commerce.infrastructure.messaging.kafka

import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.inventory.InventoryEvent
import io.dfox.commerce.domain.inventory.ReleaseReason
import io.dfox.commerce.domain.inventory.StockCommitted
import io.dfox.commerce.domain.inventory.StockPinned
import io.dfox.commerce.domain.inventory.StockUnpinned
import io.dfox.commerce.domain.inventory.StockReceived
import io.dfox.commerce.domain.inventory.StockReleased
import io.dfox.commerce.domain.inventory.StockRemoved
import io.dfox.commerce.domain.inventory.StockReserved
import io.dfox.commerce.domain.inventory.StockReturned
import io.dfox.commerce.domain.inventory.published.ReservationId
import io.dfox.commerce.domain.inventory.published.RestockId
import io.dfox.commerce.infrastructure.messaging.EventDecodeFailed
import org.apache.avro.specific.SpecificRecord
import io.dfox.commerce.avro.stock.ReleaseReason as AvroReleaseReason
import io.dfox.commerce.avro.stock.StockCommitted as AvroStockCommitted
import io.dfox.commerce.avro.stock.StockPinned as AvroStockPinned
import io.dfox.commerce.avro.stock.StockUnpinned as AvroStockUnpinned
import io.dfox.commerce.avro.stock.StockReceived as AvroStockReceived
import io.dfox.commerce.avro.stock.StockReleased as AvroStockReleased
import io.dfox.commerce.avro.stock.StockRemoved as AvroStockRemoved
import io.dfox.commerce.avro.stock.StockReserved as AvroStockReserved
import io.dfox.commerce.avro.stock.StockReturned as AvroStockReturned

/** A product's stock changing */
internal object StockAvro : AvroMapping<InventoryEvent> {

    override fun toAvro(event: InventoryEvent): SpecificRecord =
        when (event) {
            is StockReceived -> AvroStockReceived.newBuilder()
                .setProductId(event.productId.value.toAvro())
                .setSequenceNumber(event.sequenceNumber)
                .setCreatedAt(event.createdAt.toAvro())
                .setQuantity(event.quantity)
                .build()
            is StockRemoved -> AvroStockRemoved.newBuilder()
                .setProductId(event.productId.value.toAvro())
                .setSequenceNumber(event.sequenceNumber)
                .setCreatedAt(event.createdAt.toAvro())
                .setQuantity(event.quantity)
                .build()
            is StockReserved -> AvroStockReserved.newBuilder()
                .setProductId(event.productId.value.toAvro())
                .setSequenceNumber(event.sequenceNumber)
                .setCreatedAt(event.createdAt.toAvro())
                .setQuantity(event.quantity)
                .setReservationId(event.reservationId.value.toAvro())
                .setExpiresAt(event.expiresAt.toAvro())
                .build()
            is StockPinned -> AvroStockPinned.newBuilder()
                .setProductId(event.productId.value.toAvro())
                .setSequenceNumber(event.sequenceNumber)
                .setCreatedAt(event.createdAt.toAvro())
                .setQuantity(event.quantity)
                .setReservationId(event.reservationId.value.toAvro())
                .build()
            is StockUnpinned -> AvroStockUnpinned.newBuilder()
                .setProductId(event.productId.value.toAvro())
                .setSequenceNumber(event.sequenceNumber)
                .setCreatedAt(event.createdAt.toAvro())
                .setQuantity(event.quantity)
                .setReservationId(event.reservationId.value.toAvro())
                .build()
            is StockReturned -> AvroStockReturned.newBuilder()
                .setProductId(event.productId.value.toAvro())
                .setSequenceNumber(event.sequenceNumber)
                .setCreatedAt(event.createdAt.toAvro())
                .setQuantity(event.quantity)
                .setRestockId(event.restockId.value.toAvro())
                .build()
            is StockReleased -> AvroStockReleased.newBuilder()
                .setProductId(event.productId.value.toAvro())
                .setSequenceNumber(event.sequenceNumber)
                .setCreatedAt(event.createdAt.toAvro())
                .setQuantity(event.quantity)
                .setReservationId(event.reservationId.value.toAvro())
                .setReason(event.reason.toAvro())
                .build()
            is StockCommitted -> AvroStockCommitted.newBuilder()
                .setProductId(event.productId.value.toAvro())
                .setSequenceNumber(event.sequenceNumber)
                .setCreatedAt(event.createdAt.toAvro())
                .setQuantity(event.quantity)
                .setReservationId(event.reservationId.value.toAvro())
                .build()
        }

    override fun fromAvro(record: Any): Result<InventoryEvent, EventDecodeFailed> =
        when (record) {
            is AvroStockReceived -> Ok(
                StockReceived(
                    productId = ProductId(record.productId.toUuid()),
                    sequenceNumber = record.sequenceNumber,
                    createdAt = record.createdAt.toInstant(),
                    quantity = record.quantity
                )
            )
            is AvroStockRemoved -> Ok(
                StockRemoved(
                    productId = ProductId(record.productId.toUuid()),
                    sequenceNumber = record.sequenceNumber,
                    createdAt = record.createdAt.toInstant(),
                    quantity = record.quantity
                )
            )
            is AvroStockReserved -> Ok(
                StockReserved(
                    productId = ProductId(record.productId.toUuid()),
                    sequenceNumber = record.sequenceNumber,
                    createdAt = record.createdAt.toInstant(),
                    quantity = record.quantity,
                    reservationId = ReservationId(record.reservationId.toUuid()),
                    expiresAt = record.expiresAt.toInstant()
                )
            )
            is AvroStockPinned -> Ok(
                StockPinned(
                    productId = ProductId(record.productId.toUuid()),
                    sequenceNumber = record.sequenceNumber,
                    createdAt = record.createdAt.toInstant(),
                    quantity = record.quantity,
                    reservationId = ReservationId(record.reservationId.toUuid())
                )
            )
            is AvroStockUnpinned -> Ok(
                StockUnpinned(
                    productId = ProductId(record.productId.toUuid()),
                    sequenceNumber = record.sequenceNumber,
                    createdAt = record.createdAt.toInstant(),
                    quantity = record.quantity,
                    reservationId = ReservationId(record.reservationId.toUuid())
                )
            )
            is AvroStockReturned -> Ok(
                StockReturned(
                    productId = ProductId(record.productId.toUuid()),
                    sequenceNumber = record.sequenceNumber,
                    createdAt = record.createdAt.toInstant(),
                    quantity = record.quantity,
                    restockId = RestockId(record.restockId.toUuid())
                )
            )
            is AvroStockReleased -> Ok(
                StockReleased(
                    productId = ProductId(record.productId.toUuid()),
                    sequenceNumber = record.sequenceNumber,
                    createdAt = record.createdAt.toInstant(),
                    quantity = record.quantity,
                    reservationId = ReservationId(record.reservationId.toUuid()),
                    reason = record.reason.toReleaseReason()
                )
            )
            is AvroStockCommitted -> Ok(
                StockCommitted(
                    productId = ProductId(record.productId.toUuid()),
                    sequenceNumber = record.sequenceNumber,
                    createdAt = record.createdAt.toInstant(),
                    quantity = record.quantity,
                    reservationId = ReservationId(record.reservationId.toUuid())
                )
            )
            else -> unknown(record)
        }

    private fun ReleaseReason.toAvro(): AvroReleaseReason =
        when (this) {
            ReleaseReason.REQUESTED -> AvroReleaseReason.REQUESTED
            ReleaseReason.EXPIRED -> AvroReleaseReason.EXPIRED
        }

    private fun AvroReleaseReason.toReleaseReason(): ReleaseReason =
        when (this) {
            AvroReleaseReason.REQUESTED -> ReleaseReason.REQUESTED
            AvroReleaseReason.EXPIRED -> ReleaseReason.EXPIRED
        }
}
