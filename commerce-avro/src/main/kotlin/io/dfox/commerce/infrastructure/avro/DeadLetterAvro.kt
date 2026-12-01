package io.dfox.commerce.infrastructure.avro

import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import com.github.michaelbull.result.map
import com.github.michaelbull.result.mapError
import io.dfox.commerce.domain.operations.deadletter.DeadLetterDismissed
import io.dfox.commerce.domain.operations.deadletter.DeadLetterEvent
import io.dfox.commerce.domain.operations.deadletter.DeadLetterId
import io.dfox.commerce.domain.operations.deadletter.DeadLetterReplayFailed
import io.dfox.commerce.domain.operations.deadletter.DeadLetterReplayed
import io.dfox.commerce.domain.operations.deadletter.DeadLettered
import io.dfox.commerce.domain.operations.deadletter.DismissalReason
import io.dfox.commerce.infrastructure.messaging.EventDecodeFailed
import org.apache.avro.specific.SpecificRecord
import io.dfox.commerce.avro.deadletters.DeadLetterDismissed as AvroDeadLetterDismissed
import io.dfox.commerce.avro.deadletters.DeadLetterReplayFailed as AvroDeadLetterReplayFailed
import io.dfox.commerce.avro.deadletters.DeadLetterReplayed as AvroDeadLetterReplayed
import io.dfox.commerce.avro.deadletters.DeadLettered as AvroDeadLettered

/** The mapping for the dead letters' events, which say what happened to each record a subscription gave up on */
object DeadLetterAvro : AvroMapping<DeadLetterEvent> {

    override fun toAvro(event: DeadLetterEvent): SpecificRecord =
        when (event) {
            is DeadLettered -> AvroDeadLettered.newBuilder()
                .setDeadLetterId(event.deadLetterId.value.toAvro())
                .setCreatedAt(event.createdAt.toAvro())
                .setSubscription(event.subscription)
                .setSource(event.source)
                .setPosition(event.position)
                .setKey(event.key)
                .setEventType(event.eventType)
                .setReason(event.reason)
                .setAttempts(event.attempts)
                .build()
            is DeadLetterReplayed -> AvroDeadLetterReplayed.newBuilder()
                .setDeadLetterId(event.deadLetterId.value.toAvro())
                .setSequenceNumber(event.sequenceNumber)
                .setCreatedAt(event.createdAt.toAvro())
                .build()
            is DeadLetterReplayFailed -> AvroDeadLetterReplayFailed.newBuilder()
                .setDeadLetterId(event.deadLetterId.value.toAvro())
                .setSequenceNumber(event.sequenceNumber)
                .setCreatedAt(event.createdAt.toAvro())
                .setReason(event.reason)
                .build()
            is DeadLetterDismissed -> AvroDeadLetterDismissed.newBuilder()
                .setDeadLetterId(event.deadLetterId.value.toAvro())
                .setSequenceNumber(event.sequenceNumber)
                .setCreatedAt(event.createdAt.toAvro())
                .setReason(event.reason.value)
                .build()
        }

    override fun fromAvro(record: Any): Result<DeadLetterEvent, EventDecodeFailed> =
        when (record) {
            is AvroDeadLettered -> Ok(
                DeadLettered(
                    deadLetterId = DeadLetterId(record.deadLetterId.toUuid()),
                    createdAt = record.createdAt.toInstant(),
                    subscription = record.subscription,
                    source = record.source,
                    position = record.position,
                    key = record.key,
                    eventType = record.eventType,
                    reason = record.reason,
                    attempts = record.attempts
                )
            )
            is AvroDeadLetterReplayed -> Ok(
                DeadLetterReplayed(DeadLetterId(record.deadLetterId.toUuid()), record.sequenceNumber, record.createdAt.toInstant())
            )
            is AvroDeadLetterReplayFailed -> Ok(
                DeadLetterReplayFailed(
                    DeadLetterId(record.deadLetterId.toUuid()),
                    record.sequenceNumber,
                    record.createdAt.toInstant(),
                    record.reason
                )
            )
            is AvroDeadLetterDismissed ->
                record.reason.toDismissalReason().map { reason ->
                    DeadLetterDismissed(
                        DeadLetterId(record.deadLetterId.toUuid()),
                        record.sequenceNumber,
                        record.createdAt.toInstant(),
                        reason
                    )
                }
            else -> unknown(record)
        }
}

/**
 * Reads why a dead letter was dismissed, checking it as the domain checks it.
 *
 * @return the reason, or an [EventDecodeFailed] if the domain refuses it
 */
internal fun String.toDismissalReason(): Result<DismissalReason, EventDecodeFailed> =
    DismissalReason.of(this).mapError { error -> EventDecodeFailed("Invalid dismissal reason: $error") }
