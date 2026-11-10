package io.dfox.commerce.http

import io.dfox.commerce.service.DomainEventFeed
import io.dfox.commerce.api.ApiError
import io.dfox.commerce.domain.catalog.published.ProductTranslations
import io.dfox.commerce.domain.Money
import io.dfox.commerce.service.backoffice.AdminService
import io.dfox.commerce.service.sales.order.ReturnService
import io.dfox.commerce.service.sales.cart.CartService
import io.dfox.commerce.service.sales.checkout.CheckoutService
import io.dfox.commerce.service.ProductShortage
import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.http.content.*
import io.ktor.server.routing.*
import io.ktor.server.sse.*
import io.ktor.server.util.*
import kotlinx.coroutines.flow.Flow
import java.text.Collator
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

/** Sorted for the language that the names are in, where accented letters have their own rules */
internal fun <T> List<T>.sortedByName(languages: List<Locale.LanguageRange>, name: (T) -> String): List<T> {
    val locale = languages.firstOrNull()?.let { Locale.forLanguageTag(it.range) } ?: ProductTranslations.DEFAULT_LOCALE
    return sortedWith(compareBy(Collator.getInstance(locale), name))
}

fun Application.configureRouting(
    cartService: CartService,
    checkoutService: CheckoutService,
    adminService: AdminService,
    returnService: ReturnService,
    eventFeed: DomainEventFeed,
    revenue: Flow<Money>
) {
    install(SSE)

    routing {
        staticResources("/", "static")
        staticResources("/admin", "static", index = "admin.html")

        shopRoutes(cartService, checkoutService)
        adminRoutes(adminService, returnService, revenue)
        eventRoutes(eventFeed)
    }
}

internal fun List<ProductShortage>.toApiError(languages: List<Locale.LanguageRange>): ApiError =
    ApiError.InsufficientStock(
        map { shortage ->
            ApiError.Shortage(shortage.productId.value, shortage.translations.textFor(languages).name, shortage.available)
        }
    )
