package io.dfox.commerce.infrastructure.sales.checkout

import io.dfox.commerce.infrastructure.avro.CheckoutAvro
import io.dfox.commerce.domain.sales.published.CheckoutId
import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import io.dfox.commerce.domain.sales.cart.CartId
import io.dfox.commerce.domain.sales.checkout.*
import io.dfox.commerce.infrastructure.messaging.AggregateLog
import io.dfox.commerce.infrastructure.messaging.IndexMembers
import io.dfox.commerce.infrastructure.messaging.StoreBatch
import io.dfox.commerce.infrastructure.messaging.EventSourcedAggregateRepository
import io.dfox.commerce.infrastructure.messaging.TopicSpecs
import io.dfox.commerce.infrastructure.store.Store
import io.dfox.commerce.infrastructure.store.ValueSpec
import io.dfox.commerce.domain.Page
import kotlin.time.Instant

/**
 * Checkouts saved as their events in the checkouts topic, with each one's current state and its
 * events kept in the store, each event under its own key, for the admin's log of it. Checkouts
 * are locked optimistically, as carts and orders are: a change is saved only if the checkout is
 * still at the version its command was handled on, and that check is what lets only one request
 * begin paying. What other contexts should hear of a change is published afterwards,
 * from the checkouts topic, by an `IntegrationEventTranslator`.
 *
 * Active checkouts are indexed by when they expire, so a sweep reads only those that are due, and
 * those being paid for are indexed too, so a stopped payment is found without reading every
 * checkout. Each cart names its open checkout, if it has one.
 */
class EventSourcedCheckoutRepository(
    checkouts: AggregateLog<CheckoutEvent>,
    store: Store
) : EventSourcedAggregateRepository<CheckoutId, CheckoutEvent, CheckoutRepositoryError>(
    aggregates = checkouts,
    store,
    keyOf = CheckoutEvent::checkoutId,
    mapping = CheckoutAvro,
    family = CheckoutRepositoryError::class
), CheckoutRepository {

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

    override suspend fun findEvents(checkoutId: CheckoutId, fromSequenceNumber: Int, toSequenceNumber: Int): List<CheckoutEvent> =
        read(checkoutId) {
            val current = store.find(CHECKOUTS, checkoutId.toString())
            if (current == null) {
                emptyList()
            }
            else {
                findEvents(checkoutId, fromSequenceNumber.coerceAtLeast(0)..minOf(toSequenceNumber, current.version))
            }
        }

    // A checkout's sequence numbers start at 0, so version n is its first n + 1 events
    override suspend fun findVersion(id: CheckoutId, version: Int): Checkout? =
        read(id) {
            val current = store.find(CHECKOUTS, id.toString())
            if (current == null || version !in 0..current.version) null else Checkout.replay(findEvents(id, 0..version))
        }

    override suspend fun save(event: CheckoutEvent): Result<Unit, CheckoutRepositoryError> =
        saving(event) {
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
                Err(CheckoutVersionConflict(event.checkoutId, checkout.version, event.sequenceNumber))
            }
            else {
                record(event)
                Ok(Unit)
            }
        }

    override suspend fun readAhead(events: List<CheckoutEvent>, batch: StoreBatch) {
        val changed = events.filterNot { it is CheckoutStarted }.map { it.checkoutId.toString() }
        batch.readAhead(CHECKOUTS, changed)
        // A checkout that ends checks whether it's still its cart's open one, to take itself off
        batch.readAhead(OPEN_BY_CART, changed.mapNotNull { key -> batch.find(CHECKOUTS, key)?.cartId?.toString() })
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
        batch.put(EVENTS, eventKey(event.checkoutId, event.sequenceNumber), event)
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

    private suspend fun findEvents(id: CheckoutId, sequenceNumbers: IntRange): List<CheckoutEvent> {
        val keys = sequenceNumbers.map { eventKey(id, it) }
        val found = store.findAll(EVENTS, keys)
        return keys.map { key -> found[key] ?: throw IllegalStateException("No event $key, though its checkout is past it") }
    }

    companion object {
        val CHECKOUTS = ValueSpec<Checkout>("checkouts")
        val EVENTS = ValueSpec<CheckoutEvent>("checkout-events")
        val OPEN_BY_CART = ValueSpec<String>("open-checkout-ids-by-cart")
        const val ACTIVE_BY_EXPIRY = "checkouts-active-by-expiry"
        const val COMPLETING = "checkouts-completing"

        private fun memberOf(cursor: CheckoutCursor) = IndexMembers.soonestFirst(cursor.expiresAt, cursor.checkoutId.value)

        private fun eventKey(id: CheckoutId, sequenceNumber: Int) = "$id/$sequenceNumber"
    }
}
