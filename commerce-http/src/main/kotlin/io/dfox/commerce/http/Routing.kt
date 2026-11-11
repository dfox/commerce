package io.dfox.commerce.http

import io.dfox.commerce.service.DomainEventFeed
import io.dfox.commerce.api.ApiError
import io.dfox.commerce.service.backoffice.AdminService
import io.dfox.commerce.service.backoffice.DeadLetterService
import io.dfox.commerce.service.sales.order.ReturnService
import io.dfox.commerce.service.sales.cart.CartService
import io.dfox.commerce.service.sales.checkout.CheckoutService
import io.dfox.commerce.service.ProductShortage
import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.http.content.*
import io.ktor.server.routing.*
import io.ktor.server.sse.*
import io.ktor.server.util.*
import java.util.Locale
import kotlin.uuid.Uuid

/** The path parameter [name] as an ID made by [id]. One that isn't a UUID fails the request with 400. */
internal fun <T> RoutingCall.pathId(name: String, id: (Uuid) -> T): T =
    id(pathParameters.getOrFail<Uuid>(name))

/** The languages that the client asked for. A header that can't be read asks for nothing. */
internal fun RoutingCall.languages(): List<Locale.LanguageRange> {
    val header = request.headers[HttpHeaders.AcceptLanguage] ?: return emptyList()
    return try {
        Locale.LanguageRange.parse(header)
    } catch (_: IllegalArgumentException) {
        emptyList()
    }
}

/**
 * Where the page asked for starts, from the `after` query parameter read by [cursor], or null for
 * the first page. One that can't be read fails the request with 400, as a malformed ID does.
 */
internal fun <C> RoutingCall.after(cursor: (String) -> C?): C? =
    request.queryParameters["after"]?.let { after -> cursor(after) ?: throw BadRequestException("Unreadable cursor: $after") }

fun Application.configureRouting(
    cartService: CartService,
    checkoutService: CheckoutService,
    adminService: AdminService,
    returnService: ReturnService,
    deadLetterService: DeadLetterService,
    eventFeed: DomainEventFeed
) {
    install(SSE)

    routing {
        staticResources("/", "static")
        staticResources("/admin", "static", index = "admin.html")

        shopRoutes(cartService, checkoutService)
        adminRoutes(adminService, returnService, deadLetterService)
        eventRoutes(eventFeed)
    }
}

internal fun List<ProductShortage>.toApiError(languages: List<Locale.LanguageRange>): ApiError =
    ApiError.InsufficientStock(
        map { shortage ->
            ApiError.Shortage(shortage.productId.value, shortage.translations.textFor(languages).name, shortage.available)
        }
    )
