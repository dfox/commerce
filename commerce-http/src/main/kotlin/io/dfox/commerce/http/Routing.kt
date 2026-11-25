package io.dfox.commerce.http

import io.dfox.commerce.service.catalog.photo.PhotoService
import io.dfox.commerce.service.catalog.family.ProductFamilyService
import io.dfox.commerce.service.catalog.showcase.ShowcaseService
import io.dfox.commerce.service.catalog.showcase.ShowcaseServiceError
import io.dfox.commerce.service.catalog.showcase.ShowcaseView
import io.dfox.commerce.domain.catalog.showcase.DuplicateShowcaseName
import io.dfox.commerce.domain.catalog.showcase.ProductAlreadyShown
import io.dfox.commerce.domain.catalog.showcase.ProductNotShown
import io.dfox.commerce.domain.catalog.showcase.ShowcaseAlreadyExists
import io.dfox.commerce.domain.catalog.showcase.ShowcaseError
import io.dfox.commerce.domain.catalog.showcase.ShowcaseFull
import io.dfox.commerce.domain.catalog.showcase.ShowcaseName
import io.dfox.commerce.domain.catalog.showcase.ShowcaseOrderMismatch
import io.dfox.commerce.domain.catalog.showcase.ShowcaseVersionConflict
import com.github.michaelbull.result.mapBoth
import io.ktor.server.response.*
import io.dfox.commerce.domain.catalog.showcase.ShowcaseNotFound as RepositoryShowcaseNotFound
import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Result
import com.github.michaelbull.result.mapError
import io.dfox.commerce.validation.FieldInvalid
import io.dfox.commerce.service.catalog.search.ProductQuery
import io.dfox.commerce.service.catalog.search.ProductFilter
import io.dfox.commerce.domain.catalog.attribute.AttributeId
import io.dfox.commerce.validation.ValidationErrors
import com.github.michaelbull.result.get
import com.github.michaelbull.result.getError
import com.github.michaelbull.result.map
import io.dfox.commerce.api.toApi
import io.dfox.commerce.service.DomainEventFeed
import io.dfox.commerce.api.ApiError
import io.dfox.commerce.service.backoffice.AdminService
import io.dfox.commerce.service.backoffice.DeadLetterService
import io.dfox.commerce.service.backoffice.EntityHistoryService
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
 * Answers with [respond] for the showcase that the `name` path parameter names, or with 404 for a
 * name that no showcase could have, since it can't be one that exists
 */
internal suspend fun RoutingCall.withShowcaseName(respond: suspend (ShowcaseName) -> Unit) =
    ShowcaseName.of(pathParameters.getOrFail("name")).mapBoth(
        success = { name -> respond(name) },
        failure = { respond(HttpStatusCode.NotFound) }
    )

internal suspend fun RoutingCall.respondShowcase(result: Result<ShowcaseView, ShowcaseServiceError>) {
    result.mapBoth(
        success = { showcase -> respond(showcase.toApi(languages())) },
        failure = { error -> respondShowcaseServiceError(error) }
    )
}

private suspend fun RoutingCall.respondShowcaseServiceError(error: ShowcaseServiceError) {
    when (error) {
        is ShowcaseServiceError.ShowcaseNotFound ->
            respond(HttpStatusCode.NotFound)
        // Products are never deleted, so one that isn't found never existed
        is ShowcaseServiceError.ProductNotFound ->
            respond(HttpStatusCode.BadRequest, ApiError.ProductNotFound(error.productId.value))
        is ShowcaseServiceError.ShowcaseRefused ->
            respondShowcaseError(error.error)
    }
}

private suspend fun RoutingCall.respondShowcaseError(error: ShowcaseError) {
    when (error) {
        is ShowcaseVersionConflict ->
            respond(HttpStatusCode.Conflict, ApiError.ShowcaseChanged)
        is ProductAlreadyShown ->
            respond(HttpStatusCode.Conflict, ApiError.ProductAlreadyShown)
        is ShowcaseFull ->
            respond(HttpStatusCode.Conflict, ApiError.ShowcaseFull(error.maxProducts))
        is ProductNotShown ->
            respond(HttpStatusCode.Conflict, ApiError.ProductNotShown)
        // The version was checked first, so an order that doesn't match the products was never one
        is ShowcaseOrderMismatch ->
            respond(HttpStatusCode.BadRequest, ApiError.InvalidShowcaseOrder)
        // The service only changes a showcase it found, and showcases are never deleted
        is ShowcaseAlreadyExists, is RepositoryShowcaseNotFound, is DuplicateShowcaseName ->
            throw IllegalStateException("Only creating a showcase can be refused this way: $error")
    }
}

/**
 * Where the page asked for starts, from the `after` query parameter read by [cursor], or null for
 * the first page. One that can't be read fails the request with 400, as a malformed ID does.
 */
internal fun <C> RoutingCall.after(cursor: (String) -> C?): C? =
    request.queryParameters["after"]?.let { after -> cursor(after) ?: throw BadRequestException("Unreadable cursor: $after") }

/**
 * What the `q` query parameter asks to find, or every product if there's none. One that can't be
 * a query gives its problems, which the route answers with 400.
 */
internal fun RoutingCall.productQuery(): Result<ProductQuery, ApiError.InvalidQuery> =
    ProductQuery.of(request.queryParameters["q"].orEmpty()).mapError { error ->
        ApiError.InvalidQuery(listOf(FieldInvalid("q", error)).toApi())
    }

/**
 * The attribute values the `attribute` query parameters pick, each given as the attribute's ID, a
 * colon and the value, such as `attribute=<id>:Blue`, or nothing picked if there are none. One that
 * can't be read gives its problems, which the route answers with 400.
 */
internal fun RoutingCall.productFilter(): Result<ProductFilter, ApiError.InvalidQuery> {
    val picked = request.queryParameters.getAll("attribute").orEmpty().map { parameter ->
        val (id, value) = parameter.split(':', limit = 2).let { it.first() to it.getOrElse(1) { "" } }
        AttributeId.of(id).map { attributeId -> attributeId to value }
    }
    val problems = picked.mapNotNull { it.getError() }.map { error -> FieldInvalid("attribute", error) }
    if (problems.isNotEmpty()) {
        return Err(ApiError.InvalidQuery(problems.toApi()))
    }
    val values = picked.mapNotNull { it.get() }.groupBy({ it.first }, { it.second })
    return ProductFilter.of(values).mapError { errors ->
        ApiError.InvalidQuery(listOf(FieldInvalid("attribute", ValidationErrors(errors))).toApi())
    }
}

fun Application.configureRouting(
    cartService: CartService,
    checkoutService: CheckoutService,
    adminService: AdminService,
    returnService: ReturnService,
    deadLetterService: DeadLetterService,
    entityHistoryService: EntityHistoryService,
    photoService: PhotoService,
    showcaseService: ShowcaseService,
    productFamilyService: ProductFamilyService,
    eventFeed: DomainEventFeed
) {
    install(SSE)

    routing {
        staticResources("/", "static")
        staticResources("/admin", "static", index = "admin.html")
        staticResources("/admin/log", "static", index = "log.html")
        staticResources("/admin/events", "static", index = "events.html")

        shopRoutes(cartService, checkoutService, photoService, showcaseService)
        adminRoutes(adminService, photoService, showcaseService, productFamilyService, returnService, deadLetterService, entityHistoryService)
        eventRoutes(eventFeed)
    }
}

internal fun List<ProductShortage>.toApiError(languages: List<Locale.LanguageRange>): ApiError =
    ApiError.InsufficientStock(
        map { shortage ->
            ApiError.Shortage(shortage.productId.value, shortage.translations.textFor(languages).name, shortage.available)
        }
    )
