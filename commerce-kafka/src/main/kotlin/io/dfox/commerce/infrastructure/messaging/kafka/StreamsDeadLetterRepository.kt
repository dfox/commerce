package io.dfox.commerce.infrastructure.messaging.kafka

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import io.dfox.commerce.domain.Page
import io.dfox.commerce.domain.operations.deadletter.DeadLetter
import io.dfox.commerce.domain.operations.deadletter.DeadLetterAlreadyExists
import io.dfox.commerce.domain.operations.deadletter.DeadLetterCursor
import io.dfox.commerce.domain.operations.deadletter.DeadLetterEvent
import io.dfox.commerce.domain.operations.deadletter.DeadLetterId
import io.dfox.commerce.domain.operations.deadletter.DeadLetterNotFound
import io.dfox.commerce.domain.operations.deadletter.DeadLetterRepository
import io.dfox.commerce.domain.operations.deadletter.DeadLetterRepositoryError
import io.dfox.commerce.domain.operations.deadletter.DeadLetterVersionConflict

/**
 * Dead letters saved through Kafka Streams. A subscription's dead letters share a partition, so
 * the one task that saves them also counts those waiting. Reads come from this node's copy.
 *
 * @param aggregates the aggregates' topology, which runs the saves and holds this node's copy
 */
class StreamsDeadLetterRepository(private val aggregates: StreamsAggregates) : DeadLetterRepository {

    private val spec = DeadLetterSpec.spec

    /** Makes an ID in [subscription]'s partition, so one task saves and counts its dead letters */
    override fun newId(subscription: String): DeadLetterId = aggregates.idWith(subscription, DeadLetterId::random)

    /** Reads the dead letter from this node's copy */
    override suspend fun findDeadLetter(id: DeadLetterId): DeadLetter? = aggregates.find(spec, id.toString())

    /** Reads a page of the list of those waiting from this node's copy */
    override suspend fun findWaiting(subscription: String?, after: DeadLetterCursor?, size: Int): Page<DeadLetter, DeadLetterCursor> {
        val list = DeadLetterSpec.waitingIn(subscription)
        // Just past the cursor's place, since a range includes both ends
        val from = after?.let { cursor -> DeadLetterSpec.placeOf(list, cursor) + "\u0000" } ?: StateKeys.firstOf(list)
        return Page.of(aggregates.findBetween(spec, from, StateKeys.lastOf(list), size + 1).asSequence(), size, DeadLetterCursor::of)
    }

    /** Reads the first in the list of those waiting with [key] from this node's copy */
    override suspend fun findOldestWaiting(subscription: String, key: String): DeadLetter? =
        aggregates.findBetween(spec, DeadLetterSpec.firstWith(subscription, key), DeadLetterSpec.lastWith(subscription, key), 1).firstOrNull()

    /** Reads the counts that each subscription's task keeps, without reading the dead letters */
    override suspend fun countWaiting(): Map<String, Int> = aggregates.findCounts(spec)

    /** Proposes the event as a command, which the task that owns the dead letter's partition checks and saves */
    override suspend fun save(event: DeadLetterEvent): Result<Unit, DeadLetterRepositoryError> =
        when (val reply = aggregates.propose(spec, event)) {
            CommandReply.Accepted -> Ok(Unit)
            // A removed one's ID was used, just as one that exists
            CommandReply.AlreadyExists, CommandReply.Removed -> Err(DeadLetterAlreadyExists(event.deadLetterId))
            CommandReply.NotFound -> Err(DeadLetterNotFound(event.deadLetterId))
            is CommandReply.Conflict -> Err(DeadLetterVersionConflict(event.deadLetterId, reply.current, event.sequenceNumber))
            is CommandReply.Duplicate -> throw IllegalStateException("A dead letter claims no unique keys, but ${reply.key} was taken")
            is CommandReply.Refused -> throw IllegalStateException("A dead letter refused its own event: ${reply.reason}")
            is CommandReply.Rejected, is CommandReply.Handled, is CommandReply.Answered -> throw IllegalStateException("A dead letter is saved as events it proposes, but got $reply")
        }
}
