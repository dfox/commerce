package io.dfox.commerce.infrastructure.messaging.kafka.sales.checkout

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import io.dfox.commerce.domain.Page
import io.dfox.commerce.domain.sales.cart.CartId
import io.dfox.commerce.domain.sales.checkout.Checkout
import io.dfox.commerce.domain.sales.checkout.CheckoutAlreadyExists
import io.dfox.commerce.domain.sales.checkout.CheckoutCursor
import io.dfox.commerce.domain.sales.checkout.CheckoutEvent
import io.dfox.commerce.domain.sales.checkout.CheckoutNotFound
import io.dfox.commerce.domain.sales.checkout.CheckoutRepository
import io.dfox.commerce.domain.sales.checkout.CheckoutRepositoryError
import io.dfox.commerce.domain.sales.checkout.CheckoutVersionConflict
import io.dfox.commerce.domain.sales.published.CheckoutId
import io.dfox.commerce.infrastructure.messaging.kafka.CommandReply
import io.dfox.commerce.infrastructure.messaging.kafka.StateKeys
import io.dfox.commerce.infrastructure.messaging.kafka.StreamsAggregates
import kotlin.time.Instant

/**
 * Checkouts saved through Kafka Streams. The task that owns a checkout's partition checks its
 * version, which is still what lets only one request begin paying for it. Reads come from this
 * node's copy of every checkout.
 *
 * @param aggregates the aggregates' topology, which runs the saves and holds this node's copy
 */
class StreamsCheckoutRepository(private val aggregates: StreamsAggregates) : CheckoutRepository {

    private val spec = CheckoutSpec.spec

    /** Makes an ID in the cart's partition, as its cart is, so one task holds a cart and its checkouts */
    override fun newId(cartId: CartId): CheckoutId = aggregates.idWith(cartId.toString(), CheckoutId::random)

    /** Reads the checkout from this node's copy */
    override suspend fun findById(id: CheckoutId): Checkout? = aggregates.find(spec, id.toString())

    /** Reads the cart's open checkout from this node's copy */
    override suspend fun findOpen(cartId: CartId): Checkout? {
        val (from, to) = CheckoutSpec.openOf(cartId.toString())
        return aggregates.findBetween(spec, from, to, 1).firstOrNull()
    }

    /** Reads the list of active checkouts, by when they expire, up to the first not yet due */
    override suspend fun findDue(at: Instant, after: CheckoutCursor?, size: Int): Page<Checkout, CheckoutCursor> {
        // Just past the cursor's place, since a range includes both ends
        val from = after?.let { cursor -> StateKeys.indexOf(CheckoutSpec.activePlaceOf(cursor)) + "\u0000" } ?: CheckoutSpec.firstActive
        val checkouts = aggregates.findBetween(spec, from, CheckoutSpec.lastActive, size + 1)
        return Page.of(checkouts.asSequence().takeWhile { it.isExpiredAt(at) }, size, CheckoutCursor::of)
    }

    /** Reads every checkout being paid for in one read, since only a few ever are at once */
    override suspend fun findCompleting(since: Instant): List<Checkout> =
        aggregates.findBetween(spec, CheckoutSpec.firstCompleting, CheckoutSpec.lastCompleting, Int.MAX_VALUE)
            .filter { it.isCompletingSince(since) }

    /** Proposes the event as a command, which the task that owns the checkout's partition checks and saves */
    override suspend fun save(event: CheckoutEvent): Result<Unit, CheckoutRepositoryError> =
        when (val reply = aggregates.propose(spec, event)) {
            CommandReply.Accepted -> Ok(Unit)
            // A removed one's ID was used, just as one that exists
            CommandReply.AlreadyExists, CommandReply.Removed -> Err(CheckoutAlreadyExists(event.checkoutId))
            CommandReply.NotFound -> Err(CheckoutNotFound(event.checkoutId))
            is CommandReply.Conflict -> Err(CheckoutVersionConflict(event.checkoutId, reply.current, event.sequenceNumber))
            is CommandReply.Duplicate -> throw IllegalStateException("A checkout claims no unique keys, but ${reply.key} was taken")
            is CommandReply.Refused -> throw IllegalStateException("A checkout refused its own event: ${reply.reason}")
            // Only other kinds of save get these
            is CommandReply.Rejected, is CommandReply.Handled, is CommandReply.Answered -> throw IllegalStateException("A checkout is saved as events it proposes, but got $reply")
        }
}
