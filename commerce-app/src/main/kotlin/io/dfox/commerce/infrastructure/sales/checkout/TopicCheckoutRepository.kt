package io.dfox.commerce.infrastructure.sales.checkout

import io.dfox.commerce.domain.sales.published.CheckoutId
import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import io.dfox.commerce.domain.sales.cart.CartId
import io.dfox.commerce.domain.sales.checkout.*
import io.dfox.commerce.domain.sales.published.SalesIntegrationEvent
import io.dfox.commerce.infrastructure.messaging.AggregateLog
import io.dfox.commerce.infrastructure.messaging.EventLog
import io.dfox.commerce.infrastructure.messaging.InMemoryEventLog
import io.dfox.commerce.infrastructure.messaging.InMemoryLogTransactions
import io.dfox.commerce.infrastructure.messaging.Publication
import io.dfox.commerce.infrastructure.messaging.TopicRepository
import io.dfox.commerce.infrastructure.messaging.TopicSpecs
import io.dfox.commerce.domain.Page
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentSkipListMap
import kotlin.time.Instant

/**
 * Checkouts saved as their events in the checkouts topic, with each one's current state held in
 * memory. Checkouts are locked optimistically, as carts and orders are: a change is saved only if
 * the checkout is still at the version it was decided from, and that check is what lets only one
 * request begin paying. What other contexts should hear of a change goes to [sales] in the same
 * transaction. Active checkouts are also indexed by when they expire, so a sweep reads only those
 * that are due rather than every checkout.
 */
class TopicCheckoutRepository(
    checkouts: AggregateLog<CheckoutEvent> = AggregateLog(InMemoryEventLog(TopicSpecs.checkouts), InMemoryLogTransactions),
    private val sales: EventLog<SalesIntegrationEvent> = InMemoryEventLog(TopicSpecs.sales)
) : TopicRepository<CheckoutId, CheckoutEvent>(checkouts, CheckoutEvent::checkoutId), CheckoutRepository {

    private val checkoutsById = ConcurrentHashMap<CheckoutId, Checkout>()

    // Only active checkouts can expire, so a checkout is in the index only while it's active,
    // which it can be again after an abandoned payment
    private val activeByExpiry = ConcurrentSkipListMap<CheckoutCursor, CheckoutId>()

    // Those being paid for, which are only ever a few, for finding one whose request stopped
    private val completing: MutableSet<CheckoutId> = ConcurrentHashMap.newKeySet()

    override suspend fun findById(id: CheckoutId): Checkout? = read(id) { checkoutsById[id] }

    override suspend fun findOpen(cartId: CartId): Checkout? =
        read {
            checkoutsById.values.find { checkout ->
                checkout.cartId == cartId &&
                    (checkout.status == CheckoutStatus.Active || checkout.status == CheckoutStatus.Completing)
            }
        }

    override suspend fun findDue(at: Instant, after: CheckoutCursor?, size: Int): Page<Checkout, CheckoutCursor> =
        read {
            val active = if (after == null) activeByExpiry.entries else activeByExpiry.tailMap(after, false).entries
            val due = active.asSequence()
                .takeWhile { (place, _) -> place.expiresAt <= at }
                .mapNotNull { (_, id) -> checkoutsById[id]?.takeIf { it.isExpiredAt(at) } }
            Page.of(due, size, CheckoutCursor::of)
        }

    override suspend fun findCompleting(since: Instant): List<Checkout> =
        read { completing.mapNotNull { id -> checkoutsById[id]?.takeIf { it.isCompletingSince(since) } } }

    override suspend fun save(event: CheckoutEvent): Result<Unit, CheckoutRepositoryError> =
        withLock(event.checkoutId) {
            val checkout = checkoutsById[event.checkoutId]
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

    override fun apply(event: CheckoutEvent) {
        val applied = if (event is CheckoutStarted) {
            Checkout.applyStarted(event)
        }
        else {
            val checkout = checkoutsById[event.checkoutId]
                ?: throw IllegalStateException("${event.checkoutId} was changed before it was started")
            checkout.applyEvent(event)
        }
        checkoutsById[applied.id] = applied
        if (applied.status == CheckoutStatus.Completing) {
            val _ = completing.add(applied.id)
        }
        else {
            val _ = completing.remove(applied.id)
        }
        if (applied.status == CheckoutStatus.Active) {
            val _ = activeByExpiry.put(CheckoutCursor.of(applied), applied.id)
        }
        else {
            val _ = activeByExpiry.remove(CheckoutCursor.of(applied))
        }
    }

    override fun forget(key: CheckoutId) {
        val _ = completing.remove(key)
        checkoutsById.remove(key)?.let { checkout -> val _ = activeByExpiry.remove(CheckoutCursor.of(checkout)) }
    }
}
