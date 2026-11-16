package io.dfox.commerce.infrastructure.messaging.kafka

import io.dfox.commerce.domain.operations.deadletter.DeadLetter
import io.dfox.commerce.domain.operations.deadletter.DeadLetterCursor
import io.dfox.commerce.domain.operations.deadletter.DeadLetterEvent
import io.dfox.commerce.domain.operations.deadletter.DeadLetterStatus
import io.dfox.commerce.domain.operations.deadletter.DeadLettered
import io.dfox.commerce.infrastructure.avro.DeadLetterAvro
import io.dfox.commerce.infrastructure.avro.StoredDeadLetterAvro
import io.dfox.commerce.infrastructure.messaging.TopicSpecs

/**
 * Dead letters as commands. Those waiting are listed oldest first three ways: all together, by
 * subscription, and by subscription and key, which finds the one that has to be dealt with first.
 * A subscription's dead letters share a partition, so its task counts those waiting, and the
 * Subscriptions view needn't read them all.
 */
internal object DeadLetterSpec {
    private const val WAITING = "waiting"

    private fun waitingFrom(subscription: String) = "waiting-from/$subscription"

    // A subscription's name never holds a space, so the two parts can't run together
    private fun waitingWith(subscription: String, key: String) = "waiting-with/$subscription $key"

    private fun placeIn(list: String, cursor: DeadLetterCursor) = StateKeys.soonestFirst(list, cursor.deadLetteredAt, cursor.deadLetterId.toString())

    /** The list of those waiting from [subscription], or every one waiting if it's null */
    fun waitingIn(subscription: String?) = subscription?.let(::waitingFrom) ?: WAITING

    /** The place of a dead letter at [cursor] in [list] */
    fun placeOf(list: String, cursor: DeadLetterCursor) = StateKeys.indexOf(placeIn(list, cursor))

    fun firstWith(subscription: String, key: String) = StateKeys.firstOf(waitingWith(subscription, key))

    fun lastWith(subscription: String, key: String) = StateKeys.lastOf(waitingWith(subscription, key))

    val spec = AggregateSpec<DeadLetterEvent, DeadLetter>(
        name = TopicSpecs.deadLetters.name,
        events = DeadLetterAvro,
        state = StoredDeadLetterAvro,
        keyOf = { event -> event.deadLetterId.toString() },
        sequenceNumberOf = DeadLetterEvent::sequenceNumber,
        creates = { event -> event is DeadLettered },
        versionOf = DeadLetter::version,
        apply = { current, event ->
            if (event is DeadLettered) {
                DeadLetter.applyCreate(event)
            }
            else {
                checkNotNull(current) { "${event.deadLetterId} was changed before it was recorded" }.applyEvent(event)
            }
        },
        indexesOf = { deadLetter ->
            if (deadLetter.status == DeadLetterStatus.Waiting) {
                val cursor = DeadLetterCursor.of(deadLetter)
                listOf(WAITING, waitingFrom(deadLetter.subscription), waitingWith(deadLetter.subscription, deadLetter.key))
                    .map { list -> placeIn(list, cursor) }
            }
            else {
                emptyList()
            }
        },
        countsOf = { deadLetter -> if (deadLetter.status == DeadLetterStatus.Waiting) listOf(deadLetter.subscription) else emptyList() }
    )
}
