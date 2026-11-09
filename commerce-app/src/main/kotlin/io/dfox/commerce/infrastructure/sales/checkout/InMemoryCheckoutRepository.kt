package io.dfox.commerce.infrastructure.sales.checkout

import io.dfox.commerce.domain.sales.published.CheckoutId
import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import com.github.michaelbull.result.onOk
import io.dfox.commerce.domain.sales.cart.CartId
import io.dfox.commerce.domain.sales.checkout.*
import io.dfox.commerce.domain.sales.published.SalesIntegrationEvent
import io.dfox.commerce.infrastructure.messaging.InMemoryOutbox
import io.dfox.commerce.infrastructure.messaging.Outbox
import io.dfox.commerce.service.eventFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Instant

/**
 * Checkouts are locked optimistically, as carts and orders are: a change is saved only if the
 * checkout is still at the version it was decided from, which is checked inside
 * [ConcurrentHashMap.compute]. That version check is what lets only one request begin paying.
 * What other contexts should hear of a change goes to sales' [outbox] in the same step.
 */
class InMemoryCheckoutRepository(
    private val outbox: Outbox<SalesIntegrationEvent> = InMemoryOutbox("sales")
) : CheckoutRepository {

    private val checkoutsById = ConcurrentHashMap<CheckoutId, Checkout>()

    private val _events = eventFlow<CheckoutEvent>()

    override val events: SharedFlow<CheckoutEvent> = _events.asSharedFlow()

    override suspend fun findById(id: CheckoutId): Checkout? = checkoutsById[id]

    override suspend fun findOpen(cartId: CartId): Checkout? =
        checkoutsById.values.find { checkout ->
            checkout.cartId == cartId &&
                (checkout.status == CheckoutStatus.Active || checkout.status == CheckoutStatus.Completing)
        }

    override suspend fun findDue(at: Instant): List<Checkout> =
        checkoutsById.values.filter { it.isExpiredAt(at) }

    override suspend fun save(event: CheckoutEvent): Result<Unit, CheckoutRepositoryError> {
        var result: Result<Unit, CheckoutRepositoryError> = Ok(Unit)

        val _ = checkoutsById.compute(event.checkoutId) { _, checkout ->
            if (event is CheckoutStarted) {
                if (checkout != null) {
                    result = Err(CheckoutAlreadyExists(event.checkoutId))
                    checkout
                }
                else {
                    Checkout.applyStarted(event)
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
                    applied.integrationEventFor(event)?.let { outbox.append(it) }
                }
            }
        }

        // Emit outside compute so that subscribers never run while holding the map's lock
        return result.onOk {
            _events.tryEmit(event)
        }
    }
}
