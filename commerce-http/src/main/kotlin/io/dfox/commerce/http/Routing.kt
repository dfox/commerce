package io.dfox.commerce.http

import io.dfox.commerce.domain.cart.CartId
import io.dfox.commerce.domain.cart.CartAlreadyExists
import io.dfox.commerce.domain.cart.CartError
import io.dfox.commerce.domain.cart.CartNotFound
import io.dfox.commerce.domain.cart.CartVersionConflict
import io.dfox.commerce.domain.cart.CheckoutInProgress
import io.dfox.commerce.domain.cart.InvalidQuantity
import io.dfox.commerce.domain.cart.ItemNotInCart
import io.dfox.commerce.domain.cart.QuantityLimitExceeded
import io.dfox.commerce.domain.product.ProductId
import io.dfox.commerce.domain.inventory.ReservationId
import io.dfox.commerce.domain.inventory.ActiveReservationExists
import io.dfox.commerce.domain.inventory.InsufficientStock
import io.dfox.commerce.domain.inventory.InvalidStockQuantity
import io.dfox.commerce.domain.inventory.InventoryError
import io.dfox.commerce.domain.inventory.ReservationClosed
import io.dfox.commerce.domain.inventory.ReservationInProgress
import io.dfox.commerce.domain.inventory.ReservationNotFound
import io.dfox.commerce.domain.inventory.StockLimitExceeded
import io.dfox.commerce.domain.payment.AuthorizationClosed
import io.dfox.commerce.domain.payment.AuthorizationNotFound
import io.dfox.commerce.domain.payment.InvalidPaymentMethod
import io.dfox.commerce.domain.payment.PaymentDeclined
import io.dfox.commerce.domain.payment.PaymentError
import io.dfox.commerce.domain.payment.PaymentUnavailable
import com.github.michaelbull.result.Result
import com.github.michaelbull.result.andThen
import com.github.michaelbull.result.map
import com.github.michaelbull.result.mapBoth
import io.dfox.commerce.api.AddCartItem
import io.dfox.commerce.api.ApiError
import io.dfox.commerce.api.Cart
import io.dfox.commerce.api.Checkout
import io.dfox.commerce.api.CompleteCheckout
import io.dfox.commerce.domain.payment.PaymentMethod
import io.dfox.commerce.api.UpdateCartItemQuantity
import io.dfox.commerce.api.toApi
import io.dfox.commerce.domain.cart.CartEvent
import io.dfox.commerce.domain.inventory.InventoryEvent
import io.dfox.commerce.domain.product.ProductTranslations
import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.order.OrderEvent
import io.dfox.commerce.domain.payment.PaymentEvent
import io.dfox.commerce.domain.product.ProductEvent
import io.dfox.commerce.domain.inventory.ReleaseReason
import io.dfox.commerce.domain.inventory.Reservation
import io.dfox.commerce.domain.inventory.ReservationStatus
import io.dfox.commerce.service.admin.AdminService
import io.dfox.commerce.service.cart.CartService
import io.dfox.commerce.service.cart.CartServiceError
import io.dfox.commerce.service.checkout.CheckoutService
import io.dfox.commerce.service.checkout.CheckoutServiceError
import io.dfox.commerce.service.ProductShortage
import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.http.content.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import io.ktor.server.sse.*
import io.ktor.server.util.*
import io.ktor.sse.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.map
import java.text.Collator
import java.util.Locale
import kotlin.time.Duration.Companion.seconds
import kotlin.uuid.Uuid
import io.dfox.commerce.domain.cart.Cart as DomainCart
import io.dfox.commerce.api.Event as ApiEvent


/** The languages that the client asked for. A header that can't be read asks for nothing. */
internal fun RoutingCall.languages(): List<Locale.LanguageRange> {
    val header = request.headers[HttpHeaders.AcceptLanguage] ?: return emptyList()
    return try {
        Locale.LanguageRange.parse(header)
    } catch (_: IllegalArgumentException) {
        emptyList()
    }
}

/** Sorted for the language that the names are in, where accented letters have their own rules */
internal fun <T> List<T>.sortedByName(languages: List<Locale.LanguageRange>, name: (T) -> String): List<T> {
    val locale = languages.firstOrNull()?.let { Locale.forLanguageTag(it.range) } ?: ProductTranslations.DEFAULT_LOCALE
    return sortedWith(compareBy(Collator.getInstance(locale), name))
}

fun Application.configureRouting(
    cartService: CartService,
    checkoutService: CheckoutService,
    adminService: AdminService,
    revenue: Flow<Money>
) {
    install(SSE)

    routing {
        staticResources("/", "static")
        staticResources("/admin", "static", index = "admin.html")

        adminRoutes(adminService, revenue)

        sse("/events") {
            heartbeat {
                period = 15.seconds
                event = ServerSentEvent(comments = "heartbeat")
            }

            // Each flow is converted before the merge, by its own family's exhaustive mapping
            merge(
                cartService.events.map { it.toServerSentEvent() },
                checkoutService.events.map { it.toServerSentEvent() },
                adminService.events.map { it.toServerSentEvent() },
                checkoutService.orderEvents.map { it.toServerSentEvent() },
                checkoutService.paymentEvents.map { it.toServerSentEvent() },
                checkoutService.paymentErrors.map { it.toServerSentEvent() }
            )
                .collect { event -> send(event) }
        }

        get("/cart/{id}") {
            val id = CartId(call.pathParameters.getOrFail<Uuid>("id"))

            call.respondCart(cartService.findCart(id).andThen { cartService.toApiCart(it, call.languages()) })
        }

        get("/products") {
            val products = cartService.findProducts()
            val availability = cartService.findAvailability(products.map { it.id }.toSet())

            val languages = call.languages()

            call.respond(
                products
                    .map { it.toApi(availability.getValue(it.id), languages) }
                    .sortedByName(languages) { it.name }
            )
        }

        post("/cart/{id}/items") {
            val item = call.receive<AddCartItem>()
            val id = CartId(call.pathParameters.getOrFail<Uuid>("id"))

            call.respondCart(
                cartService.addItem(id, ProductId(item.productId), item.quantity).andThen { cartService.toApiCart(it, call.languages()) }
            )
        }

        patch("/cart/{id}/items/{productId}") {
            val quantity = call.receive<UpdateCartItemQuantity>().quantity
            val id = CartId(call.pathParameters.getOrFail<Uuid>("id"))
            val productId = ProductId(call.pathParameters.getOrFail<Uuid>("productId"))

            call.respondCart(
                cartService.changeItemQuantity(id, productId, quantity).andThen { cartService.toApiCart(it, call.languages()) }
            )
        }

        delete("/cart/{id}/items/{productId}") {
            val id = CartId(call.pathParameters.getOrFail<Uuid>("id"))
            val productId = ProductId(call.pathParameters.getOrFail<Uuid>("productId"))

            call.respondCart(cartService.removeItem(id, productId).andThen { cartService.toApiCart(it, call.languages()) })
        }

        post("/cart/{id}/checkout") {
            val id = CartId(call.pathParameters.getOrFail<Uuid>("id"))

            call.respondCheckout(checkoutService.start(id).map { checkoutService.toApiCheckout(it, call.languages()) })
        }

        get("/cart/{id}/checkout") {
            val id = CartId(call.pathParameters.getOrFail<Uuid>("id"))
            val checkout = checkoutService.findActive(id)

            if (checkout == null) {
                call.respond(HttpStatusCode.NotFound)
            }
            else {
                call.respond(checkoutService.toApiCheckout(checkout, call.languages()))
            }
        }

        post("/checkout/{id}/complete") {
            val id = ReservationId(call.pathParameters.getOrFail<Uuid>("id"))
            val method = PaymentMethod(call.receive<CompleteCheckout>().paymentMethod)

            call.respondCheckout(
                checkoutService.complete(id, method).map { checkoutService.toApiCheckout(it, call.languages()) }
            )
        }

        post("/checkout/{id}/cancel") {
            val id = ReservationId(call.pathParameters.getOrFail<Uuid>("id"))

            call.respondCheckout(checkoutService.cancel(id).map { checkoutService.toApiCheckout(it, call.languages()) })
        }
    }
}

// The ID's prefix stops the streams from colliding. The type is in the data rather than the SSE
// event field, so that a client gets every event without having to list their names.
private fun CartEvent.toServerSentEvent() = serverSentEvent(toApi(), "$id:$sequenceNumber")

private fun InventoryEvent.toServerSentEvent() = serverSentEvent(toApi(), "inventory:$productId:$sequenceNumber")

private fun ProductEvent.toServerSentEvent() = serverSentEvent(toApi(), "product:$productId:$sequenceNumber")

private fun OrderEvent.toServerSentEvent() = serverSentEvent(toApi(), "order:$orderId:$sequenceNumber")

private fun PaymentEvent.toServerSentEvent() = serverSentEvent(toApi(), "payment:$sequenceNumber")

private fun serverSentEvent(event: ApiEvent, id: String): ServerSentEvent =
    ServerSentEvent(data = commerceObjectMapper.writeValueAsString(event), id = id)

private suspend fun CheckoutService.toApiCheckout(checkout: Reservation, languages: List<Locale.LanguageRange>): Checkout =
    checkout.toApi(findProductsByIds(checkout.productIds), languages)

private suspend fun CartService.toApiCart(cart: DomainCart, languages: List<Locale.LanguageRange>): Result<Cart, CartServiceError> =
    findCartProducts(cart).map { products -> cart.toApi(products, languages) }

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
    when (error) {
        is CheckoutServiceError.CartRefused ->
            respondCartError(error.error)
        is CheckoutServiceError.InventoryRefused ->
            respondInventoryError(error.error)
        is CheckoutServiceError.PaymentRefused ->
            respondPaymentError(error.error)
        is CheckoutServiceError.CartEmpty ->
            respond(HttpStatusCode.Conflict, ApiError.CartEmpty)
        is CheckoutServiceError.InsufficientStock ->
            respond(HttpStatusCode.Conflict, error.shortages.toApiError(languages()))
        // The checkout exists, but completing it conflicts with what's now in the catalogue
        is CheckoutServiceError.ProductsNotFound ->
            respond(HttpStatusCode.Conflict, ApiError.ProductsNotFound(error.productIds.map { it.value }))
        is CheckoutServiceError.ReservationExpiryFailed ->
            throw IllegalStateException("Background failure returned to a request: $error")
    }
}

/** A checkout is its reservation, so these are about the checkout */
private suspend fun RoutingCall.respondInventoryError(error: InventoryError) {
    when (error) {
        is ReservationNotFound ->
            respond(HttpStatusCode.NotFound)
        is ReservationInProgress ->
            respond(HttpStatusCode.Conflict, ApiError.CheckoutInProgress)
        is ReservationClosed ->
            respond(HttpStatusCode.Conflict, error.status.toClosedError())
        // The checkout service reports a shortage with its products' names, and turns a checkout
        // that another request started into a success, so neither of these reaches a route
        is InsufficientStock, is ActiveReservationExists,
        // Only changing stock can refuse a quantity, and no checkout does that
        is InvalidStockQuantity, is StockLimitExceeded ->
            throw IllegalStateException("A checkout can't be refused this way: $error")
    }
}

private suspend fun RoutingCall.respondPaymentError(error: PaymentError) {
    when (error) {
        // A decline is the shopper's to fix with another card, as card processors such as Stripe
        // answer with 402
        is PaymentDeclined ->
            respond(HttpStatusCode.PaymentRequired, ApiError.PaymentDeclined(error.reason.name))
        is InvalidPaymentMethod ->
            respond(HttpStatusCode.BadRequest, ApiError.InvalidPaymentMethod)
        PaymentUnavailable ->
            respond(HttpStatusCode.ServiceUnavailable, ApiError.PaymentUnavailable)
        // The checkout captures the authorization that it has just made, once
        is AuthorizationNotFound, is AuthorizationClosed ->
            throw IllegalStateException("A checkout's payment can't be refused this way: $error")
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
    when (error) {
        is CartServiceError.CartRefused ->
            respondCartError(error.error)
        is CartServiceError.ProductNotFound ->
            respond(HttpStatusCode.NotFound)
        is CartServiceError.InsufficientStock ->
            respond(HttpStatusCode.Conflict, error.shortages.toApiError(languages()))
        is CartServiceError.ProductsNotFound ->
            respond(HttpStatusCode.Conflict, ApiError.ProductsNotFound(error.productIds.map { it.value }))
        is CartServiceError.CartSnapshotFailed, is CartServiceError.CartSnapshotUpdatesFailed ->
            throw IllegalStateException("Background failure returned to a request: $error")
    }
}

private suspend fun RoutingCall.respondCartError(error: CartError) {
    when (error) {
        is InvalidQuantity ->
            respond(HttpStatusCode.BadRequest, ApiError.InvalidQuantity(error.quantity))
        is QuantityLimitExceeded ->
            respond(
                HttpStatusCode.BadRequest,
                ApiError.QuantityLimitExceeded(error.existingQuantity, error.requestedQuantity)
            )
        is CartNotFound, is ItemNotInCart ->
            respond(HttpStatusCode.NotFound)
        is CartVersionConflict ->
            respond(HttpStatusCode.Conflict, ApiError.CartChanged)
        is CheckoutInProgress ->
            respond(HttpStatusCode.Conflict, ApiError.CheckoutInProgress)
        // A route only changes a cart that already exists, which the service didn't need to know
        is CartAlreadyExists ->
            throw IllegalStateException("A cart change can't create a cart: $error")
    }
}

internal fun List<ProductShortage>.toApiError(languages: List<Locale.LanguageRange>): ApiError =
    ApiError.InsufficientStock(
        map { shortage ->
            ApiError.Shortage(shortage.productId.value, shortage.translations.textFor(languages).name, shortage.available)
        }
    )
