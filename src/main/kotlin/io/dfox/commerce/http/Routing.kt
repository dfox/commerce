package io.dfox.commerce.http


import com.github.michaelbull.result.Result
import com.github.michaelbull.result.map
import com.github.michaelbull.result.mapBoth
import io.dfox.commerce.api.AddCartItem
import io.dfox.commerce.api.ApiError
import io.dfox.commerce.api.Cart
import io.dfox.commerce.api.Checkout
import io.dfox.commerce.api.UpdateCartItemQuantity
import io.dfox.commerce.api.toApi
import io.dfox.commerce.domain.CartEvent
import io.dfox.commerce.domain.InventoryEvent
import io.dfox.commerce.domain.ProductEvent
import io.dfox.commerce.domain.ReleaseReason
import io.dfox.commerce.domain.Reservation
import io.dfox.commerce.domain.ReservationStatus
import io.dfox.commerce.service.AdminService
import io.dfox.commerce.service.CartChanged
import io.dfox.commerce.service.CartEmpty
import io.dfox.commerce.service.CartNotFound
import io.dfox.commerce.service.CartService
import io.dfox.commerce.service.CartServiceError
import io.dfox.commerce.service.CheckoutClosed
import io.dfox.commerce.service.CheckoutInProgress
import io.dfox.commerce.service.CheckoutNotFound
import io.dfox.commerce.service.CheckoutService
import io.dfox.commerce.service.CheckoutServiceError
import io.dfox.commerce.service.InsufficientStock
import io.dfox.commerce.service.InvalidQuantity
import io.dfox.commerce.service.ItemNotInCart
import io.dfox.commerce.service.ProductNotFound
import io.dfox.commerce.service.QuantityLimitExceeded
import io.dfox.commerce.service.ServiceError
import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.http.content.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import io.ktor.server.sse.*
import io.ktor.server.util.*
import io.ktor.sse.*
import io.ktor.util.*
import kotlinx.coroutines.flow.merge
import kotlin.time.Duration.Companion.seconds
import kotlin.uuid.Uuid
import io.dfox.commerce.domain.Cart as DomainCart
import io.dfox.commerce.domain.Event as DomainEvent


private val PublishServiceError = AttributeKey<(ServiceError) -> Unit>("PublishServiceError")

/** Every failure that a service returns comes through here on its way to the caller. */
internal fun RoutingCall.publishServiceError(error: ServiceError) {
    application.attributes[PublishServiceError](error)
}

fun Application.configureRouting(
    cartService: CartService,
    checkoutService: CheckoutService,
    adminService: AdminService,
    publishError: (ServiceError) -> Unit
) {
    install(SSE)
    attributes.put(PublishServiceError, publishError)

    routing {
        staticResources("/", "static")
        staticResources("/admin", "static", index = "admin.html")

        adminRoutes(adminService)

        sse("/events") {
            heartbeat {
                period = 15.seconds
                event = ServerSentEvent(comments = "heartbeat")
            }

            merge<DomainEvent>(cartService.events, checkoutService.events, adminService.events)
                .collect { event -> send(event.toServerSentEvent()) }
        }

        get("/cart/{id}") {
            val id = call.pathParameters.getOrFail<Uuid>("id")

            call.respondCart(cartService.findCart(id).map { cartService.toApiCart(it) })
        }

        get("/products") {
            val products = cartService.findProducts()
            val availability = cartService.findAvailability(products.map { it.id }.toSet())

            call.respond(products.map { it.toApi(availability.getValue(it.id)) })
        }

        post("/cart/{id}/items") {
            val item = call.receive<AddCartItem>()
            val id = call.pathParameters.getOrFail<Uuid>("id")

            call.respondCart(
                cartService.addItem(id, item.productId, item.quantity).map { cartService.toApiCart(it) }
            )
        }

        patch("/cart/{id}/items/{productId}") {
            val quantity = call.receive<UpdateCartItemQuantity>().quantity
            val id = call.pathParameters.getOrFail<Uuid>("id")
            val productId = call.pathParameters.getOrFail<Uuid>("productId")

            call.respondCart(
                cartService.changeItemQuantity(id, productId, quantity).map { cartService.toApiCart(it) }
            )
        }

        delete("/cart/{id}/items/{productId}") {
            val id = call.pathParameters.getOrFail<Uuid>("id")
            val productId = call.pathParameters.getOrFail<Uuid>("productId")

            call.respondCart(cartService.removeItem(id, productId).map { cartService.toApiCart(it) })
        }

        post("/cart/{id}/checkout") {
            val id = call.pathParameters.getOrFail<Uuid>("id")

            call.respondCheckout(checkoutService.start(id).map { checkoutService.toApiCheckout(it) })
        }

        get("/cart/{id}/checkout") {
            val id = call.pathParameters.getOrFail<Uuid>("id")
            val checkout = checkoutService.findActive(id)

            if (checkout == null) {
                call.respond(HttpStatusCode.NotFound)
            }
            else {
                call.respond(checkoutService.toApiCheckout(checkout))
            }
        }

        post("/checkout/{id}/complete") {
            val id = call.pathParameters.getOrFail<Uuid>("id")

            call.respondCheckout(checkoutService.complete(id).map { checkoutService.toApiCheckout(it) })
        }

        post("/checkout/{id}/cancel") {
            val id = call.pathParameters.getOrFail<Uuid>("id")

            call.respondCheckout(checkoutService.cancel(id).map { checkoutService.toApiCheckout(it) })
        }
    }
}

// The ID's prefix stops the streams from colliding. The type is in the data rather than the SSE
// event field, so that a client gets every event without having to list their names.
private fun DomainEvent.toServerSentEvent(): ServerSentEvent =
    ServerSentEvent(
        data = commerceObjectMapper.writeValueAsString(toApi()),
        id = when (this) {
            is CartEvent -> "$id:$sequenceNumber"
            is InventoryEvent -> "inventory:$productId:$sequenceNumber"
            is ProductEvent -> "product:$productId:$sequenceNumber"
        }
    )

private suspend fun CheckoutService.toApiCheckout(checkout: Reservation): Checkout {
    val productIds = checkout.lines.map { it.productId }.toSet()
    return checkout.toApi(findProductsByIds(productIds))
}

private suspend fun CartService.toApiCart(cart: DomainCart): Cart {
    val productIds = cart.items.map { it.productId }.toSet()
    return cart.toApi(findProductsByIds(productIds))
}

private suspend fun RoutingCall.respondCart(result: Result<Cart, CartServiceError>) {
    result.mapBoth(
        success = { cart -> respond(cart) },
        failure = { error -> respondCartServiceError(error) }
    )
}

private suspend fun RoutingCall.respondCheckout(result: Result<Checkout, CheckoutServiceError>) {
    result.mapBoth(
        success = { checkout -> respond(checkout) },
        failure = { error -> respondCheckoutServiceError(error) }
    )
}

private suspend fun RoutingCall.respondCheckoutServiceError(error: CheckoutServiceError) {
    publishServiceError(error)
    when (error) {
        is CartNotFound, is CheckoutNotFound ->
            respond(HttpStatusCode.NotFound)
        is CartEmpty ->
            respond(HttpStatusCode.Conflict, ApiError.CartEmpty)
        is CartChanged ->
            respond(HttpStatusCode.Conflict, ApiError.CartChanged)
        is InsufficientStock ->
            respond(HttpStatusCode.Conflict, error.toApiError())
        is CheckoutInProgress ->
            respond(HttpStatusCode.Conflict, ApiError.CheckoutInProgress)
        is CheckoutClosed ->
            respond(HttpStatusCode.Conflict, error.status.toClosedError())
    }
}

private fun ReservationStatus.toClosedError(): ApiError =
    when (this) {
        ReservationStatus.Committed -> ApiError.CheckoutCompleted
        is ReservationStatus.Released -> when (reason) {
            ReleaseReason.CANCELLED -> ApiError.CheckoutCancelled
            ReleaseReason.EXPIRED -> ApiError.CheckoutExpired
            ReleaseReason.CART_CHANGED -> ApiError.CartChanged
        }
        ReservationStatus.Active, ReservationStatus.Completing ->
            throw IllegalStateException("Checkout isn't closed: $this")
    }

private suspend fun RoutingCall.respondCartServiceError(error: CartServiceError) {
    publishServiceError(error)
    when (error) {
        is InvalidQuantity ->
            respond(HttpStatusCode.BadRequest, ApiError.InvalidQuantity(error.quantity))
        is QuantityLimitExceeded ->
            respond(
                HttpStatusCode.BadRequest,
                ApiError.QuantityLimitExceeded(error.existingQuantity, error.requestedQuantity)
            )
        is CartNotFound, is ItemNotInCart, is ProductNotFound ->
            respond(HttpStatusCode.NotFound)
        is CartChanged ->
            respond(HttpStatusCode.Conflict, ApiError.CartChanged)
        is InsufficientStock ->
            respond(HttpStatusCode.Conflict, error.toApiError())
        is CheckoutInProgress ->
            respond(HttpStatusCode.Conflict, ApiError.CheckoutInProgress)
    }
}

internal fun InsufficientStock.toApiError(): ApiError =
    ApiError.InsufficientStock(
        shortages.map { ApiError.Shortage(it.productId, it.name, it.available) }
    )
