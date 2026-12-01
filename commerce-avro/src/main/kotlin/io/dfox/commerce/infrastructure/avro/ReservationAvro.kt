package io.dfox.commerce.infrastructure.avro

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import com.github.michaelbull.result.combine
import com.github.michaelbull.result.map
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.inventory.ReleaseReason
import io.dfox.commerce.domain.inventory.ReservationCommitted
import io.dfox.commerce.domain.inventory.ReservationEvent
import io.dfox.commerce.domain.inventory.ReservationHeld
import io.dfox.commerce.domain.inventory.ReservationLine
import io.dfox.commerce.domain.inventory.ReservationPinned
import io.dfox.commerce.domain.inventory.ReservationReleased
import io.dfox.commerce.domain.inventory.ReservationRequested
import io.dfox.commerce.domain.inventory.ReservationUnpinned
import io.dfox.commerce.domain.inventory.published.ReservationId
import io.dfox.commerce.infrastructure.messaging.EventDecodeFailed
import org.apache.avro.specific.SpecificRecord
import io.dfox.commerce.avro.reservations.ReleaseReason as AvroReleaseReason
import io.dfox.commerce.avro.reservations.ReservationCommitted as AvroReservationCommitted
import io.dfox.commerce.avro.reservations.ReservationHeld as AvroReservationHeld
import io.dfox.commerce.avro.reservations.ReservationLine as AvroReservationLine
import io.dfox.commerce.avro.reservations.ReservationPinned as AvroReservationPinned
import io.dfox.commerce.avro.reservations.ReservationReleased as AvroReservationReleased
import io.dfox.commerce.avro.reservations.ReservationRequested as AvroReservationRequested
import io.dfox.commerce.avro.reservations.ReservationUnpinned as AvroReservationUnpinned

/** The mapping for a reservation's events, which say how far it has got across its products */
object ReservationAvro : AvroMapping<ReservationEvent> {

    override fun toAvro(event: ReservationEvent): SpecificRecord =
        when (event) {
            is ReservationRequested -> AvroReservationRequested.newBuilder()
                .setReservationId(event.reservationId.value.toAvro())
                .setCreatedAt(event.createdAt.toAvro())
                .setHolder(event.holder)
                .setLines(event.lines.map { it.toAvro() })
                .setExpiresAt(event.expiresAt.toAvro())
                .build()
            is ReservationHeld -> AvroReservationHeld.newBuilder()
                .setReservationId(event.reservationId.value.toAvro())
                .setSequenceNumber(event.sequenceNumber)
                .setCreatedAt(event.createdAt.toAvro())
                .build()
            is ReservationPinned -> AvroReservationPinned.newBuilder()
                .setReservationId(event.reservationId.value.toAvro())
                .setSequenceNumber(event.sequenceNumber)
                .setCreatedAt(event.createdAt.toAvro())
                .build()
            is ReservationUnpinned -> AvroReservationUnpinned.newBuilder()
                .setReservationId(event.reservationId.value.toAvro())
                .setSequenceNumber(event.sequenceNumber)
                .setCreatedAt(event.createdAt.toAvro())
                .build()
            is ReservationCommitted -> AvroReservationCommitted.newBuilder()
                .setReservationId(event.reservationId.value.toAvro())
                .setSequenceNumber(event.sequenceNumber)
                .setCreatedAt(event.createdAt.toAvro())
                .build()
            is ReservationReleased -> AvroReservationReleased.newBuilder()
                .setReservationId(event.reservationId.value.toAvro())
                .setSequenceNumber(event.sequenceNumber)
                .setCreatedAt(event.createdAt.toAvro())
                .setReason(
                    when (event.reason) {
                        ReleaseReason.REQUESTED -> AvroReleaseReason.REQUESTED
                        ReleaseReason.EXPIRED -> AvroReleaseReason.EXPIRED
                    }
                )
                .build()
        }

    override fun fromAvro(record: Any): Result<ReservationEvent, EventDecodeFailed> =
        when (record) {
            is AvroReservationRequested ->
                record.lines.map { it.toReservationLine() }.combine().map { lines ->
                    ReservationRequested(
                        reservationId = ReservationId(record.reservationId.toUuid()),
                        createdAt = record.createdAt.toInstant(),
                        holder = record.holder,
                        lines = lines,
                        expiresAt = record.expiresAt.toInstant()
                    )
                }
            is AvroReservationHeld -> Ok(
                ReservationHeld(ReservationId(record.reservationId.toUuid()), record.sequenceNumber, record.createdAt.toInstant())
            )
            is AvroReservationPinned -> Ok(
                ReservationPinned(ReservationId(record.reservationId.toUuid()), record.sequenceNumber, record.createdAt.toInstant())
            )
            is AvroReservationUnpinned -> Ok(
                ReservationUnpinned(ReservationId(record.reservationId.toUuid()), record.sequenceNumber, record.createdAt.toInstant())
            )
            is AvroReservationCommitted -> Ok(
                ReservationCommitted(ReservationId(record.reservationId.toUuid()), record.sequenceNumber, record.createdAt.toInstant())
            )
            is AvroReservationReleased -> Ok(
                ReservationReleased(
                    ReservationId(record.reservationId.toUuid()),
                    record.sequenceNumber,
                    record.createdAt.toInstant(),
                    reason = when (record.reason) {
                        AvroReleaseReason.REQUESTED -> ReleaseReason.REQUESTED
                        AvroReleaseReason.EXPIRED -> ReleaseReason.EXPIRED
                    }
                )
            )
            else -> unknown(record)
        }
}

/**
 * Writes a reservation's line.
 *
 * @return the line's record
 */
internal fun ReservationLine.toAvro(): AvroReservationLine = AvroReservationLine(productId.value.toAvro(), quantity)

/**
 * Reads a reservation's line, checking its quantity as the domain checks it, since the bytes come
 * from outside.
 *
 * @return the line, or an [EventDecodeFailed] if its quantity is less than 1
 */
internal fun AvroReservationLine.toReservationLine(): Result<ReservationLine, EventDecodeFailed> =
    if (quantity < 1) {
        Err(EventDecodeFailed("A reservation line can't hold $quantity"))
    }
    else {
        Ok(ReservationLine(ProductId(productId.toUuid()), quantity))
    }
