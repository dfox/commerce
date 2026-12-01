package io.dfox.commerce.api

import io.dfox.commerce.domain.operations.deadletter.DeadLetterStatus
import kotlin.time.Instant
import kotlin.uuid.Uuid
import io.dfox.commerce.domain.operations.deadletter.DeadLetter as DomainDeadLetter

/**
 * A record that a subscription gave up on, for a person to replay or dismiss.
 *
 * @property id the dead letter's ID
 * @property subscription the subscription that gave up on the record
 * @property source the topic the record is in
 * @property position where it is in [source]
 * @property key the record's key, since records with the same key must be handled in order
 * @property eventType the type of event the record holds, or null if it couldn't be read
 * @property reason why the latest attempt or replay failed
 * @property attempts how many times the subscription tried it
 * @property failedReplays how many replays failed too
 * @property deadLetteredAt when the subscription gave up on it
 * @property status WAITING, REPLAYED or DISMISSED
 * @property closedAt when it stopped waiting, or null if it's still waiting
 * @property dismissalReason why a person dismissed it, or null if no one has
 */
data class DeadLetter(
    val id: Uuid,
    val subscription: String,
    val source: String,
    val position: String,
    val key: String,
    val eventType: String?,
    val reason: String,
    val attempts: Int,
    val failedReplays: Int,
    val deadLetteredAt: Instant,
    val status: String,
    val closedAt: Instant?,
    val dismissalReason: String?
)

/**
 * Maps a dead letter for the admin.
 *
 * @return its [DeadLetter]
 */
fun DomainDeadLetter.toApi(): DeadLetter =
    DeadLetter(
        id = id.value,
        subscription,
        source,
        position,
        key,
        eventType,
        reason,
        attempts,
        failedReplays,
        deadLetteredAt,
        status = status.toApi(),
        closedAt = when (val status = status) {
            DeadLetterStatus.Waiting -> null
            is DeadLetterStatus.Replayed -> status.at
            is DeadLetterStatus.Dismissed -> status.at
        },
        dismissalReason = (status as? DeadLetterStatus.Dismissed)?.reason?.value
    )

/** The stable code for the status */
private fun DeadLetterStatus.toApi(): String =
    when (this) {
        DeadLetterStatus.Waiting -> "WAITING"
        is DeadLetterStatus.Replayed -> "REPLAYED"
        is DeadLetterStatus.Dismissed -> "DISMISSED"
    }
