package io.dfox.commerce.http

import io.dfox.commerce.domain.sales.checkout.*
import io.dfox.commerce.api.toApi
import io.dfox.commerce.domain.sales.cart.CartEvent
import io.dfox.commerce.domain.inventory.InventoryEvent
import io.dfox.commerce.domain.sales.order.OrderEvent
import io.dfox.commerce.domain.payments.PaymentEvent
import io.dfox.commerce.domain.catalog.product.ProductEvent
import io.dfox.commerce.service.DomainEventFeed
import io.ktor.server.routing.*
import io.ktor.server.sse.*
import io.ktor.sse.*
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.map
import kotlin.time.Duration.Companion.seconds
import io.dfox.commerce.api.Event as ApiEvent

/**
 * Serves the domain's events, from every context, for the event log in the UI.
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
            eventFeed.carts().map { it.toServerSentEvent() },
            eventFeed.stock().map { it.toServerSentEvent() },
            eventFeed.checkouts().map { it.toServerSentEvent() },
            eventFeed.products().map { it.toServerSentEvent() },
            eventFeed.orders().map { it.toServerSentEvent() },
            eventFeed.payments().map { it.toServerSentEvent() }
        )
            .collect { event -> send(event) }
    }
}

// The ID's prefix stops the streams from colliding. The type is in the data rather than the SSE
// event field, so that a client gets every event without having to list their names.

/** Sends a cart's event, with an ID that names its stream and place in it */
private fun CartEvent.toServerSentEvent() = serverSentEvent(toApi(), "$id:$sequenceNumber")

/** Sends a product's stock event, with an ID that names its stream and place in it */
private fun InventoryEvent.toServerSentEvent() = serverSentEvent(toApi(), "inventory:$productId:$sequenceNumber")

/** Sends a checkout's event, with an ID that names its stream and place in it */
private fun CheckoutEvent.toServerSentEvent() = serverSentEvent(toApi(), "checkout:$checkoutId:$sequenceNumber")

/** Sends a product's event, with an ID that names its stream and place in it */
private fun ProductEvent.toServerSentEvent() = serverSentEvent(toApi(), "product:$productId:$sequenceNumber")

/** Sends an order's event, with an ID that names its stream and place in it */
private fun OrderEvent.toServerSentEvent() = serverSentEvent(toApi(), "order:$orderId:$sequenceNumber")

/**
 * Sends a webhook, with an ID that names its call. A webhook's sequence number only counts those
 * about the same thing, but each answers its own call.
 */
private fun PaymentEvent.toServerSentEvent() = serverSentEvent(toApi(), "payment:$idempotencyKey")

/** Sends [event] as JSON, with [id] */
private fun serverSentEvent(event: ApiEvent, id: String): ServerSentEvent =
    ServerSentEvent(data = commerceObjectMapper.writeValueAsString(event), id = id)
