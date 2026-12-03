package io.dfox.commerce.infrastructure.messaging.kafka.sales.cart

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import io.dfox.commerce.domain.Page
import io.dfox.commerce.domain.sales.cart.Cart
import io.dfox.commerce.domain.sales.cart.CartAlreadyExists
import io.dfox.commerce.domain.sales.cart.CartCursor
import io.dfox.commerce.domain.sales.cart.CartEvent
import io.dfox.commerce.domain.sales.cart.CartId
import io.dfox.commerce.domain.sales.cart.CartNotFound
import io.dfox.commerce.domain.sales.cart.CartRepository
import io.dfox.commerce.domain.sales.cart.CartRepositoryError
import io.dfox.commerce.domain.sales.cart.CartVersionConflict
import io.dfox.commerce.infrastructure.messaging.kafka.CommandReply
import io.dfox.commerce.infrastructure.messaging.kafka.StateKeys
import io.dfox.commerce.infrastructure.messaging.kafka.StreamsAggregates
import kotlin.time.Instant

/**
 * Carts saved through Kafka Streams: a save is a command, which the task that owns the cart's
 * partition checks and saves, and reads come from this node's copy of every cart in use. The copy
 * is each cart as it is, so a read replays nothing, and there are no snapshots to bring up to date.
 *
 * @param aggregates the aggregates' topology, which runs the saves and holds this node's copy
 */
class StreamsCartRepository(private val aggregates: StreamsAggregates) : CartRepository {

    private val spec = CartSpec.spec

    /** Reads the cart from this node's copy */
    override suspend fun findCart(id: CartId): Cart? = aggregates.find(spec, id.toString())

    /** Reads the list of carts by when they last changed, up to the first not yet due */
    override suspend fun findDue(at: Instant, after: CartCursor?, size: Int): Page<Cart, CartCursor> {
        // Just past the cursor's place, since a range includes both ends
        val from = after?.let { cursor -> StateKeys.indexOf(CartSpec.placeOf(cursor.updatedAt, cursor.cartId.toString())) + "\u0000" }
            ?: CartSpec.first
        val carts = aggregates.findBetween(spec, from, CartSpec.last, size + 1)
        return Page.of(carts.asSequence().takeWhile { it.isExpiredAt(at) }, size, CartCursor::of)
    }

    /** Reads the events from the history this node's copy keeps */
    override suspend fun findEvents(cartId: CartId, fromSequenceNumber: Int): List<CartEvent> =
        aggregates.findEvents(spec, cartId.toString(), fromSequenceNumber.coerceAtLeast(0), Int.MAX_VALUE)

    /** Proposes the event as a command, which the task that owns the cart's partition checks and saves */
    override suspend fun save(event: CartEvent): Result<Unit, CartRepositoryError> =
        when (val reply = aggregates.propose(spec, event)) {
            CommandReply.Accepted -> Ok(Unit)
            // A removed one's ID was used, just as one that exists
            CommandReply.AlreadyExists, CommandReply.Removed -> Err(CartAlreadyExists(event.id))
            CommandReply.NotFound -> Err(CartNotFound(event.id))
            is CommandReply.Conflict -> Err(CartVersionConflict(event.id, reply.current, event.sequenceNumber))
            is CommandReply.Duplicate -> throw IllegalStateException("A cart claims no unique keys, but ${reply.key} was taken")
            is CommandReply.Refused -> throw IllegalStateException("A cart refused its own event: ${reply.reason}")
            // Only other kinds of save get these
            is CommandReply.Rejected, is CommandReply.Handled, is CommandReply.Answered -> throw IllegalStateException("A cart is saved as events it proposes, but got $reply")
        }

}
