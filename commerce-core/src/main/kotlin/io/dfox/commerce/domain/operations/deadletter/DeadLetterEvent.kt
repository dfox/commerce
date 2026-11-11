package io.dfox.commerce.domain.operations.deadletter

import io.dfox.commerce.domain.DomainEvent
import kotlin.time.Instant

/** What happened to a record that a subscription couldn't handle */
sealed interface DeadLetterEvent : DomainEvent {
    val deadLetterId: DeadLetterId
    val sequenceNumber: Int
    val createdAt: Instant
}

/**
 * A subscription gave up on a record after [attempts] tries, for [reason], and moved past it. A
 * dead letter's first event, whose sequence number is always 0. [eventType] is null if the record
 * couldn't be read.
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

/** A replay failed too, for [reason], so the dead letter is still waiting */
data class DeadLetterReplayFailed(
    override val deadLetterId: DeadLetterId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    val reason: String
) : DeadLetterEvent

/** A person decided, for [reason], that the record shouldn't be handled */
data class DeadLetterDismissed(
    override val deadLetterId: DeadLetterId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    val reason: DismissalReason
) : DeadLetterEvent
