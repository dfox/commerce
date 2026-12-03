package io.dfox.commerce.infrastructure.messaging.kafka.sales.order

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import io.dfox.commerce.domain.Page
import io.dfox.commerce.domain.sales.order.Order
import io.dfox.commerce.domain.sales.order.OrderAlreadyExists
import io.dfox.commerce.domain.sales.order.OrderCursor
import io.dfox.commerce.domain.sales.order.OrderEvent
import io.dfox.commerce.domain.sales.order.OrderNotFound
import io.dfox.commerce.domain.sales.order.OrderRepository
import io.dfox.commerce.domain.sales.order.OrderRepositoryError
import io.dfox.commerce.domain.sales.order.OrderVersionConflict
import io.dfox.commerce.domain.sales.published.OrderId
import io.dfox.commerce.domain.sales.published.ReturnId
import io.dfox.commerce.infrastructure.messaging.kafka.CommandReply
import io.dfox.commerce.infrastructure.messaging.kafka.StateKeys
import io.dfox.commerce.infrastructure.messaging.kafka.StreamsAggregates

/**
 * Orders saved through Kafka Streams, read from this node's copy of every order.
 *
 * @param aggregates the aggregates' topology, which runs the saves and holds this node's copy
 */
class StreamsOrderRepository(private val aggregates: StreamsAggregates) : OrderRepository {

    private val spec = OrderSpec.spec

    /** Reads a page of the list of orders, newest first, from this node's copy */
    override suspend fun findPage(after: OrderCursor?, size: Int): Page<Order, OrderCursor> {
        // Just past the cursor's place, since a range includes both ends
        val from = after?.let { cursor -> StateKeys.indexOf(OrderSpec.placeOf(cursor)) + "\u0000" } ?: OrderSpec.first
        val orders = aggregates.findBetween(spec, from, OrderSpec.last, size + 1)
        return Page.of(orders.asSequence(), size, OrderCursor::of)
    }

    /** Reads the order from this node's copy */
    override suspend fun findById(id: OrderId): Order? = aggregates.find(spec, id.toString())

    /** Reads the order that the return's place names, from this node's copy */
    override suspend fun findByReturn(returnId: ReturnId): Order? = aggregates.findAt(spec, OrderSpec.placeOf(returnId))

    /** Proposes the event as a command, which the task that owns the order's partition checks and saves */
    override suspend fun save(event: OrderEvent): Result<Unit, OrderRepositoryError> =
        when (val reply = aggregates.propose(spec, event)) {
            CommandReply.Accepted -> Ok(Unit)
            // A removed one's ID was used, just as one that exists
            CommandReply.AlreadyExists, CommandReply.Removed -> Err(OrderAlreadyExists(event.orderId))
            CommandReply.NotFound -> Err(OrderNotFound(event.orderId))
            is CommandReply.Conflict -> Err(OrderVersionConflict(event.orderId, reply.current, event.sequenceNumber))
            is CommandReply.Duplicate -> throw IllegalStateException("An order claims no unique keys, but ${reply.key} was taken")
            is CommandReply.Refused -> throw IllegalStateException("An order refused its own event: ${reply.reason}")
            // Only other kinds of save get these
            is CommandReply.Rejected, is CommandReply.Handled, is CommandReply.Answered -> throw IllegalStateException("An order is saved as events it proposes, but got $reply")
        }
}
