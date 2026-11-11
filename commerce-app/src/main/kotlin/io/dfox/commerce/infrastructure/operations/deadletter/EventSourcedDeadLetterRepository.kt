package io.dfox.commerce.infrastructure.operations.deadletter

import io.dfox.commerce.infrastructure.avro.DeadLetterAvro
import io.dfox.commerce.infrastructure.cluster.NodeAnswer
import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import io.dfox.commerce.domain.Page
import io.dfox.commerce.domain.operations.deadletter.*
import io.dfox.commerce.infrastructure.messaging.AggregateLog
import io.dfox.commerce.infrastructure.messaging.EventSourcedRepository
import io.dfox.commerce.infrastructure.messaging.InMemoryEventLog
import io.dfox.commerce.infrastructure.messaging.InMemoryLogTransactions
import io.dfox.commerce.infrastructure.messaging.IndexMembers
import io.dfox.commerce.infrastructure.messaging.StoreBatch
import io.dfox.commerce.infrastructure.messaging.TopicSpecs
import io.dfox.commerce.infrastructure.store.InMemoryStore
import io.dfox.commerce.infrastructure.store.Store
import io.dfox.commerce.infrastructure.store.ValueSpec

/**
 * Dead letters saved as their events in the dead-letters topic, with each one's current state
 * kept in the store, and locked optimistically. Those waiting are indexed oldest first three ways:
 * all together, by subscription, and by subscription and key, which finds the one that has to be
 * dealt with first. Each subscription's count of those waiting is kept beside them, so the
 * Subscriptions view needn't read them all.
 */
class EventSourcedDeadLetterRepository(
    deadLetters: AggregateLog<DeadLetterEvent> =
        AggregateLog(InMemoryEventLog(TopicSpecs.deadLetters), InMemoryLogTransactions),
    store: Store = InMemoryStore()
) : EventSourcedRepository<DeadLetterId, DeadLetterEvent>(deadLetters, store, DeadLetterEvent::deadLetterId), DeadLetterRepository {

    override fun newId(subscription: String): DeadLetterId = idWith(subscription, DeadLetterId::random)

    override suspend fun findDeadLetter(id: DeadLetterId): DeadLetter? =
        read(id) { store.find(DEAD_LETTERS, id.toString()) }

    override suspend fun findWaiting(subscription: String?, after: DeadLetterCursor?, size: Int): Page<DeadLetter, DeadLetterCursor> =
        read {
            val index = subscription?.let(::waitingFrom) ?: WAITING
            val members = store.findMembers(index, after?.let(::memberOf), size + 1)
            val keys = members.map { IndexMembers.idOf(it).toString() }
            val found = store.findAll(DEAD_LETTERS, keys)
            Page.of(keys.asSequence().mapNotNull { found[it] }, size, DeadLetterCursor::of)
        }

    override suspend fun findOldestWaiting(subscription: String, key: String): DeadLetter? =
        read {
            store.findMembers(waitingWith(subscription, key), after = null, limit = 1)
                .firstOrNull()
                ?.let { member -> store.find(DEAD_LETTERS, IndexMembers.idOf(member).toString()) }
        }

    override suspend fun countWaiting(): Map<String, Int> =
        read {
            val subscriptions = mutableListOf<String>()
            do {
                val page = store.findMembers(SUBSCRIPTIONS, subscriptions.lastOrNull(), SUBSCRIPTIONS_PAGE)
                subscriptions.addAll(page)
            } while (page.size == SUBSCRIPTIONS_PAGE)
            store.findAll(WAITING_COUNTS, subscriptions).filterValues { it > 0 }
        }

    override suspend fun save(event: DeadLetterEvent): Result<Unit, DeadLetterRepositoryError> =
        saveAtOwner(event, DeadLetterAvro, DeadLetterRepositoryError::class) { saveHere(event) }

    override val requests: Map<String, suspend (ByteArray) -> NodeAnswer>
        get() = super.requests + saveRequest(DeadLetterAvro) { event -> saveHere(event) }

    /** Saves [event] on this node, which owns its stream */
    private suspend fun saveHere(event: DeadLetterEvent): Result<Unit, DeadLetterRepositoryError> =
        withLock(event.deadLetterId) {
            val deadLetter = store.find(DEAD_LETTERS, event.deadLetterId.toString())
            if (event is DeadLettered) {
                if (deadLetter != null) {
                    Err(DeadLetterAlreadyExists(event.deadLetterId))
                }
                else {
                    record(event)
                    Ok(Unit)
                }
            }
            else if (deadLetter == null) {
                Err(DeadLetterNotFound(event.deadLetterId))
            }
            else if (deadLetter.version != event.sequenceNumber - 1) {
                Err(DeadLetterVersionConflict(event.deadLetterId, deadLetter.version, event.sequenceNumber))
            }
            else {
                record(event)
                Ok(Unit)
            }
        }

    override suspend fun apply(event: DeadLetterEvent, batch: StoreBatch) {
        val key = event.deadLetterId.toString()
        val (before, after) = if (event is DeadLettered) {
            batch.index(SUBSCRIPTIONS, event.subscription)
            null to DeadLetter.applyCreate(event)
        }
        else {
            val deadLetter = batch.find(DEAD_LETTERS, key)
                ?: throw IllegalStateException("${event.deadLetterId} was changed before it was recorded")
            deadLetter to deadLetter.applyEvent(event)
        }
        batch.put(DEAD_LETTERS, key, after)

        val member = memberOf(DeadLetterCursor.of(after))
        val waiting = after.status == DeadLetterStatus.Waiting
        batch.index(WAITING, member, waiting)
        batch.index(waitingFrom(after.subscription), member, waiting)
        batch.index(waitingWith(after.subscription, after.key), member, waiting)

        val wasWaiting = before?.status == DeadLetterStatus.Waiting
        if (waiting != wasWaiting) {
            val count = batch.find(WAITING_COUNTS, after.subscription) ?: 0
            batch.put(WAITING_COUNTS, after.subscription, if (waiting) count + 1 else count - 1)
        }
    }

    companion object {
        val DEAD_LETTERS = ValueSpec<DeadLetter>("dead-letters")

        /** How many are waiting, by the subscription they're from */
        val WAITING_COUNTS = ValueSpec<Int>("dead-letters-waiting-by-subscription")

        const val WAITING = "dead-letters-waiting"

        /** Every subscription that has had a dead letter, by name */
        const val SUBSCRIPTIONS = "dead-letter-subscriptions"

        private const val SUBSCRIPTIONS_PAGE = 100

        private fun waitingFrom(subscription: String) = "dead-letters-waiting-from:$subscription"

        // A subscription's name never holds a space, so the two parts can't run together
        private fun waitingWith(subscription: String, key: String) = "dead-letters-waiting-with-key:$subscription $key"

        private fun memberOf(cursor: DeadLetterCursor) =
            IndexMembers.soonestFirst(cursor.deadLetteredAt, cursor.deadLetterId.value)
    }
}
