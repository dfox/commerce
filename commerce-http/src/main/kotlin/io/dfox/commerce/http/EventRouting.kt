package io.dfox.commerce.http

import io.dfox.commerce.domain.sales.checkout.*
import io.dfox.commerce.api.toApi
import io.dfox.commerce.domain.sales.cart.CartEvent
import io.dfox.commerce.domain.inventory.InventoryEvent
import io.dfox.commerce.domain.sales.order.OrderEvent
import io.dfox.commerce.domain.payments.PaymentEvent
import io.dfox.commerce.domain.catalog.product.ProductEvent
import io.dfox.commerce.service.backoffice.AdminService
import io.dfox.commerce.service.sales.cart.CartService
import io.dfox.commerce.service.sales.checkout.CheckoutService
import io.ktor.server.routing.*
import io.ktor.server.sse.*
import io.ktor.sse.*
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.map
import kotlin.time.Duration.Companion.seconds
import io.dfox.commerce.api.Event as ApiEvent

/** The domain's events, from every context, for the event log in the UI */
fun Route.eventRoutes(
    cartService: CartService,
    checkoutService: CheckoutService,
    adminService: AdminService
) {
    sse("/events") {
        heartbeat {
            period = 15.seconds
            event = ServerSentEvent(comments = "heartbeat")
        }

        // Each flow is converted before the merge, by its own family's exhaustive mapping
        merge(
            cartService.events.map { it.toServerSentEvent() },
            checkoutService.events.map { it.toServerSentEvent() },
            checkoutService.checkoutEvents.map { it.toServerSentEvent() },
            adminService.events.map { it.toServerSentEvent() },
            checkoutService.orderEvents.map { it.toServerSentEvent() },
            checkoutService.paymentEvents.map { it.toServerSentEvent() },
            checkoutService.paymentErrors.map { it.toServerSentEvent() }
        )
            .collect { event -> send(event) }
    }
}

// The ID's prefix stops the streams from colliding. The type is in the data rather than the SSE
// event field, so that a client gets every event without having to list their names.
private fun CartEvent.toServerSentEvent() = serverSentEvent(toApi(), "$id:$sequenceNumber")

private fun InventoryEvent.toServerSentEvent() = serverSentEvent(toApi(), "inventory:$productId:$sequenceNumber")

private fun CheckoutEvent.toServerSentEvent() = serverSentEvent(toApi(), "checkout:$checkoutId:$sequenceNumber")

private fun ProductEvent.toServerSentEvent() = serverSentEvent(toApi(), "product:$productId:$sequenceNumber")

private fun OrderEvent.toServerSentEvent() = serverSentEvent(toApi(), "order:$orderId:$sequenceNumber")

private fun PaymentEvent.toServerSentEvent() = serverSentEvent(toApi(), "payment:$sequenceNumber")

private fun serverSentEvent(event: ApiEvent, id: String): ServerSentEvent =
    ServerSentEvent(data = commerceObjectMapper.writeValueAsString(event), id = id)
