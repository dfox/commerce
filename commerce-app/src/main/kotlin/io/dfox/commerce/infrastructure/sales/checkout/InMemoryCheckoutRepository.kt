package io.dfox.commerce.infrastructure.sales.checkout

import io.dfox.commerce.domain.sales.published.CheckoutId
import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import io.dfox.commerce.domain.sales.cart.CartId
import io.dfox.commerce.domain.sales.checkout.*
import io.dfox.commerce.domain.sales.published.SalesIntegrationEvent
import io.dfox.commerce.infrastructure.messaging.InMemoryOutbox
import io.dfox.commerce.infrastructure.messaging.Outbox
import io.dfox.commerce.domain.Page
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentSkipListMap
import kotlin.time.Instant

/**
 * Checkouts are locked optimistically, as carts and orders are: a change is saved only if the
 * checkout is still at the version it was decided from, which is checked inside
 * [ConcurrentHashMap.compute]. That version check is what lets only one request begin paying.
 * Each saved event goes to [eventOutbox], and what other contexts should hear of it to sales'
 * [outbox], in the same step. Active checkouts are also indexed by when they expire, so a sweep
 * reads only those that are due rather than every checkout.
 */
class InMemoryCheckoutRepository(
    private val outbox: Outbox<SalesIntegrationEvent> = InMemoryOutbox("sales"),
    private val eventOutbox: Outbox<CheckoutEvent> = InMemoryOutbox("checkouts")
) : CheckoutRepository {

    private val checkoutsById = ConcurrentHashMap<CheckoutId, Checkout>()

    // Only active checkouts can expire, so a checkout is in the index only while it's active,
    // which it can be again after an abandoned payment. It's indexed just before it's stored, so
    // a sweep skips one that isn't stored yet.
    private val activeByExpiry = ConcurrentSkipListMap<CheckoutCursor, CheckoutId>()

    override suspend fun findById(id: CheckoutId): Checkout? = checkoutsById[id]

    override suspend fun findOpen(cartId: CartId): Checkout? =
        checkoutsById.values.find { checkout ->
            checkout.cartId == cartId &&
                (checkout.status == CheckoutStatus.Active || checkout.status == CheckoutStatus.Completing)
        }

    override suspend fun findDue(at: Instant, after: CheckoutCursor?, size: Int): Page<Checkout, CheckoutCursor> {
        val active = if (after == null) activeByExpiry.entries else activeByExpiry.tailMap(after, false).entries
        val due = active.asSequence()
            .takeWhile { (place, _) -> place.expiresAt <= at }
            .mapNotNull { (_, id) -> checkoutsById[id]?.takeIf { it.isExpiredAt(at) } }
        return Page.of(due, size, CheckoutCursor::of)
    }

    override suspend fun save(event: CheckoutEvent): Result<Unit, CheckoutRepositoryError> {
        var result: Result<Unit, CheckoutRepositoryError> = Ok(Unit)

        val _ = checkoutsById.compute(event.checkoutId) { _, checkout ->
            if (event is CheckoutStarted) {
                if (checkout != null) {
                    result = Err(CheckoutAlreadyExists(event.checkoutId))
                    checkout
                }
                else {
                    eventOutbox.append(event)
                    Checkout.applyStarted(event).also { started ->
                        val _ = activeByExpiry.put(CheckoutCursor.of(started), started.id)
                    }
                }
            }
            else if (checkout == null) {
                result = Err(CheckoutNotFound(event.checkoutId))
                null
            }
            else if (checkout.version != event.sequenceNumber - 1) {
                result = Err(CheckoutVersionConflict(event.checkoutId, expected = event.sequenceNumber - 1, actual = checkout.version))
                checkout
            }
            else {
                checkout.applyEvent(event).also { applied ->
                    eventOutbox.append(event)
                    applied.integrationEventFor(event)?.let { outbox.append(it) }
                    if (applied.status == CheckoutStatus.Active) {
                        val _ = activeByExpiry.put(CheckoutCursor.of(applied), applied.id)
                    }
                    else {
                        val _ = activeByExpiry.remove(CheckoutCursor.of(applied))
                    }
                }
            }
        }

        return result
    }
}
