package io.dfox.commerce.infrastructure.sales.checkout

import io.dfox.commerce.infrastructure.avro.CheckoutAvro
import io.dfox.commerce.infrastructure.cluster.NodeAnswer
import io.dfox.commerce.domain.sales.published.CheckoutId
import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import io.dfox.commerce.domain.sales.cart.CartId
import io.dfox.commerce.domain.sales.checkout.*
import io.dfox.commerce.domain.sales.published.SalesIntegrationEvent
import io.dfox.commerce.infrastructure.messaging.AggregateLog
import io.dfox.commerce.infrastructure.messaging.EventLog
import io.dfox.commerce.infrastructure.messaging.IndexMembers
import io.dfox.commerce.infrastructure.messaging.InMemoryEventLog
import io.dfox.commerce.infrastructure.messaging.InMemoryLogTransactions
import io.dfox.commerce.infrastructure.messaging.Publication
import io.dfox.commerce.infrastructure.messaging.StoreBatch
import io.dfox.commerce.infrastructure.messaging.EventSourcedRepository
import io.dfox.commerce.infrastructure.messaging.TopicSpecs
import io.dfox.commerce.infrastructure.store.InMemoryStore
import io.dfox.commerce.infrastructure.store.Store
import io.dfox.commerce.infrastructure.store.ValueSpec
import io.dfox.commerce.domain.Page
import kotlin.time.Instant

/**
 * Checkouts saved as their events in the checkouts topic, with each one's current state kept in
 * the store. Checkouts are locked optimistically, as carts and orders are: a change is saved only
 * if the checkout is still at the version it was decided from, and that check is what lets only
 * one request begin paying. What other contexts should hear of a change goes to [sales] in the
 * same transaction.
 *
 * Active checkouts are indexed by when they expire, so a sweep reads only those that are due, and
 * those being paid for are indexed too, so a stopped payment is found without reading every
 * checkout. Each cart names its open checkout, if it has one.
 */
class EventSourcedCheckoutRepository(
    checkouts: AggregateLog<CheckoutEvent> = AggregateLog(InMemoryEventLog(TopicSpecs.checkouts), InMemoryLogTransactions),
    private val sales: EventLog<SalesIntegrationEvent> = InMemoryEventLog(TopicSpecs.sales),
    store: Store = InMemoryStore()
) : EventSourcedRepository<CheckoutId, CheckoutEvent>(checkouts, store, CheckoutEvent::checkoutId), CheckoutRepository {

    override fun newId(cartId: CartId): CheckoutId = idWith(cartId.toString(), CheckoutId::random)

    override suspend fun findById(id: CheckoutId): Checkout? = read(id) { store.find(CHECKOUTS, id.toString()) }

    override suspend fun findOpen(cartId: CartId): Checkout? =
        read { store.find(OPEN_BY_CART, cartId.toString())?.let { id -> store.find(CHECKOUTS, id) } }

    override suspend fun findDue(at: Instant, after: CheckoutCursor?, size: Int): Page<Checkout, CheckoutCursor> =
        read {
            val members = store.findMembers(ACTIVE_BY_EXPIRY, after?.let { memberOf(it) }, size + 1)
            val keys = members.map { IndexMembers.idOf(it).toString() }
            val found = store.findAll(CHECKOUTS, keys)
            val due = keys.asSequence().mapNotNull { found[it] }.takeWhile { it.isExpiredAt(at) }
            Page.of(due, size, CheckoutCursor::of)
        }

    // Only a few are ever being paid for at once, so one read finds them all
    override suspend fun findCompleting(since: Instant): List<Checkout> =
        read {
            val keys = store.findMembers(COMPLETING, after = null, limit = Int.MAX_VALUE)
            store.findAll(CHECKOUTS, keys).values.filter { it.isCompletingSince(since) }
        }

    override suspend fun save(event: CheckoutEvent): Result<Unit, CheckoutRepositoryError> =
        saveAtOwner(event, CheckoutAvro, CheckoutRepositoryError::class) { saveHere(event) }

    override val requests: Map<String, suspend (ByteArray) -> NodeAnswer>
        get() = super.requests + saveRequest(CheckoutAvro) { event -> saveHere(event) }

    /** Saves [event] on this node, which owns its stream */
    private suspend fun saveHere(event: CheckoutEvent): Result<Unit, CheckoutRepositoryError> =
        withLock(event.checkoutId) {
            val checkout = store.find(CHECKOUTS, event.checkoutId.toString())
            if (event is CheckoutStarted) {
                if (checkout != null) {
                    Err(CheckoutAlreadyExists(event.checkoutId))
                }
                else {
                    record(event)
                    Ok(Unit)
                }
            }
            else if (checkout == null) {
                Err(CheckoutNotFound(event.checkoutId))
            }
            else if (checkout.version != event.sequenceNumber - 1) {
                Err(CheckoutVersionConflict(event.checkoutId, expected = event.sequenceNumber - 1, actual = checkout.version))
            }
            else {
                // Applied ahead of saving only to learn what sales should hear, so nothing is kept from it
                val told = checkout.applyEvent(event).integrationEventFor(event)
                record(event, alsoPublish = listOfNotNull(told?.let { Publication(sales, it) }))
                Ok(Unit)
            }
        }

    override suspend fun apply(event: CheckoutEvent, batch: StoreBatch) {
        val key = event.checkoutId.toString()
        val applied = if (event is CheckoutStarted) {
            Checkout.applyStarted(event)
        }
        else {
            val checkout = batch.find(CHECKOUTS, key)
                ?: throw IllegalStateException("${event.checkoutId} was changed before it was started")
            checkout.applyEvent(event)
        }
        batch.put(CHECKOUTS, key, applied)
        batch.index(COMPLETING, key, present = applied.status == CheckoutStatus.Completing)
        // Only active checkouts can expire, which one can be again after an abandoned payment
        batch.index(ACTIVE_BY_EXPIRY, memberOf(CheckoutCursor.of(applied)), present = applied.status == CheckoutStatus.Active)
        val cartKey = applied.cartId.toString()
        if (applied.status == CheckoutStatus.Active || applied.status == CheckoutStatus.Completing) {
            batch.put(OPEN_BY_CART, cartKey, key)
        }
        else if (batch.find(OPEN_BY_CART, cartKey) == key) {
            batch.delete(OPEN_BY_CART, cartKey)
        }
    }

    companion object {
        val CHECKOUTS = ValueSpec<Checkout>("checkouts")
        val OPEN_BY_CART = ValueSpec<String>("open-checkout-ids-by-cart")
        const val ACTIVE_BY_EXPIRY = "checkouts-active-by-expiry"
        const val COMPLETING = "checkouts-completing"

        private fun memberOf(cursor: CheckoutCursor) = IndexMembers.soonestFirst(cursor.expiresAt, cursor.checkoutId.value)
    }
}
