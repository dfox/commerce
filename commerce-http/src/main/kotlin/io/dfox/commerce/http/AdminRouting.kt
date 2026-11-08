package io.dfox.commerce.http

import io.dfox.commerce.domain.product.ProductId
import com.github.michaelbull.result.Result
import com.github.michaelbull.result.mapBoth
import io.dfox.commerce.api.ApiError
import io.dfox.commerce.api.ChangeStock
import io.dfox.commerce.api.CreateProduct
import io.dfox.commerce.api.Revenue
import io.dfox.commerce.api.UpdateProduct
import io.dfox.commerce.api.toApi
import io.dfox.commerce.api.toInput
import io.dfox.commerce.domain.Money
import io.dfox.commerce.service.admin.AdminService
import io.dfox.commerce.service.admin.AdminServiceError
import io.dfox.commerce.service.admin.ProductWithStock
import io.ktor.http.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import io.ktor.server.sse.*
import io.ktor.server.util.*
import io.ktor.sse.*
import kotlinx.coroutines.flow.Flow
import kotlin.time.Duration.Companion.seconds
import kotlin.uuid.Uuid

/** Every route that changes the catalogue or stock, in one place for when authentication is added */
fun Route.adminRoutes(
    adminService: AdminService,
    revenue: Flow<Money>
) {
    // Each message is the whole total, so a slow client skipping one still ends up correct
    sse("/admin/revenue") {
        heartbeat {
            period = 15.seconds
            event = ServerSentEvent(comments = "heartbeat")
        }

        revenue.collect { total ->
            send(ServerSentEvent(data = commerceObjectMapper.writeValueAsString(Revenue(total.toApi()))))
        }
    }

    get("/admin/orders") {
        call.respond(adminService.findOrders().map { it.toApi(call.languages()) })
    }

    route("/admin/products") {
        get {
            val languages = call.languages()

            call.respond(adminService.findProducts().map { it.toApi(languages) }.sortedByName(languages) { it.name })
        }

        post {
            val product = call.receive<CreateProduct>()

            call.respondProduct(
                adminService.createProduct(
                    product.sku,
                    product.translations.toInput(),
                    product.price
                ),
                HttpStatusCode.Created
            )
        }

        put("/{id}") {
            val product = call.receive<UpdateProduct>()
            val id = ProductId(call.pathParameters.getOrFail<Uuid>("id"))

            call.respondProduct(
                adminService.updateProduct(
                    id,
                    product.version,
                    product.translations.toInput(),
                    product.price
                )
            )
        }

        post("/{id}/stock/receive") {
            val quantity = call.receive<ChangeStock>().quantity
            val id = ProductId(call.pathParameters.getOrFail<Uuid>("id"))

            call.respondProduct(adminService.receiveStock(id, quantity))
        }

        post("/{id}/stock/remove") {
            val quantity = call.receive<ChangeStock>().quantity
            val id = ProductId(call.pathParameters.getOrFail<Uuid>("id"))

            call.respondProduct(adminService.removeStock(id, quantity))
        }
    }
}

private suspend fun RoutingCall.respondProduct(
    result: Result<ProductWithStock, AdminServiceError>,
    status: HttpStatusCode = HttpStatusCode.OK
) {
    result.mapBoth(
        success = { product -> respond(status, product.toApi(languages())) },
        failure = { error -> respondAdminServiceError(error) }
    )
}

private suspend fun RoutingCall.respondAdminServiceError(error: AdminServiceError) {
    when (error) {
        is AdminServiceError.ProductNotFound ->
            respond(HttpStatusCode.NotFound)
        is AdminServiceError.InvalidProduct ->
            respond(HttpStatusCode.BadRequest, ApiError.InvalidProduct(error.errors.toApi()))
        is AdminServiceError.InvalidQuantity ->
            respond(HttpStatusCode.BadRequest, ApiError.InvalidQuantity(error.quantity))
        is AdminServiceError.StockLimitExceeded ->
            respond(HttpStatusCode.BadRequest, ApiError.StockLimitExceeded(error.onHand, error.received))
        is AdminServiceError.DuplicateSku ->
            respond(HttpStatusCode.Conflict, ApiError.DuplicateSku(error.sku.value))
        is AdminServiceError.ProductChanged ->
            respond(HttpStatusCode.Conflict, ApiError.ProductChanged)
        is AdminServiceError.InsufficientStock ->
            respond(HttpStatusCode.Conflict, error.shortages.toApiError(languages()))
    }
}
