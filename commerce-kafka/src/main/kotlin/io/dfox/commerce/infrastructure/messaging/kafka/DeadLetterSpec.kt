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

    /** The list of dead letters waiting from [subscription] */
    private fun waitingFrom(subscription: String) = "waiting-from/$subscription"

    /**
     * The list of dead letters waiting from [subscription] with [key]. A subscription's name never
     * holds a space, so the two parts can't run together.
     */
    private fun waitingWith(subscription: String, key: String) = "waiting-with/$subscription $key"

    /** The place in [list] of a dead letter at [cursor] */
    private fun placeIn(list: String, cursor: DeadLetterCursor) = StateKeys.soonestFirst(list, cursor.deadLetteredAt, cursor.deadLetterId.toString())

    /**
     * Names a list of dead letters waiting.
     *
     * @param subscription the subscription they're from, or null for every one waiting
     * @return the list
     */
    fun waitingIn(subscription: String?): String = subscription?.let(::waitingFrom) ?: WAITING

    /**
     * Finds a dead letter's place in a list.
     *
     * @param list the list, as [waitingIn] names it
     * @param cursor where the dead letter is in the list
     * @return its place
     */
    fun placeOf(list: String, cursor: DeadLetterCursor): String = StateKeys.indexOf(placeIn(list, cursor))

    /**
     * Finds the start of the dead letters waiting from a subscription with a key.
     *
     * @param subscription the subscription
     * @param key the key their records were published under
     * @return a key below every one of them
     */
    fun firstWith(subscription: String, key: String): String = StateKeys.firstOf(waitingWith(subscription, key))

    /**
     * Finds the end of the dead letters waiting from a subscription with a key.
     *
     * @param subscription the subscription
     * @param key the key their records were published under
     * @return a key above every one of them
     */
    fun lastWith(subscription: String, key: String): String = StateKeys.lastOf(waitingWith(subscription, key))

    /** How dead letters are saved */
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
