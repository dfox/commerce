package io.dfox.commerce.http

import io.dfox.commerce.domain.sales.published.CheckoutId
import io.dfox.commerce.domain.sales.checkout.*
import io.dfox.commerce.domain.sales.shopper.CartNotWaiting
import io.dfox.commerce.domain.sales.shopper.NotTheirCart
import io.dfox.commerce.domain.sales.shopper.SameCart
import io.dfox.commerce.domain.sales.shopper.ShopperAlreadyExists
import io.dfox.commerce.domain.sales.shopper.ShopperError
import io.dfox.commerce.domain.sales.shopper.ShopperId
import io.dfox.commerce.domain.sales.shopper.ShopperNotFound
import io.dfox.commerce.domain.sales.shopper.ShopperRemoved
import io.dfox.commerce.domain.sales.shopper.ShopperSignedIn
import io.dfox.commerce.domain.sales.shopper.ShopperVersionConflict
import io.dfox.commerce.domain.sales.cart.CartAlreadyExists
import io.dfox.commerce.domain.sales.cart.CartAlreadyMerged
import io.dfox.commerce.domain.sales.cart.CartAlreadyOwned
import io.dfox.commerce.domain.sales.cart.CartError
import io.dfox.commerce.domain.sales.cart.CartNotExpired
import io.dfox.commerce.domain.sales.cart.CartNotFound
import io.dfox.commerce.domain.sales.cart.CartVersionConflict
import io.dfox.commerce.domain.sales.cart.CheckoutInProgress
import io.dfox.commerce.domain.sales.cart.InvalidQuantity
import io.dfox.commerce.domain.sales.cart.ItemNotInCart
import io.dfox.commerce.domain.sales.cart.ProductVersionNotNewer
import io.dfox.commerce.domain.sales.cart.QuantityLimitExceeded
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.service.catalog.search.ListingCursor
import io.dfox.commerce.service.catalog.search.SortLanguage
import io.dfox.commerce.domain.payments.AuthorizationClosed
import io.dfox.commerce.domain.payments.AuthorizationNotFound
import io.dfox.commerce.domain.payments.CaptureNotFound
import io.dfox.commerce.domain.payments.RefundExceedsCapture
import io.dfox.commerce.domain.payments.RefundRefused
import io.dfox.commerce.domain.payments.InvalidPaymentMethod
import io.dfox.commerce.domain.payments.PaymentDeclined
import io.dfox.commerce.domain.payments.PaymentError
import io.dfox.commerce.domain.payments.PaymentUnavailable
import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Result
import com.github.michaelbull.result.mapBoth
import com.github.michaelbull.result.orElse
import com.github.michaelbull.result.zip
import io.dfox.commerce.api.AcknowledgeCartItemChanges
import io.dfox.commerce.api.AddCartItem
import io.dfox.commerce.api.ApiError
import io.dfox.commerce.api.CompleteCheckout
import io.dfox.commerce.domain.payments.PaymentMethod
import io.dfox.commerce.api.UpdateCartItemQuantity
import io.dfox.commerce.api.listingCursor
import io.dfox.commerce.api.toApi
import io.dfox.commerce.service.Actor
import kotlinx.coroutines.withContext
import io.dfox.commerce.service.sales.cart.CartService
import io.dfox.commerce.domain.catalog.published.PhotoId
import io.dfox.commerce.service.catalog.photo.PhotoService
import io.dfox.commerce.service.catalog.showcase.ShowcaseService
import io.dfox.commerce.service.sales.cart.CartServiceError
import io.dfox.commerce.service.sales.cart.CartView
import io.dfox.commerce.service.sales.checkout.CheckoutService
import io.dfox.commerce.service.sales.checkout.CheckoutServiceError
import io.dfox.commerce.service.sales.checkout.CheckoutView
import io.ktor.http.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import io.ktor.server.util.*

/**
 * Serves what a shopper does: browse products, fill a cart and check it out.
 *
 * @param cartService for their carts
 * @param checkoutService for checking carts out
 * @param photoService for products' photos
 * @param showcaseService for showcases
 */
fun Route.shopRoutes(
    cartService: CartService,
    checkoutService: CheckoutService,
    photoService: PhotoService,
    showcaseService: ShowcaseService
) {
    // A photo never changes, so a browser, or anything between, can keep it for good
    get("/photos/{id}") {
        val id = call.pathId("id", ::PhotoId)
        val photo = photoService.findPhoto(id)

        if (photo == null) {
            call.respond(HttpStatusCode.NotFound)
        }
        else {
            call.response.header(HttpHeaders.CacheControl, "public, max-age=31536000, immutable")
            call.respondBytes(photo.bytes(), ContentType.parse(photo.type.mediaType))
        }
    }

    // Starts an anonymous shopper's session if there's none, since making a cart is when a visitor
    // first needs to be someone. A shopper who has a cart gets it back. A new shopper is the actor
    // from here on, so their cart is theirs rather than a visitor's. An anonymous shopper whose cart
    // expired while they kept looking at it has left, and their ID can't be used again, so they
    // start afresh as a new anonymous shopper.
    post("/cart") {
        val session = call.shopperSessionOrNew()
        val made = cartService.createCartAs(session).orElse { error ->
            if (error == CartServiceError.ShopperRefused(ShopperRemoved(session.shopperId))) {
                cartService.createCartAs(call.startAnonymousSession())
            }
            else {
                Err(error)
            }
        }
        call.respondCart(made)
    }

    get("/cart") {
        call.withShopper { shopperId -> call.respondCart(cartService.findCart(shopperId)) }
    }

    get("/products") {
        val languages = call.languages()

        zip({ call.productQuery() }, { call.productFilter() }) { query, filter ->
            cartService.findListings(
                SortLanguage.of(languages),
                query,
                filter,
                after = call.after(::listingCursor)
            )
        }.mapBoth(
            success = { listings -> call.respond(listings.toApi(ListingCursor::toApi) { it.toApi(languages) }) },
            failure = { error -> call.respond(HttpStatusCode.BadRequest, error) }
        )
    }

    get("/products/{id}") {
        val id = call.pathId("id", ::ProductId)

        cartService.findProduct(id).mapBoth(
            success = { product -> call.respond(product.toApi(call.languages())) },
            failure = { error -> call.respondCartServiceError(error) }
        )
    }

    get("/showcases/{name}") {
        call.withShowcaseName { name -> call.respondShowcase(showcaseService.findShowcase(name)) }
    }

    get("/products/facets") {
        val languages = call.languages()

        zip({ call.productQuery() }, { call.productFilter() }) { query, filter -> cartService.findFacets(query, filter) }.mapBoth(
            success = { facets -> call.respond(facets.toApi(languages)) },
            failure = { error -> call.respond(HttpStatusCode.BadRequest, error) }
        )
    }

    post("/cart/items") {
        val item = call.receive<AddCartItem>()

        call.withShopper { shopperId ->
            call.respondCart(cartService.addItem(shopperId, ProductId(item.productId), item.quantity))
        }
    }

    patch("/cart/items/{productId}") {
        val quantity = call.receive<UpdateCartItemQuantity>().quantity
        val productId = call.pathId("productId", ::ProductId)

        call.withShopper { shopperId -> call.respondCart(cartService.changeItemQuantity(shopperId, productId, quantity)) }
    }

    post("/cart/items/{productId}/acknowledge") {
        val productVersion = call.receive<AcknowledgeCartItemChanges>().productVersion
        val productId = call.pathId("productId", ::ProductId)

        call.withShopper { shopperId ->
            call.respondCart(cartService.acknowledgeChanges(shopperId, productId, productVersion))
        }
    }

    delete("/cart/items/{productId}") {
        val productId = call.pathId("productId", ::ProductId)

        call.withShopper { shopperId -> call.respondCart(cartService.removeItem(shopperId, productId)) }
    }

    post("/cart/checkout") {
        call.withShopper { shopperId -> call.respondCheckout(checkoutService.start(shopperId)) }
    }

    get("/cart/checkout") {
        call.withShopper { shopperId ->
            checkoutService.findActive(shopperId).mapBoth(
                success = { checkout ->
                    if (checkout == null) {
                        // The cart is there, with no checkout
                        call.respond(HttpStatusCode.NoContent)
                    }
                    else {
                        call.respond(checkout.toApi(call.languages()))
                    }
                },
                failure = { error -> call.respondCheckoutServiceError(error) }
            )
        }
    }

    post("/checkout/{id}/complete") {
        val id = call.pathId("id", ::CheckoutId)
        val method = PaymentMethod(call.receive<CompleteCheckout>().paymentMethod)

        call.withShopper { shopperId -> call.respondCheckout(checkoutService.complete(shopperId, id, method)) }
    }

    post("/checkout/{id}/cancel") {
        val id = call.pathId("id", ::CheckoutId)

        call.withShopper { shopperId -> call.respondCheckout(checkoutService.cancel(shopperId, id)) }
    }
}

/** Makes the cart of [session]'s shopper, as that shopper */
private suspend fun CartService.createCartAs(session: ShopperSession): Result<CartView, CartServiceError> =
    withContext(Actor.Shopper(session.shopperId)) { createCart(session.shopperId, session.signedIn) }

/**
 * Answers with what [block] does for the request's shopper, or with 404 if there's no session, since
 * a visitor who never made a cart has no cart or checkout to find
 */
private suspend fun RoutingCall.withShopper(block: suspend (shopperId: ShopperId) -> Unit) {
    val shopperId = shopper()
    if (shopperId == null) {
        respond(HttpStatusCode.NotFound)
    }
    else {
        block(shopperId)
    }
}

/** Answers with the cart, or with what went wrong */
private suspend fun RoutingCall.respondCart(result: Result<CartView, CartServiceError>) {
    result.mapBoth(
        success = { cart -> respond(cart.toApi(languages())) },
        failure = { error -> respondCartServiceError(error) }
    )
}

/** Answers with the checkout, or with what went wrong */
private suspend fun RoutingCall.respondCheckout(result: Result<CheckoutView, CheckoutServiceError>) {
    result.mapBoth(
        success = { checkout -> respond(checkout.toApi(languages())) },
        failure = { error -> respondCheckoutServiceError(error) }
    )
}

/** Answers with the status and body for [error] */
private suspend fun RoutingCall.respondCheckoutServiceError(error: CheckoutServiceError) {
    when (error) {
        is CheckoutServiceError.CartRefused ->
            respondCartError(error.error)
        is CheckoutServiceError.NoCart ->
            respond(HttpStatusCode.NotFound)
        is CheckoutServiceError.CheckoutRefused ->
            respondCheckoutError(error.error)
        // Another request is part way through starting one, so trying again gets it
        is CheckoutServiceError.CheckoutStarting ->
            respond(HttpStatusCode.Conflict, ApiError.CheckoutInProgress)
        is CheckoutServiceError.PaymentRefused ->
            respondPaymentError(error.error)
        is CheckoutServiceError.CartEmpty ->
            respond(HttpStatusCode.Conflict, ApiError.CartEmpty)
        is CheckoutServiceError.InsufficientStock ->
            respond(HttpStatusCode.Conflict, error.shortages.toApiError(languages()))
        // The checkout exists, but completing it conflicts with what's now in the catalog
        is CheckoutServiceError.ProductsNotFound ->
            respond(HttpStatusCode.Conflict, ApiError.ProductsNotFound(error.productIds.map { it.value }))
        // Only the sweeps and the webhook's handling return these, never a request
        is CheckoutServiceError.CheckoutExpiryFailed, is CheckoutServiceError.CompletionRecoveryFailed,
        is CheckoutServiceError.PaidCheckoutNotCompleting ->
            throw IllegalStateException("Background failure returned to a request: $error")
    }
}

/** Answers with the status and body for [error] */
private suspend fun RoutingCall.respondCheckoutError(error: CheckoutError) {
    when (error) {
        is CheckoutNotFound ->
            respond(HttpStatusCode.NotFound)
        is CheckoutCompleting ->
            respond(HttpStatusCode.Conflict, ApiError.CheckoutInProgress)
        is CheckoutClosed ->
            respond(HttpStatusCode.Conflict, error.status.toClosedError())
        // A conflict is handled again on the latest checkout, a new checkout has a new ID, and
        // only the sweep expires one
        is CheckoutVersionConflict, is CheckoutAlreadyExists, is CheckoutNotExpired ->
            throw IllegalStateException("A checkout request can't be refused this way: $error")
    }
}

/** Answers with the status and body for [error] */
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
        // The checkout captures the authorization that it has just made, once, and never refunds
        is AuthorizationNotFound, is AuthorizationClosed, is CaptureNotFound, is RefundExceedsCapture,
        is RefundRefused ->
            throw IllegalStateException("A checkout's payment can't be refused this way: $error")
    }
}

/** The error for a request to a checkout that's closed with this status */
private fun CheckoutStatus.toClosedError(): ApiError =
    when (this) {
        CheckoutStatus.Completed -> ApiError.CheckoutCompleted
        is CheckoutStatus.Ended -> when (reason) {
            EndReason.CANCELLED -> ApiError.CheckoutCancelled
            EndReason.EXPIRED -> ApiError.CheckoutExpired
            EndReason.CART_CHANGED -> ApiError.CartChanged
        }
        CheckoutStatus.Active, CheckoutStatus.Completing ->
            throw IllegalStateException("Checkout isn't closed: $this")
    }

/** Answers with the status and body for [error] */
private suspend fun RoutingCall.respondCartServiceError(error: CartServiceError) {
    when (error) {
        is CartServiceError.CartRefused ->
            respondCartError(error.error)
        is CartServiceError.NoCart ->
            respond(HttpStatusCode.NotFound)
        // Another request gave the shopper a cart first, so trying again gets that one
        is CartServiceError.ShopperRefused ->
            respondShopperError(error.error)
        is CartServiceError.ProductNotFound ->
            respond(HttpStatusCode.NotFound)
        is CartServiceError.ProductVersionNotFound ->
            respond(HttpStatusCode.BadRequest, ApiError.InvalidProductVersion)
        is CartServiceError.InsufficientStock ->
            respond(HttpStatusCode.Conflict, error.shortages.toApiError(languages()))
        is CartServiceError.ProductsNotFound ->
            respond(HttpStatusCode.Conflict, ApiError.ProductsNotFound(error.productIds.map { it.value }))
        is CartServiceError.CartExpiryFailed, is CartServiceError.ShopperLeaveFailed ->
            throw IllegalStateException("Background failure returned to a request: $error")
    }
}

/** Answers with the status and body for [error] */
private suspend fun RoutingCall.respondShopperError(error: ShopperError) {
    when (error) {
        is ShopperVersionConflict, is ShopperAlreadyExists ->
            respond(HttpStatusCode.Conflict, ApiError.CartChanged)
        // A new cart has a new random ID, a shopper who isn't found is made, only signing in moves
        // a cart or merges one, which the shop's routes don't, only the service has a shopper
        // leave, and making a cart starts a shopper who left afresh
        is SameCart, is ShopperNotFound, is CartNotWaiting, is ShopperRemoved, is ShopperSignedIn, is NotTheirCart ->
            throw IllegalStateException("A shopper can't refuse a new cart this way: $error")
    }
}

/** Answers with the status and body for [error] */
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
        is ProductVersionNotNewer ->
            respond(HttpStatusCode.Conflict, ApiError.ChangesAlreadyAcknowledged)
        // A new cart has a new random ID, only the sweep expires one, and only signing in moves
        // a cart or merges one
        is CartAlreadyExists, is CartNotExpired, is CartAlreadyOwned, is CartAlreadyMerged ->
            throw IllegalStateException("A cart request can't be refused this way: $error")
    }
}
