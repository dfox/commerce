package io.dfox.commerce.domain.operations.deadletter

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import kotlin.time.Instant

/**
 * A record that a subscription gave up on, and moved past, so that the records behind it could go
 * on. A person looks at it and either replays it, which hands the record to the subscription again,
 * or dismisses it with a reason.
 *
 * It holds where the record is rather than a copy of it, since the source keeps every record, so
 * a replay reads it afresh, with whatever code is running then. A record that couldn't be read,
 * such as one written with a schema this reader doesn't know, can be replayed once one that does
 * is deployed.
 *
 * @property id the dead letter's ID
 * @property version the sequence number of its latest event
 * @property subscription the subscription that gave up on the record
 * @property source the topic the record is in
 * @property position where it is in [source]
 * @property key the record's key, since records with the same key must be handled in order
 * @property eventType the type of event the record holds, or null if it couldn't be read
 * @property reason why the latest attempt failed
 * @property attempts how many times the subscription tried it
 * @property failedReplays how many replays failed too
 * @property deadLetteredAt when the subscription gave up on it
 * @property status whether it's waiting, or what a person decided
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

    /** Makes dead letters, from their events or from what a store kept */
    companion object {
        /**
         * Sets a record aside.
         *
         * @param id the dead letter's ID, which [DeadLetterRepository.newId] chooses
         * @param subscription the subscription that gave up on it
         * @param source the topic it's in
         * @param position where it is in [source]
         * @param key its key
         * @param eventType the type of event it holds, or null if it couldn't be read
         * @param reason why the last attempt failed
         * @param attempts how many times the subscription tried it
         * @param at when it gave up
         * @return the event that makes the dead letter, for the repository to save
         */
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

        /**
         * Turns a dead letter's first event into the dead letter.
         *
         * @param event the dead letter's first event
         * @return the dead letter, waiting
         */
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
         * Rebuilds a dead letter that a store kept, from the properties of the one it saved. Only
         * stores may call this (enforced by SourceRulesTest), since everything else changes it
         * through its events.
         *
         * @param id the dead letter's ID
         * @param version the sequence number of its latest event
         * @param subscription the subscription that gave up on the record
         * @param source the topic the record is in
         * @param position where it is in [source]
         * @param key the record's key
         * @param eventType the type of event the record holds, or null
         * @param reason why the latest attempt failed
         * @param attempts how many times the subscription tried it
         * @param failedReplays how many replays failed
         * @param deadLetteredAt when the subscription gave up on it
         * @param status whether it's waiting, or what a person decided
         * @return the dead letter
         * @throws IllegalArgumentException if what was kept isn't a valid dead letter, which only
         * corrupted state could cause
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

    /**
     * Records that the record was handled when it was replayed. It's checked before replaying, so a
     * closed one isn't replayed.
     *
     * @param at when it was handled
     * @return [DeadLetterReplayed], or [DeadLetterClosed] if it isn't waiting
     */
    fun replayed(at: Instant): Result<DeadLetterReplayed, DeadLetterError> =
        whileWaiting { DeadLetterReplayed(id, sequenceNumber = version + 1, createdAt = at) }

    /**
     * Records that replaying it failed too, so it's still waiting.
     *
     * @param reason why
     * @param at when it failed
     * @return [DeadLetterReplayFailed], or [DeadLetterClosed] if it isn't waiting
     */
    fun replayFailed(reason: String, at: Instant): Result<DeadLetterReplayFailed, DeadLetterError> =
        whileWaiting { DeadLetterReplayFailed(id, sequenceNumber = version + 1, createdAt = at, reason) }

    /**
     * Sets the record aside for good, without handling it.
     *
     * @param reason why a person decided not to handle it
     * @param at when they decided
     * @return [DeadLetterDismissed], or [DeadLetterClosed] if it isn't waiting
     */
    fun dismiss(reason: DismissalReason, at: Instant): Result<DeadLetterDismissed, DeadLetterError> =
        whileWaiting { DeadLetterDismissed(id, sequenceNumber = version + 1, createdAt = at, reason) }

    private fun <E : DeadLetterEvent> whileWaiting(event: () -> E): Result<E, DeadLetterError> =
        if (status == DeadLetterStatus.Waiting) Ok(event()) else Err(DeadLetterClosed(status))

    /**
     * Applies one of the dead letter's events, which is how it changes, both live and when its
     * events are replayed.
     *
     * @param event the event, which must be the dead letter's next
     * @return the dead letter after the event
     * @throws IllegalStateException if the event is another dead letter's, isn't the next, or the
     * dead letter is closed
     */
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
