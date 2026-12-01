package io.dfox.commerce.infrastructure.avro

import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import com.github.michaelbull.result.map
import io.dfox.commerce.domain.operations.deadletter.DeadLetter
import io.dfox.commerce.domain.operations.deadletter.DeadLetterId
import io.dfox.commerce.domain.operations.deadletter.DeadLetterStatus
import io.dfox.commerce.infrastructure.messaging.EventDecodeFailed
import org.apache.avro.specific.SpecificRecord
import kotlin.time.Instant
import io.dfox.commerce.avro.stored.DeadLetter as AvroDeadLetter
import io.dfox.commerce.avro.stored.DeadLetterStatus as AvroDeadLetterStatus

/** The mapping for a dead letter's current state */
object StoredDeadLetterAvro : StoredMapping<DeadLetter> {

    override fun toAvro(value: DeadLetter): SpecificRecord =
        AvroDeadLetter.newBuilder()
            .setDeadLetterId(value.id.value.toAvro())
            .setVersion(value.version)
            .setSubscription(value.subscription)
            .setSource(value.source)
            .setPosition(value.position)
            .setKey(value.key)
            .setEventType(value.eventType)
            .setReason(value.reason)
            .setAttempts(value.attempts)
            .setFailedReplays(value.failedReplays)
            .setDeadLetteredAt(value.deadLetteredAt.toAvro())
            .setStatus(
                when (value.status) {
                    DeadLetterStatus.Waiting -> AvroDeadLetterStatus.WAITING
                    is DeadLetterStatus.Replayed -> AvroDeadLetterStatus.REPLAYED
                    is DeadLetterStatus.Dismissed -> AvroDeadLetterStatus.DISMISSED
                }
            )
            .setClosedAt(
                when (val status = value.status) {
                    DeadLetterStatus.Waiting -> null
                    is DeadLetterStatus.Replayed -> status.at.toAvro()
                    is DeadLetterStatus.Dismissed -> status.at.toAvro()
                }
            )
            .setDismissalReason((value.status as? DeadLetterStatus.Dismissed)?.reason?.value)
            .build()

    override fun fromAvro(record: Any): Result<DeadLetter, EventDecodeFailed> =
        when (record) {
            is AvroDeadLetter -> record.toStatus().map { status ->
                DeadLetter.restore(
                    id = DeadLetterId(record.deadLetterId.toUuid()),
                    version = record.version,
                    subscription = record.subscription,
                    source = record.source,
                    position = record.position,
                    key = record.key,
                    eventType = record.eventType,
                    reason = record.reason,
                    attempts = record.attempts,
                    failedReplays = record.failedReplays,
                    deadLetteredAt = record.deadLetteredAt.toInstant(),
                    status = status
                )
            }
            else -> unknown(record)
        }

    private fun AvroDeadLetter.toStatus(): Result<DeadLetterStatus, EventDecodeFailed> =
        when (status) {
            AvroDeadLetterStatus.WAITING -> Ok(DeadLetterStatus.Waiting)
            AvroDeadLetterStatus.REPLAYED -> Ok(DeadLetterStatus.Replayed(closedAt()))
            AvroDeadLetterStatus.DISMISSED ->
                (dismissalReason ?: throw IllegalStateException("Dismissed dead letter $deadLetterId has no reason"))
                    .toDismissalReason()
                    .map { reason -> DeadLetterStatus.Dismissed(reason, closedAt()) }
        }

    private fun AvroDeadLetter.closedAt(): Instant =
        closedAt?.toInstant() ?: throw IllegalStateException("Closed dead letter $deadLetterId has no time it closed")
}
