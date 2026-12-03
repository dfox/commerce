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
import io.dfox.commerce.service.backoffice.RecordService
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
import io.dfox.commerce.service.now
import kotlin.time.Instant
import kotlin.uuid.Uuid

/**
 * Reads an ID from the path. One that isn't a UUID fails the request with 400.
 *
 * @param name the path parameter
 * @param id makes the ID from its UUID
 * @return the ID
 */
internal fun <T> RoutingCall.pathId(name: String, id: (Uuid) -> T): T =
    id(pathParameters.getOrFail<Uuid>(name))

/**
 * Reads the languages that the client asked for, from `Accept-Language`.
 *
 * @return the languages, in order of preference, which is none if the header is missing or can't be read
 */
internal fun RoutingCall.languages(): List<Locale.LanguageRange> {
    val header = request.headers[HttpHeaders.AcceptLanguage] ?: return emptyList()
    return try {
        Locale.LanguageRange.parse(header)
    } catch (_: IllegalArgumentException) {
        emptyList()
    }
}

/**
 * Answers for the showcase that the `name` path parameter names, or with 404 for a name that no
 * showcase could have, since it can't be one that exists.
 *
 * @param respond answers for the showcase
 */
internal suspend fun RoutingCall.withShowcaseName(respond: suspend (ShowcaseName) -> Unit): Unit =
    ShowcaseName.of(pathParameters.getOrFail("name")).mapBoth(
        success = { name -> respond(name) },
        failure = { respond(HttpStatusCode.NotFound) }
    )

/**
 * Answers with a showcase, or with what went wrong.
 *
 * @param result what the service returned
 */
internal suspend fun RoutingCall.respondShowcase(result: Result<ShowcaseView, ShowcaseServiceError>) {
    result.mapBoth(
        success = { showcase -> respond(showcase.toApi(languages())) },
        failure = { error -> respondShowcaseServiceError(error) }
    )
}

/** Answers with the status and body for [error] */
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

/** Answers with the status and body for [error] */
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
 * Reads where the page asked for starts, from the `after` query parameter. One that can't be read
 * fails the request with 400, as a malformed ID does.
 *
 * @param cursor reads the place from the parameter, or gives null if it can't
 * @return the place, or null for the first page
 */
internal fun <C> RoutingCall.after(cursor: (String) -> C?): C? =
    request.queryParameters["after"]?.let { after -> cursor(after) ?: throw BadRequestException("Unreadable cursor: $after") }

/**
 * Reads what the `q` query parameter asks to find.
 *
 * @return the query, which is every product if there's no parameter, or its problems, which the route
 * answers with 400
 */
internal fun RoutingCall.productQuery(): Result<ProductQuery, ApiError.InvalidQuery> =
    ProductQuery.of(request.queryParameters["q"].orEmpty()).mapError { error ->
        ApiError.InvalidQuery(listOf(FieldInvalid("q", error)).toApi())
    }

/**
 * Reads the attribute values the `attribute` query parameters pick, each given as the attribute's
 * ID, a colon and the value, such as `attribute=<id>:Blue`.
 *
 * @return the filter, which picks nothing if there are no parameters, or the problems with one that
 * can't be read, which the route answers with 400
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

/**
 * Serves the API and the React app's pages.
 *
 * @param cartService for shoppers' carts
 * @param checkoutService for checking carts out
 * @param adminService for the admin's catalog, stock and reports
 * @param returnService for orders and their returns
 * @param deadLetterService for records that subscriptions gave up on
 * @param entityHistoryService for each entity's log
 * @param recordService for what a piece of work led to, and what was done for someone
 * @param photoService for products' photos
 * @param showcaseService for showcases
 * @param productFamilyService for families of products
 * @param eventFeed the domain's events, for the event log
 * @param sessionKey the secret that seals shoppers' and admins' session cookies
 * @param keycloak the realm that admins and shoppers sign in to
 * @param shopUrl the shop's address as a browser reaches it, such as `http://localhost:8080`, which
 * the realm sends browsers back to after signing in
 * @param clock the time sessions' expiries are judged by, which tests set
 */
fun Application.configureRouting(
    cartService: CartService,
    checkoutService: CheckoutService,
    adminService: AdminService,
    returnService: ReturnService,
    deadLetterService: DeadLetterService,
    entityHistoryService: EntityHistoryService,
    recordService: RecordService,
    photoService: PhotoService,
    showcaseService: ShowcaseService,
    productFamilyService: ProductFamilyService,
    eventFeed: DomainEventFeed,
    sessionKey: SessionKey,
    keycloak: Keycloak,
    shopUrl: String,
    clock: () -> Instant = ::now
) {
    install(SSE)
    configureSessions(sessionKey, clock)
    configureAdmins(keycloak)

    routing {
        actAsCaller()
        staticResources("/", "static")
        adminPages {
            staticResources("/admin", "static", index = "admin.html")
            staticResources("/admin/log", "static", index = "log.html")
            staticResources("/admin/events", "static", index = "events.html")
            staticResources("/admin/records", "static", index = "records.html")
        }

        shopRoutes(cartService, checkoutService, photoService, showcaseService)
        signInRoutes(keycloak, shopUrl, cartService)
        adminOnly {
            adminRoutes(
                adminService,
                photoService,
                showcaseService,
                productFamilyService,
                returnService,
                deadLetterService,
                entityHistoryService,
                recordService
            )
            eventRoutes(eventFeed)
        }
    }
}

/**
 * Maps the products that haven't enough stock for clients.
 *
 * @param languages the languages the client asked for, in order of preference
 * @return an [ApiError.InsufficientStock], with each product named in the first of [languages] it has
 */
internal fun List<ProductShortage>.toApiError(languages: List<Locale.LanguageRange>): ApiError =
    ApiError.InsufficientStock(
        map { shortage ->
            ApiError.Shortage(shortage.productId.value, shortage.translations.textFor(languages).name, shortage.available)
        }
    )
