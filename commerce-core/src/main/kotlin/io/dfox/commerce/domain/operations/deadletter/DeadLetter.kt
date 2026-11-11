package io.dfox.commerce.domain.operations.deadletter

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import kotlin.time.Instant

/**
 * A record in [source] at [position] that [subscription] gave up on after [attempts] tries, and
 * moved past, so that the records behind it could go on. A person looks at it and either replays
 * it, which hands the record to the subscription again, or dismisses it with a reason.
 *
 * It holds where the record is rather than a copy of it, since the source keeps every record, so
 * a replay reads it afresh, with whatever code is running then. A record that couldn't be read,
 * such as one written with a schema this reader doesn't know, can be replayed once one that does
 * is deployed. [eventType] is null for such a record. [reason] is why the latest attempt failed,
 * and [failedReplays] counts the replays that failed too.
 */
@ConsistentCopyVisibility
data class DeadLetter private constructor(
    val id: DeadLetterId,
    val version: Int,
    val subscription: String,
    val source: String,
    val position: String,
    val key: String,
    val eventType: String?,
    val reason: String,
    val attempts: Int,
    val failedReplays: Int,
    val deadLetteredAt: Instant,
    val status: DeadLetterStatus
) {
    init {
        if (attempts < 1) {
            throw IllegalArgumentException("A dead letter failed at least once: $id, $attempts")
        }
        if (failedReplays < 0) {
            throw IllegalArgumentException("Invalid failed replays: $id, $failedReplays")
        }
    }

    companion object {
        fun create(
            id: DeadLetterId,
            subscription: String,
            source: String,
            position: String,
            key: String,
            eventType: String?,
            reason: String,
            attempts: Int,
            at: Instant
        ): DeadLettered =
            DeadLettered(
                id,
                createdAt = at,
                subscription,
                source,
                position,
                key,
                eventType,
                reason,
                attempts
            )

        fun applyCreate(event: DeadLettered): DeadLetter =
            DeadLetter(
                event.deadLetterId,
                version = 0,
                event.subscription,
                event.source,
                event.position,
                event.key,
                event.eventType,
                event.reason,
                event.attempts,
                failedReplays = 0,
                deadLetteredAt = event.createdAt,
                status = DeadLetterStatus.Waiting
            )

        /**
         * A dead letter a store kept, from the properties of one it saved. Only stores may call
         * this (enforced by SourceRulesTest), since everything else changes it through its events.
         */
        fun restore(
            id: DeadLetterId,
            version: Int,
            subscription: String,
            source: String,
            position: String,
            key: String,
            eventType: String?,
            reason: String,
            attempts: Int,
            failedReplays: Int,
            deadLetteredAt: Instant,
            status: DeadLetterStatus
        ): DeadLetter {
            if (version < 0) {
                throw IllegalArgumentException("Invalid version: $version")
            }
            return DeadLetter(
                id,
                version,
                subscription,
                source,
                position,
                key,
                eventType,
                reason,
                attempts,
                failedReplays,
                deadLetteredAt,
                status
            )
        }
    }

    /** The record was handled when it was replayed. Decided before replaying, so a closed one isn't replayed. */
    fun replayed(at: Instant): Result<DeadLetterReplayed, DeadLetterError> =
        whileWaiting { DeadLetterReplayed(id, sequenceNumber = version + 1, createdAt = at) }

    /** Replaying it failed too, for [reason], so it's still waiting */
    fun replayFailed(reason: String, at: Instant): Result<DeadLetterReplayFailed, DeadLetterError> =
        whileWaiting { DeadLetterReplayFailed(id, sequenceNumber = version + 1, createdAt = at, reason) }

    fun dismiss(reason: DismissalReason, at: Instant): Result<DeadLetterDismissed, DeadLetterError> =
        whileWaiting { DeadLetterDismissed(id, sequenceNumber = version + 1, createdAt = at, reason) }

    private fun <E : DeadLetterEvent> whileWaiting(event: () -> E): Result<E, DeadLetterError> =
        if (status == DeadLetterStatus.Waiting) Ok(event()) else Err(DeadLetterClosed(status))

    fun applyEvent(event: DeadLetterEvent): DeadLetter {
        if (event.deadLetterId != id) {
            throw IllegalStateException("Event belongs to another dead letter: DeadLetter: $id, Event: ${event.deadLetterId}")
        }
        if (event.sequenceNumber != version + 1) {
            throw IllegalStateException("Invalid sequence number: Version: $version, SequenceNumber: ${event.sequenceNumber}")
        }
        if (status != DeadLetterStatus.Waiting) {
            throw IllegalStateException("Dead letter $id is closed: $status")
        }
        val next = when (event) {
            is DeadLettered -> throw IllegalStateException("Dead letter $id was created twice")
            is DeadLetterReplayed -> copy(status = DeadLetterStatus.Replayed(event.createdAt))
            is DeadLetterReplayFailed -> copy(reason = event.reason, failedReplays = failedReplays + 1)
            is DeadLetterDismissed -> copy(status = DeadLetterStatus.Dismissed(event.reason, event.createdAt))
        }
        return next.copy(version = event.sequenceNumber)
    }
}
