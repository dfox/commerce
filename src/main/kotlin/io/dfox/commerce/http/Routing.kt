package io.dfox.commerce.http


import com.github.michaelbull.result.Result
import com.github.michaelbull.result.map
import com.github.michaelbull.result.mapBoth
import io.dfox.commerce.api.AddCartItem
import io.dfox.commerce.api.Cart
import io.dfox.commerce.api.UpdateCartItemQuantity
import io.dfox.commerce.api.toApi
import io.dfox.commerce.service.CartChanged
import io.dfox.commerce.service.CartNotFound
import io.dfox.commerce.service.CartService
import io.dfox.commerce.service.CartServiceError
import io.dfox.commerce.service.InvalidQuantity
import io.dfox.commerce.service.ItemNotInCart
import io.dfox.commerce.service.QuantityLimitExceeded
import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.http.content.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import io.ktor.server.util.*
import kotlin.uuid.Uuid


fun Application.configureRouting(cartService: CartService) {

    routing {
        staticResources("/", "static")

        get("/cart/{id}") {
            val id = call.pathParameters.getOrFail<Uuid>("id")

            call.respondCart(cartService.findCart(id).map { it.toApi() })
        }

        post("/cart/{id}/items") {
            val item = call.receive<AddCartItem>()
            val id = call.pathParameters.getOrFail<Uuid>("id")

            call.respondCart(
                cartService.addItem(id, item.productId, item.quantity).map { it.toApi() }
            )
        }

        patch("/cart/{id}/items/{productId}") {
            val quantity = call.receive<UpdateCartItemQuantity>().quantity
            val id = call.pathParameters.getOrFail<Uuid>("id")
            val productId = call.pathParameters.getOrFail<Uuid>("productId")

            call.respondCart(
                cartService.changeItemQuantity(id, productId, quantity).map { it.toApi() }
            )
        }

        delete("/cart/{id}/items/{productId}") {
            val id = call.pathParameters.getOrFail<Uuid>("id")
            val productId = call.pathParameters.getOrFail<Uuid>("productId")

            call.respondCart(cartService.removeItem(id, productId).map { it.toApi() })
        }
    }
}

private suspend fun RoutingCall.respondCart(result: Result<Cart, CartServiceError>) {
    result.mapBoth(
        success = { cart -> respond(cart) },
        failure = { error -> respondCartServiceError(error) }
    )
}

private suspend fun RoutingCall.respondCartServiceError(error: CartServiceError) {
    when (error) {
        is InvalidQuantity ->
            respondText("Invalid quantity: ${error.quantity}", status = HttpStatusCode.BadRequest)
        is QuantityLimitExceeded ->
            respondText(
                "Quantity too large: ${error.existingQuantity} + ${error.requestedQuantity}",
                status = HttpStatusCode.BadRequest
            )
        is CartNotFound, is ItemNotInCart ->
            respond(HttpStatusCode.NotFound)
        is CartChanged ->
            respondText("Cart has changed", status = HttpStatusCode.Conflict)
    }
}
