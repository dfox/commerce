package io.dfox.commerce.api

import io.dfox.commerce.domain.operations.deadletter.DeadLetterStatus
import kotlin.time.Instant
import kotlin.uuid.Uuid
import io.dfox.commerce.domain.operations.deadletter.DeadLetter as DomainDeadLetter

/**
 * A record that [subscription] gave up on, at [position] in [source]. [eventType] is null if the
 * record couldn't be read, and [reason] is why the latest attempt or replay failed. [status] is
 * one of WAITING, REPLAYED or DISMISSED, and [closedAt] is when it stopped waiting.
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

private fun DeadLetterStatus.toApi(): String =
    when (this) {
        DeadLetterStatus.Waiting -> "WAITING"
        is DeadLetterStatus.Replayed -> "REPLAYED"
        is DeadLetterStatus.Dismissed -> "DISMISSED"
    }
