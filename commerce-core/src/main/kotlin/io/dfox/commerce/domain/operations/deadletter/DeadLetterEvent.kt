package io.dfox.commerce.domain.operations.deadletter

import io.dfox.commerce.domain.DomainEvent
import kotlin.time.Instant

/** What happened to a record that a subscription couldn't handle */
sealed interface DeadLetterEvent : DomainEvent {
    /** The dead letter it happened to */
    val deadLetterId: DeadLetterId

    /** Where it comes in the dead letter's events, starting at 0 when it's set aside */
    val sequenceNumber: Int

    /** When it happened */
    val createdAt: Instant
}

/**
 * A subscription gave up on a record and moved past it.
 *
 * @property subscription the subscription
 * @property source the topic the record is in
 * @property position where it is in [source]
 * @property key the record's key
 * @property eventType the type of event it holds, or null if it couldn't be read
 * @property reason why the last attempt failed
 * @property attempts how many times the subscription tried it
 */
@ConsistentCopyVisibility
data class DeadLettered private constructor(
    override val deadLetterId: DeadLetterId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    val subscription: String,
    val source: String,
    val position: String,
    val key: String,
    val eventType: String?,
    val reason: String,
    val attempts: Int
) : DeadLetterEvent {
    /**
     * Makes the event, which is always a dead letter's first.
     *
     * @param deadLetterId the new dead letter's ID
     * @param createdAt when the subscription gave up
     * @param subscription the subscription
     * @param source the topic the record is in
     * @param position where it is in [source]
     * @param key the record's key
     * @param eventType the type of event it holds, or null
     * @param reason why the last attempt failed
     * @param attempts how many times the subscription tried it
     */
    constructor(
        deadLetterId: DeadLetterId,
        createdAt: Instant,
        subscription: String,
        source: String,
        position: String,
        key: String,
        eventType: String?,
        reason: String,
        attempts: Int
    ) : this(
        deadLetterId,
        sequenceNumber = 0,
        createdAt,
        subscription,
        source,
        position,
        key,
        eventType,
        reason,
        attempts
    )
}

/** The record was handled when a person replayed it */
data class DeadLetterReplayed(
    override val deadLetterId: DeadLetterId,
    override val sequenceNumber: Int,
    override val createdAt: Instant
) : DeadLetterEvent

/**
 * A replay failed too, so the dead letter is still waiting.
 *
 * @property reason why
 */
data class DeadLetterReplayFailed(
    override val deadLetterId: DeadLetterId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    val reason: String
) : DeadLetterEvent

/**
 * A person decided that the record shouldn't be handled.
 *
 * @property reason why
 */
data class DeadLetterDismissed(
    override val deadLetterId: DeadLetterId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    val reason: DismissalReason
) : DeadLetterEvent
