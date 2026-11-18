package io.dfox.commerce.infrastructure.messaging.kafka.sales.order

import io.dfox.commerce.domain.sales.order.Order
import io.dfox.commerce.domain.sales.order.OrderCursor
import io.dfox.commerce.domain.sales.order.OrderEvent
import io.dfox.commerce.domain.sales.order.OrderPlaced
import io.dfox.commerce.domain.sales.published.ReturnId
import io.dfox.commerce.infrastructure.avro.OrderAvro
import io.dfox.commerce.infrastructure.avro.StoredOrderAvro
import io.dfox.commerce.infrastructure.messaging.TopicSpecs
import io.dfox.commerce.infrastructure.messaging.kafka.AggregateSpec
import io.dfox.commerce.infrastructure.messaging.kafka.StateKeys
import io.dfox.commerce.infrastructure.messaging.kafka.salesPublication

/**
 * Orders as commands, listed newest first, with each return naming its order, so finding an order
 * by a return reads one key. Sales tells the other contexts of a sale and each step of a return,
 * in the same transaction as the order's event.
 */
internal object OrderSpec {
    private const val NEWEST_FIRST = "newest-first"

    /** The place, newest first, of an order at [cursor] */
    fun placeOf(cursor: OrderCursor) = StateKeys.newestFirst(NEWEST_FIRST, cursor.placedAt, cursor.orderId.toString())

    fun placeOf(returnId: ReturnId) = "return/$returnId"

    val first = StateKeys.firstOf(NEWEST_FIRST)
    val last = StateKeys.lastOf(NEWEST_FIRST)

    val spec = AggregateSpec<OrderEvent, Order>(
        name = TopicSpecs.orders.name,
        events = OrderAvro,
        state = StoredOrderAvro,
        keyOf = { event -> event.orderId.toString() },
        sequenceNumberOf = OrderEvent::sequenceNumber,
        creates = { event -> event is OrderPlaced },
        versionOf = Order::version,
        apply = { current, event ->
            if (event is OrderPlaced) {
                Order.applyPlaced(event)
            } else {
                checkNotNull(current) { "${event.orderId} was changed before it was placed" }.applyEvent(event)
            }
        },
        indexesOf = { order -> listOf(placeOf(OrderCursor.of(order))) + order.returns.map { placeOf(it.id) } },
        publications = listOf(salesPublication(OrderEvent.Companion::integrationEventFor))
    )
}
