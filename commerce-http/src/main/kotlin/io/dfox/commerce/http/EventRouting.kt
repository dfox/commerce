package io.dfox.commerce.http

import io.dfox.commerce.domain.sales.checkout.*
import io.dfox.commerce.api.Event
import io.dfox.commerce.api.toApi
import io.dfox.commerce.domain.sales.cart.CartEvent
import io.dfox.commerce.domain.inventory.InventoryEvent
import io.dfox.commerce.domain.sales.order.OrderEvent
import io.dfox.commerce.domain.payments.PaymentEvent
import io.dfox.commerce.domain.catalog.product.ProductEvent
import io.dfox.commerce.service.DomainEventFeed
import io.dfox.commerce.service.Recorded
import io.ktor.server.routing.*
import io.ktor.server.sse.*
import io.ktor.sse.*
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.map
import kotlin.time.Duration.Companion.seconds

/**
 * Serves the domain's events, from every context, each with who it was for, for the event log in
 * the UI.
 *
 * @param eventFeed the events
 */
fun Route.eventRoutes(eventFeed: DomainEventFeed) {
    sse("/events") {
        heartbeat {
            period = 15.seconds
            event = ServerSentEvent(comments = "heartbeat")
        }

        // Each flow is converted before the merge, by its own family's exhaustive mapping
        merge(
            eventFeed.carts().map { it.toServerSentEvent(CartEvent::toApi, CartEvent::serverSentEventId) },
            eventFeed.stock().map { it.toServerSentEvent(InventoryEvent::toApi, InventoryEvent::serverSentEventId) },
            eventFeed.checkouts().map { it.toServerSentEvent(CheckoutEvent::toApi, CheckoutEvent::serverSentEventId) },
            eventFeed.products().map { it.toServerSentEvent(ProductEvent::toApi, ProductEvent::serverSentEventId) },
            eventFeed.orders().map { it.toServerSentEvent(OrderEvent::toApi, OrderEvent::serverSentEventId) },
            eventFeed.payments().map { it.toServerSentEvent(PaymentEvent::toApi, PaymentEvent::serverSentEventId) }
        )
            .collect { event -> send(event) }
    }
}

// The ID's prefix stops the streams from colliding. The type is in the data rather than the SSE
// event field, so that a client gets every event without having to list their names.

/** Names a cart's event's stream and place in it */
private fun CartEvent.serverSentEventId() = "cart:$id:$sequenceNumber"

/** Names a product's stock event's stream and place in it */
private fun InventoryEvent.serverSentEventId() = "inventory:$productId:$sequenceNumber"

/** Names a checkout's event's stream and place in it */
private fun CheckoutEvent.serverSentEventId() = "checkout:$checkoutId:$sequenceNumber"

/** Names a product's event's stream and place in it */
private fun ProductEvent.serverSentEventId() = "product:$productId:$sequenceNumber"

/** Names an order's event's stream and place in it */
private fun OrderEvent.serverSentEventId() = "order:$orderId:$sequenceNumber"

/**
 * Names a webhook's call. A webhook's sequence number only counts those about the same thing, but
 * each answers its own call.
 */
private fun PaymentEvent.serverSentEventId() = "payment:$idempotencyKey"

/** Sends the event as JSON, with who it was for, mapped by [mapping], and with the ID [id] gives it */
private fun <E : Any> Recorded<E>.toServerSentEvent(mapping: (E) -> Event, id: (E) -> String): ServerSentEvent =
    ServerSentEvent(data = commerceObjectMapper.writeValueAsString(toApi(mapping)), id = id(event))
