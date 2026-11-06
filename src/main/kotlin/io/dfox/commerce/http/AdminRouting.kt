package io.dfox.commerce.http

import com.github.michaelbull.result.Result
import com.github.michaelbull.result.mapBoth
import io.dfox.commerce.api.ApiError
import io.dfox.commerce.api.ChangeStock
import io.dfox.commerce.api.CreateProduct
import io.dfox.commerce.api.UpdateProduct
import io.dfox.commerce.api.toApi
import io.dfox.commerce.service.AdminService
import io.dfox.commerce.service.AdminServiceError
import io.dfox.commerce.service.DuplicateSku
import io.dfox.commerce.service.InsufficientStock
import io.dfox.commerce.service.InvalidProduct
import io.dfox.commerce.service.InvalidQuantity
import io.dfox.commerce.service.ProductChanged
import io.dfox.commerce.service.ProductNotFound
import io.dfox.commerce.service.ProductWithStock
import io.dfox.commerce.service.StockLimitExceeded
import io.ktor.http.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import io.ktor.server.util.*
import kotlin.uuid.Uuid

/** Every route that changes the catalogue or stock, in one place for when authentication is added */
fun Route.adminRoutes(adminService: AdminService) {
    route("/admin/products") {
        get {
            call.respond(adminService.findProducts().map { it.toApi() })
        }

        post {
            val product = call.receive<CreateProduct>()

            call.respondProduct(
                adminService.createProduct(
                    product.sku,
                    product.name,
                    product.description,
                    product.priceAmount
                ),
                HttpStatusCode.Created
            )
        }

        put("/{id}") {
            val product = call.receive<UpdateProduct>()
            val id = call.pathParameters.getOrFail<Uuid>("id")

            call.respondProduct(
                adminService.updateProduct(
                    id,
                    product.version,
                    product.name,
                    product.description,
                    product.priceAmount
                )
            )
        }

        post("/{id}/stock/receive") {
            val quantity = call.receive<ChangeStock>().quantity
            val id = call.pathParameters.getOrFail<Uuid>("id")

            call.respondProduct(adminService.receiveStock(id, quantity))
        }

        post("/{id}/stock/remove") {
            val quantity = call.receive<ChangeStock>().quantity
            val id = call.pathParameters.getOrFail<Uuid>("id")

            call.respondProduct(adminService.removeStock(id, quantity))
        }
    }
}

private suspend fun RoutingCall.respondProduct(
    result: Result<ProductWithStock, AdminServiceError>,
    status: HttpStatusCode = HttpStatusCode.OK
) {
    result.mapBoth(
        success = { product -> respond(status, product.toApi()) },
        failure = { error -> respondAdminServiceError(error) }
    )
}

private suspend fun RoutingCall.respondAdminServiceError(error: AdminServiceError) {
    publishServiceError(error)
    when (error) {
        is ProductNotFound ->
            respond(HttpStatusCode.NotFound)
        is InvalidProduct ->
            respond(HttpStatusCode.BadRequest, ApiError.InvalidProduct(error.problems.map { it.name }))
        is InvalidQuantity ->
            respond(HttpStatusCode.BadRequest, ApiError.InvalidQuantity(error.quantity))
        is StockLimitExceeded ->
            respond(HttpStatusCode.BadRequest, ApiError.StockLimitExceeded(error.onHand, error.received))
        is DuplicateSku ->
            respond(HttpStatusCode.Conflict, ApiError.DuplicateSku(error.sku))
        is ProductChanged ->
            respond(HttpStatusCode.Conflict, ApiError.ProductChanged)
        is InsufficientStock ->
            respond(HttpStatusCode.Conflict, error.toApiError())
    }
}
