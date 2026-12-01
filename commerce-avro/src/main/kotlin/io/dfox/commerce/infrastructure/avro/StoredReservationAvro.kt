package io.dfox.commerce.infrastructure.avro

import com.github.michaelbull.result.Result
import com.github.michaelbull.result.combine
import com.github.michaelbull.result.map
import io.dfox.commerce.domain.inventory.ReleaseReason
import io.dfox.commerce.domain.inventory.Reservation
import io.dfox.commerce.domain.inventory.ReservationStatus
import io.dfox.commerce.domain.inventory.published.ReservationId
import io.dfox.commerce.infrastructure.messaging.EventDecodeFailed
import org.apache.avro.specific.SpecificRecord
import io.dfox.commerce.avro.reservations.ReleaseReason as AvroReleaseReason
import io.dfox.commerce.avro.stored.Reservation as AvroReservation
import io.dfox.commerce.avro.stored.ReservationStatus as AvroReservationStatus

/** The mapping for a reservation's current state */
object StoredReservationAvro : StoredMapping<Reservation> {

    override fun toAvro(value: Reservation): SpecificRecord =
        AvroReservation.newBuilder()
            .setReservationId(value.id.value.toAvro())
            .setVersion(value.version)
            .setHolder(value.holder)
            .setLines(value.lines.map { it.toAvro() })
            .setExpiresAt(value.expiresAt.toAvro())
            .setStatus(
                when (value.status) {
                    ReservationStatus.Holding -> AvroReservationStatus.HOLDING
                    ReservationStatus.Active -> AvroReservationStatus.ACTIVE
                    ReservationStatus.Pinned -> AvroReservationStatus.PINNED
                    ReservationStatus.Committed -> AvroReservationStatus.COMMITTED
                    is ReservationStatus.Released -> AvroReservationStatus.RELEASED
                }
            )
            .setReleaseReason(
                when ((value.status as? ReservationStatus.Released)?.reason) {
                    ReleaseReason.REQUESTED -> AvroReleaseReason.REQUESTED
                    ReleaseReason.EXPIRED -> AvroReleaseReason.EXPIRED
                    null -> null
                }
            )
            .setRequestedAt(value.requestedAt.toAvro())
            .build()

    override fun fromAvro(record: Any): Result<Reservation, EventDecodeFailed> =
        when (record) {
            is AvroReservation -> record.lines.map { it.toReservationLine() }.combine().map { lines ->
                Reservation.restore(
                    id = ReservationId(record.reservationId.toUuid()),
                    version = record.version,
                    holder = record.holder,
                    lines,
                    expiresAt = record.expiresAt.toInstant(),
                    status = record.toStatus(),
                    requestedAt = record.requestedAt.toInstant()
                )
            }
            else -> unknown(record)
        }

    private fun AvroReservation.toStatus(): ReservationStatus =
        when (status) {
            AvroReservationStatus.HOLDING -> ReservationStatus.Holding
            AvroReservationStatus.ACTIVE -> ReservationStatus.Active
            AvroReservationStatus.PINNED -> ReservationStatus.Pinned
            AvroReservationStatus.COMMITTED -> ReservationStatus.Committed
            AvroReservationStatus.RELEASED -> ReservationStatus.Released(
                when (releaseReason) {
                    AvroReleaseReason.REQUESTED -> ReleaseReason.REQUESTED
                    AvroReleaseReason.EXPIRED -> ReleaseReason.EXPIRED
                    null -> throw IllegalStateException("Released reservation $reservationId has no reason")
                }
            )
        }
}
