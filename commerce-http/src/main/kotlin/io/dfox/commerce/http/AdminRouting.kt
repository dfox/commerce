package io.dfox.commerce.http

import io.dfox.commerce.domain.catalog.family.DuplicateVariant
import io.dfox.commerce.domain.catalog.family.InvalidProductFamilyAttributes
import io.dfox.commerce.domain.catalog.family.InvalidProductFamilyText
import io.dfox.commerce.domain.catalog.family.ProductAlreadyInFamily
import io.dfox.commerce.domain.catalog.family.ProductFamilyAlreadyExists
import io.dfox.commerce.domain.catalog.family.ProductFamilyError
import io.dfox.commerce.domain.catalog.family.ProductFamilyFull
import io.dfox.commerce.domain.catalog.family.ProductFamilyNotFound
import io.dfox.commerce.domain.catalog.family.ProductFamilyVersionConflict
import io.dfox.commerce.domain.catalog.family.ProductNotInFamily
import io.dfox.commerce.domain.catalog.family.VariantAttributesMismatch
import io.dfox.commerce.domain.catalog.family.VariantValuesMissing
import io.dfox.commerce.service.catalog.family.ProductFamilyService
import io.dfox.commerce.service.catalog.family.ProductFamilyServiceError
import io.dfox.commerce.service.catalog.family.ProductFamilyView
import io.dfox.commerce.api.AddFamilyProduct
import io.dfox.commerce.api.AddFamilyVariant
import io.dfox.commerce.api.ChangeFamilyAttributes
import io.dfox.commerce.api.CreateFamily
import io.dfox.commerce.api.UpdateFamilyText
import io.dfox.commerce.api.toValues
import io.dfox.commerce.validation.FieldInvalid
import io.dfox.commerce.domain.catalog.family.ProductFamilyId
import io.dfox.commerce.domain.catalog.showcase.ShowcaseId
import io.dfox.commerce.api.AddShowcaseProduct
import io.dfox.commerce.api.RemoveShowcaseProduct
import io.dfox.commerce.api.ReorderShowcase
import io.dfox.commerce.service.catalog.showcase.ShowcaseService
import io.dfox.commerce.api.SearchRebuild
import io.dfox.commerce.api.CreateAttribute
import io.dfox.commerce.api.RenameAttribute
import io.dfox.commerce.api.attributeCursor
import io.dfox.commerce.domain.catalog.attribute.AttributeAlreadyExists
import io.dfox.commerce.domain.catalog.attribute.AttributeCursor
import io.dfox.commerce.domain.catalog.attribute.AttributeError
import io.dfox.commerce.domain.catalog.attribute.AttributeId
import io.dfox.commerce.domain.catalog.attribute.AttributeNotFound
import io.dfox.commerce.domain.catalog.attribute.AttributeVersionConflict
import io.dfox.commerce.domain.catalog.attribute.Attribute as DomainAttribute
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.inventory.ActiveReservationExists
import io.dfox.commerce.domain.inventory.InsufficientStock
import io.dfox.commerce.domain.inventory.InvalidStockQuantity
import io.dfox.commerce.domain.inventory.InventoryError
import io.dfox.commerce.domain.inventory.ReservationAlreadyExists
import io.dfox.commerce.domain.inventory.ReservationVersionConflict
import io.dfox.commerce.domain.inventory.ReservationClosed
import io.dfox.commerce.domain.inventory.ReservationBeingBought
import io.dfox.commerce.domain.inventory.ReservationNotFound
import io.dfox.commerce.domain.inventory.StockAlreadyReturned
import io.dfox.commerce.domain.inventory.StockLimitExceeded
import io.dfox.commerce.domain.sales.order.InvalidReturnQuantity
import io.dfox.commerce.domain.sales.order.NothingToReturn
import io.dfox.commerce.domain.sales.order.OrderAlreadyExists
import io.dfox.commerce.domain.sales.order.OrderCursor
import io.dfox.commerce.domain.sales.order.OrderError
import io.dfox.commerce.domain.sales.published.OrderId
import io.dfox.commerce.domain.sales.order.OrderNotFound
import io.dfox.commerce.domain.sales.order.OrderVersionConflict
import io.dfox.commerce.domain.sales.order.ProductNotInOrder
import io.dfox.commerce.domain.sales.order.ReturnAlreadyStarted
import io.dfox.commerce.domain.sales.order.ReturnExceedsPurchase
import io.dfox.commerce.domain.sales.order.ReturnRequestReused
import io.dfox.commerce.domain.sales.order.ReturnNotFound
import io.dfox.commerce.domain.sales.order.UnexpectedReturnStatus
import io.dfox.commerce.domain.catalog.product.DuplicateSku
import io.dfox.commerce.service.catalog.search.ProductCursor
import io.dfox.commerce.service.catalog.search.SortLanguage
import io.dfox.commerce.domain.catalog.product.ProductAlreadyExists
import io.dfox.commerce.domain.catalog.product.ProductError
import io.dfox.commerce.domain.catalog.product.ProductInAnotherFamily
import io.dfox.commerce.domain.catalog.product.ProductNotFound
import io.dfox.commerce.domain.catalog.product.ProductVersionConflict
import io.dfox.commerce.domain.catalog.product.PhotoAlreadyAdded
import io.dfox.commerce.domain.catalog.product.PhotoLimitReached
import io.dfox.commerce.domain.catalog.product.PhotoNotOnProduct
import io.dfox.commerce.domain.catalog.product.PhotoOrderMismatch
import io.dfox.commerce.domain.catalog.photo.Photo
import io.dfox.commerce.domain.catalog.published.PhotoId
import io.dfox.commerce.domain.catalog.photo.PhotoTooLarge
import io.dfox.commerce.domain.catalog.photo.UnsupportedPhotoType
import io.dfox.commerce.api.AddProductPhoto
import io.dfox.commerce.api.RemoveProductPhoto
import io.dfox.commerce.api.ReorderProductPhotos
import io.dfox.commerce.api.UploadedPhoto
import io.dfox.commerce.service.catalog.photo.PhotoService
import io.dfox.commerce.service.catalog.photo.PhotoServiceError
import io.ktor.utils.io.readBuffer
import kotlinx.io.readByteArray
import io.dfox.commerce.domain.operations.deadletter.DeadLetterAlreadyExists
import io.dfox.commerce.domain.operations.deadletter.DeadLetterClosed
import io.dfox.commerce.domain.operations.deadletter.DeadLetterCursor
import io.dfox.commerce.domain.operations.deadletter.DeadLetterError
import io.dfox.commerce.domain.operations.deadletter.DeadLetterId
import io.dfox.commerce.domain.operations.deadletter.DeadLetterNotFound
import io.dfox.commerce.domain.operations.deadletter.DeadLetterVersionConflict
import io.dfox.commerce.domain.operations.deadletter.EarlierDeadLetterWaiting
import io.dfox.commerce.domain.operations.deadletter.DeadLetter
import com.github.michaelbull.result.Result
import com.github.michaelbull.result.map
import com.github.michaelbull.result.mapBoth
import io.dfox.commerce.api.ApiError
import io.dfox.commerce.api.ChangeStock
import io.dfox.commerce.api.CreateProduct
import io.dfox.commerce.api.DismissDeadLetter
import io.dfox.commerce.api.deadLetterCursor
import io.dfox.commerce.api.StartReturn
import io.dfox.commerce.api.toQuantities
import io.dfox.commerce.api.Revenue
import io.dfox.commerce.api.UpdateProduct
import io.dfox.commerce.api.orderCursor
import io.dfox.commerce.api.productCursor
import io.dfox.commerce.api.productHistoryCursor
import io.dfox.commerce.api.productSalesCursor
import io.dfox.commerce.api.recordCursor
import io.dfox.commerce.api.toApi
import io.dfox.commerce.api.toInput
import io.dfox.commerce.service.Actor
import io.dfox.commerce.service.backoffice.AdminService
import io.dfox.commerce.service.backoffice.EntityEvent
import io.dfox.commerce.service.backoffice.AdminServiceError
import io.dfox.commerce.service.backoffice.AdminProductView
import io.dfox.commerce.service.backoffice.ProductHistoryCursor
import io.dfox.commerce.service.backoffice.DeadLetterService
import io.dfox.commerce.service.backoffice.DeadLetterServiceError
import io.dfox.commerce.service.reporting.ProductSalesCursor
import io.dfox.commerce.service.sales.order.ReturnService
import io.dfox.commerce.service.sales.order.ReturnServiceError
import io.dfox.commerce.api.entityHistoryCursor
import io.dfox.commerce.domain.inventory.published.ReservationId
import io.dfox.commerce.domain.sales.cart.CartId
import io.dfox.commerce.domain.sales.published.CheckoutId
import io.dfox.commerce.service.backoffice.EntityHistoryCursor
import io.dfox.commerce.service.backoffice.EntityHistoryService
import io.dfox.commerce.service.backoffice.RecordCursor
import io.dfox.commerce.service.backoffice.RecordService
import io.dfox.commerce.service.backoffice.EntityHistoryServiceError
import io.dfox.commerce.service.backoffice.EntityRef
import io.ktor.server.plugins.BadRequestException
import kotlin.uuid.Uuid
import io.ktor.http.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import io.ktor.server.sse.*
import io.ktor.server.util.*
import io.ktor.sse.*
import kotlin.time.Duration.Companion.seconds

/**
 * Serves every route of the admin page, which [configureRouting] serves only to admins.
 *
 * @param adminService for the catalog, stock and reports
 * @param photoService for products' photos
 * @param showcaseService for showcases
 * @param productFamilyService for families of products
 * @param returnService for orders and their returns
 * @param deadLetterService for records that subscriptions gave up on
 * @param entityHistoryService for each entity's log
 * @param recordService for what a piece of work led to, and what was done for someone
 */
fun Route.adminRoutes(
    adminService: AdminService,
    photoService: PhotoService,
    showcaseService: ShowcaseService,
    productFamilyService: ProductFamilyService,
    returnService: ReturnService,
    deadLetterService: DeadLetterService,
    entityHistoryService: EntityHistoryService,
    recordService: RecordService
) {
    // Each message is the whole total, so a slow client skipping one still ends up correct
    sse("/admin/revenue") {
        heartbeat {
            period = 15.seconds
            event = ServerSentEvent(comments = "heartbeat")
        }

        adminService.followRevenue().collect { total ->
            send(ServerSentEvent(data = commerceObjectMapper.writeValueAsString(Revenue(total.toApi()))))
        }
    }

    get("/admin/orders") {
        val languages = call.languages()
        val orders = adminService.findOrders(call.after(::orderCursor))

        call.respond(orders.toApi(OrderCursor::toApi) { it.toApi(languages) })
    }

    post("/admin/orders/{id}/returns") {
        val request = call.receive<StartReturn>()
        val id = call.pathId("id", ::OrderId)

        returnService.startReturn(id, request.requestId, request.toQuantities()).mapBoth(
            success = { order -> call.respond(HttpStatusCode.Created, order.toApi(call.languages())) },
            failure = { error -> call.respondReturnServiceError(error) }
        )
    }

    get("/admin/subscriptions") {
        call.respond(adminService.findMessaging().toApi())
    }

    post("/admin/subscriptions/{name}/replay") {
        val name = call.pathParameters.getOrFail("name")

        call.respond(deadLetterService.replayWaiting(name).toApi())
    }

    get("/admin/dead-letters") {
        val deadLetters = deadLetterService.findWaiting(call.after(::deadLetterCursor))

        call.respond(deadLetters.toApi(DeadLetterCursor::toApi) { it.toApi() })
    }

    post("/admin/dead-letters/{id}/replay") {
        val id = call.pathId("id", ::DeadLetterId)

        call.respondDeadLetter(deadLetterService.replay(id))
    }

    post("/admin/dead-letters/{id}/dismiss") {
        val reason = call.receive<DismissDeadLetter>().reason
        val id = call.pathId("id", ::DeadLetterId)

        call.respondDeadLetter(deadLetterService.dismiss(id, reason))
    }

    get("/admin/sales") {
        val languages = call.languages()
        val sales = adminService.findSales(call.after(::productSalesCursor))

        call.respond(sales.toApi(ProductSalesCursor::toApi) { it.toApi(languages) })
    }

    get("/admin/sales/summary") {
        call.respond(adminService.findSalesSummary().toApi())
    }

    post("/admin/sales/rebuild") {
        call.respond(adminService.rebuildSales().toApi())
    }

    post("/admin/search/rebuild") {
        call.respond(SearchRebuild(products = adminService.rebuildSearch()))
    }

    route("/admin/attributes") {
        get {
            val languages = call.languages()
            val attributes = adminService.findAttributes(call.after(::attributeCursor))

            call.respond(attributes.toApi(AttributeCursor::toApi) { it.toApi(languages) })
        }

        post {
            val attribute = call.receive<CreateAttribute>()

            call.respondAttribute(adminService.createAttribute(attribute.names), HttpStatusCode.Created)
        }

        put("/{id}") {
            val attribute = call.receive<RenameAttribute>()
            val id = call.pathId("id", ::AttributeId)

            call.respondAttribute(adminService.renameAttribute(id, attribute.version, attribute.names))
        }
    }

    post("/admin/photos") {
        // No further than a photo can be, so a huge upload can't fill the server's memory
        val bytes = call.receiveChannel().readBuffer(Photo.MAX_SIZE + 1L).readByteArray()

        photoService.upload(bytes).mapBoth(
            success = { id -> call.respond(HttpStatusCode.Created, UploadedPhoto(id.value)) },
            failure = { error -> call.respondPhotoServiceError(error) }
        )
    }

    route("/admin/products") {
        get {
            val languages = call.languages()

            call.productQuery().map { query ->
                adminService.findProducts(SortLanguage.of(languages), query, call.after(::productCursor))
            }.mapBoth(
                success = { products -> call.respond(products.toApi(ProductCursor::toApi) { it.toApi(languages) }) },
                failure = { error -> call.respond(HttpStatusCode.BadRequest, error) }
            )
        }

        post {
            val product = call.receive<CreateProduct>()

            call.respondProduct(
                adminService.createProduct(
                    product.sku,
                    texts = product.translations.toInput(),
                    attributes = product.attributes.toInput(),
                    price = product.price
                ),
                HttpStatusCode.Created
            )
        }

        get("/{id}") {
            val id = call.pathId("id", ::ProductId)

            call.respondProduct(adminService.findProduct(id))
        }

        get("/{id}/history") {
            val id = call.pathId("id", ::ProductId)
            val languages = call.languages()

            adminService.findProductHistory(id, call.after(::productHistoryCursor)).mapBoth(
                success = { versions -> call.respond(versions.toApi(ProductHistoryCursor::toApi) { it.toApi(languages) }) },
                failure = { error -> call.respondAdminServiceError(error) }
            )
        }

        put("/{id}") {
            val product = call.receive<UpdateProduct>()
            val id = call.pathId("id", ::ProductId)

            call.respondProduct(
                adminService.updateProduct(
                    id,
                    version = product.version,
                    texts = product.translations.toInput(),
                    attributes = product.attributes.toInput(),
                    price = product.price
                )
            )
        }

        post("/{id}/photos") {
            val photo = call.receive<AddProductPhoto>()
            val id = call.pathId("id", ::ProductId)

            call.respondProduct(adminService.addPhoto(id, photo.version, PhotoId(photo.photoId)))
        }

        put("/{id}/photos") {
            val order = call.receive<ReorderProductPhotos>()
            val id = call.pathId("id", ::ProductId)

            call.respondProduct(adminService.reorderPhotos(id, order.version, order.photos.map(::PhotoId)))
        }

        post("/{id}/photos/{photoId}/remove") {
            val version = call.receive<RemoveProductPhoto>().version
            val id = call.pathId("id", ::ProductId)
            val photoId = call.pathId("photoId", ::PhotoId)

            call.respondProduct(adminService.removePhoto(id, version, photoId))
        }

        post("/{id}/stock/receive") {
            val quantity = call.receive<ChangeStock>().quantity
            val id = call.pathId("id", ::ProductId)

            call.respondProduct(adminService.receiveStock(id, quantity))
        }

        post("/{id}/stock/remove") {
            val quantity = call.receive<ChangeStock>().quantity
            val id = call.pathId("id", ::ProductId)

            call.respondProduct(adminService.removeStock(id, quantity))
        }
    }

    route("/admin/families") {
        post {
            val family = call.receive<CreateFamily>()

            call.respondFamily(
                productFamilyService.createFrom(ProductId(family.productId), family.values.toValues()),
                HttpStatusCode.Created
            )
        }

        get("/{id}") {
            val id = call.pathId("id", ::ProductFamilyId)

            call.respondFamily(productFamilyService.find(id))
        }

        put("/{id}/text") {
            val text = call.receive<UpdateFamilyText>()
            val id = call.pathId("id", ::ProductFamilyId)

            call.respondFamily(productFamilyService.updateText(id, text.version, text.translations.toInput()))
        }

        put("/{id}/attributes") {
            val change = call.receive<ChangeFamilyAttributes>()
            val id = call.pathId("id", ::ProductFamilyId)

            call.respondFamily(productFamilyService.changeAttributes(id, change.version, change.attributes.map(::AttributeId)))
        }

        post("/{id}/products") {
            val product = call.receive<AddFamilyProduct>()
            val id = call.pathId("id", ::ProductFamilyId)

            call.respondFamily(
                productFamilyService.addProductWithSku(
                    id,
                    version = product.version,
                    sku = product.sku,
                    values = product.values.toValues()
                )
            )
        }

        post("/{id}/variants") {
            val variant = call.receive<AddFamilyVariant>()
            val id = call.pathId("id", ::ProductFamilyId)

            call.respondFamily(productFamilyService.addNewProduct(id, variant.version, variant.toInput()), HttpStatusCode.Created)
        }
    }

    route("/admin/showcases/{name}/products") {
        post {
            val product = call.receive<AddShowcaseProduct>()

            call.withShowcaseName { name ->
                call.respondShowcase(showcaseService.addProduct(name, product.version, ProductId(product.productId)))
            }
        }

        put {
            val order = call.receive<ReorderShowcase>()

            call.withShowcaseName { name ->
                call.respondShowcase(showcaseService.reorder(name, order.version, order.products.map(::ProductId)))
            }
        }

        post("/{productId}/remove") {
            val version = call.receive<RemoveShowcaseProduct>().version
            val productId = call.pathId("productId", ::ProductId)

            call.withShowcaseName { name -> call.respondShowcase(showcaseService.removeProduct(name, version, productId)) }
        }
    }

    // What one request or run led to, oldest first, as it happened
    get("/admin/correlations/{id}/records") {
        val correlationId = call.pathId("id") { it }

        call.respond(recordService.findByCorrelationId(correlationId, call.after(::recordCursor)).toApi(RecordCursor::toApi) { it.toApi() })
    }

    // Everything done for one actor, such as `shopper:<id>`, newest first
    get("/admin/actors/{actor}/records") {
        val actor = call.pathParameters.getOrFail("actor").let { text ->
            Actor.parse(text) ?: throw BadRequestException("Not an actor: $text")
        }

        call.respond(recordService.findByActor(actor, call.after(::recordCursor)).toApi(RecordCursor::toApi) { it.toApi() })
    }

    // Any entity's events, newest first, and the entity as it was at each of them
    route("/admin/entities/{kind}/{id}") {
        get("/events") {
            val entity = call.entityRef()

            entityHistoryService.findEvents(entity, call.after(::entityHistoryCursor)).mapBoth(
                success = { events -> call.respond(events.toApi(EntityHistoryCursor::toApi) { it.toApi(EntityEvent::toApi) }) },
                failure = { error -> call.respondEntityHistoryServiceError(error) }
            )
        }

        get("/versions/{version}") {
            val entity = call.entityRef()
            val version = call.pathParameters.getOrFail<Int>("version")

            entityHistoryService.findVersion(entity, version).mapBoth(
                success = { found -> call.respond(found.toApi(call.languages())) },
                failure = { error -> call.respondEntityHistoryServiceError(error) }
            )
        }
    }
}

/**
 * The entity that the `kind` and `id` path parameters name. An unknown kind fails the request with
 * 400, as a malformed ID does.
 */
private fun RoutingCall.entityRef(): EntityRef {
    val id = pathParameters.getOrFail<Uuid>("id")
    return when (val kind = pathParameters.getOrFail("kind")) {
        "products" -> EntityRef.Product(ProductId(id))
        "attributes" -> EntityRef.Attribute(AttributeId(id))
        "families" -> EntityRef.ProductFamily(ProductFamilyId(id))
        "showcases" -> EntityRef.Showcase(ShowcaseId(id))
        "carts" -> EntityRef.Cart(CartId(id))
        "checkouts" -> EntityRef.Checkout(CheckoutId(id))
        "orders" -> EntityRef.Order(OrderId(id))
        "reservations" -> EntityRef.Reservation(ReservationId(id))
        else -> throw BadRequestException("Unknown kind of entity: $kind")
    }
}

/** Answers with the product, with [status], or with what went wrong */
private suspend fun RoutingCall.respondProduct(
    result: Result<AdminProductView, AdminServiceError>,
    status: HttpStatusCode = HttpStatusCode.OK
) {
    result.mapBoth(
        success = { product -> respond(status, product.toApi(languages())) },
        failure = { error -> respondAdminServiceError(error) }
    )
}

/** Answers with the attribute, with [status], or with what went wrong */
private suspend fun RoutingCall.respondAttribute(
    result: Result<DomainAttribute, AdminServiceError>,
    status: HttpStatusCode = HttpStatusCode.OK
) {
    result.mapBoth(
        success = { attribute -> respond(status, attribute.toApi(languages())) },
        failure = { error -> respondAdminServiceError(error) }
    )
}

/** Answers with the status and body for [error] */
private suspend fun RoutingCall.respondAdminServiceError(error: AdminServiceError) {
    when (error) {
        is AdminServiceError.ProductRefused ->
            respondProductError(error.error)
        is AdminServiceError.FamilyRefused ->
            respondFamilyError(error.error)
        is AdminServiceError.AttributeRefused ->
            respondAttributeError(error.error)
        is AdminServiceError.InvalidAttribute ->
            respond(HttpStatusCode.BadRequest, ApiError.InvalidAttribute(error.errors.toApi()))
        // Attributes are never deleted, so one that isn't found never existed
        is AdminServiceError.AttributesNotFound ->
            respond(HttpStatusCode.BadRequest, ApiError.AttributesNotFound(error.attributeIds.map { it.value }))
        is AdminServiceError.InventoryRefused ->
            respondStockChangeError(error.error)
        is AdminServiceError.InvalidProduct ->
            respond(HttpStatusCode.BadRequest, ApiError.InvalidProduct(error.errors.toApi()))
        is AdminServiceError.InsufficientStock ->
            respond(HttpStatusCode.Conflict, error.shortages.toApiError(languages()))
        // Photos are never removed, so one that isn't found was never uploaded
        is AdminServiceError.PhotosNotFound ->
            respond(HttpStatusCode.BadRequest, ApiError.PhotosNotFound(error.photoIds.map { it.value }))
    }
}

/** Answers with the status and body for [error] */
private suspend fun RoutingCall.respondPhotoServiceError(error: PhotoServiceError) {
    when (error) {
        is PhotoServiceError.PhotoRefused ->
            when (val refused = error.error) {
                is UnsupportedPhotoType -> respond(HttpStatusCode.BadRequest, ApiError.UnsupportedPhotoType)
                is PhotoTooLarge -> respond(HttpStatusCode.BadRequest, ApiError.PhotoTooLarge(refused.maxSize))
            }
    }
}

/** Answers with the status and body for [error] */
private suspend fun RoutingCall.respondEntityHistoryServiceError(error: EntityHistoryServiceError) {
    when (error) {
        is EntityHistoryServiceError.EntityNotFound, is EntityHistoryServiceError.VersionNotFound ->
            respond(HttpStatusCode.NotFound)
    }
}

/** Answers with the status and body for [error] */
private suspend fun RoutingCall.respondProductError(error: ProductError) {
    when (error) {
        is ProductNotFound ->
            respond(HttpStatusCode.NotFound)
        is DuplicateSku ->
            respond(HttpStatusCode.Conflict, ApiError.DuplicateSku(error.sku.value))
        is ProductVersionConflict ->
            respond(HttpStatusCode.Conflict, ApiError.ProductChanged)
        is PhotoAlreadyAdded ->
            respond(HttpStatusCode.Conflict, ApiError.PhotoAlreadyAdded)
        is PhotoLimitReached ->
            respond(HttpStatusCode.Conflict, ApiError.PhotoLimitReached(error.maxPhotos))
        is PhotoNotOnProduct ->
            respond(HttpStatusCode.Conflict, ApiError.PhotoNotOnProduct)
        // The version was checked first, so an order that doesn't match the photos was never one
        is PhotoOrderMismatch ->
            respond(HttpStatusCode.BadRequest, ApiError.InvalidPhotoOrder)
        // A new product gets a new random ID, so it can't already exist
        is ProductAlreadyExists ->
            throw IllegalStateException("A product can't be created twice: $error")
        is ProductInAnotherFamily ->
            respond(HttpStatusCode.Conflict, ApiError.ProductInAnotherFamily)
    }
}

/** Answers with the family, with [status], or with what went wrong */
private suspend fun RoutingCall.respondFamily(
    result: Result<ProductFamilyView, ProductFamilyServiceError>,
    status: HttpStatusCode = HttpStatusCode.OK
) {
    result.mapBoth(
        success = { family -> respond(status, family.toApi(languages())) },
        failure = { error -> respondFamilyServiceError(error) }
    )
}

/** Answers with the status and body for [error] */
private suspend fun RoutingCall.respondFamilyServiceError(error: ProductFamilyServiceError) {
    when (error) {
        is ProductFamilyServiceError.FamilyRefused ->
            respondFamilyError(error.error)
        is ProductFamilyServiceError.ProductRefused ->
            respondProductError(error.error)
        is ProductFamilyServiceError.InvalidValues ->
            respond(
                HttpStatusCode.BadRequest,
                ApiError.InvalidFamily(error.errors.map { FieldInvalid("attributes", it) }.toApi())
            )
        is ProductFamilyServiceError.InvalidProduct ->
            respond(HttpStatusCode.BadRequest, ApiError.InvalidProduct(error.errors.toApi()))
        is ProductFamilyServiceError.SkuNotFound ->
            respond(HttpStatusCode.BadRequest, ApiError.SkuNotFound(error.sku))
        // Attributes are never deleted, so one that isn't found never existed
        is ProductFamilyServiceError.AttributesNotFound ->
            respond(HttpStatusCode.BadRequest, ApiError.AttributesNotFound(error.attributeIds.map { it.value }))
    }
}

/** Answers with the status and body for [error] */
private suspend fun RoutingCall.respondFamilyError(error: ProductFamilyError) {
    when (error) {
        is ProductFamilyNotFound ->
            respond(HttpStatusCode.NotFound)
        is ProductFamilyVersionConflict ->
            respond(HttpStatusCode.Conflict, ApiError.FamilyChanged)
        is InvalidProductFamilyText ->
            respond(
                HttpStatusCode.BadRequest,
                ApiError.InvalidFamily(error.errors.map { FieldInvalid("translations", it) }.toApi())
            )
        is InvalidProductFamilyAttributes ->
            respond(HttpStatusCode.BadRequest, ApiError.InvalidFamilyAttributes(error.maxAttributes))
        is ProductFamilyFull ->
            respond(HttpStatusCode.Conflict, ApiError.FamilyFull(error.maxProducts))
        is DuplicateVariant ->
            respond(HttpStatusCode.Conflict, ApiError.DuplicateVariant(error.productId.value))
        is VariantValuesMissing ->
            respond(HttpStatusCode.BadRequest, ApiError.VariantValuesMissing(error.attributes.map { it.value }))
        is VariantAttributesMismatch ->
            respond(HttpStatusCode.BadRequest, ApiError.VariantValuesMissing(error.attributes.map { it.value }))
        is ProductAlreadyInFamily ->
            respond(HttpStatusCode.Conflict, ApiError.ProductAlreadyInFamily)
        // A new family gets a new random ID, and the service only changes or removes a product that's listed
        is ProductFamilyAlreadyExists, is ProductNotInFamily ->
            throw IllegalStateException("A family can't be refused this way: $error")
    }
}

/** Answers with the status and body for [error] */
private suspend fun RoutingCall.respondAttributeError(error: AttributeError) {
    when (error) {
        is AttributeNotFound ->
            respond(HttpStatusCode.NotFound)
        is AttributeVersionConflict ->
            respond(HttpStatusCode.Conflict, ApiError.AttributeChanged)
        // A new attribute gets a new random ID, so it can't already exist
        is AttributeAlreadyExists ->
            throw IllegalStateException("An attribute can't be created twice: $error")
    }
}

/** Answers with the status and body for [error] */
private suspend fun RoutingCall.respondStockChangeError(error: InventoryError) {
    when (error) {
        is InvalidStockQuantity ->
            respond(HttpStatusCode.BadRequest, ApiError.InvalidQuantity(error.quantity))
        is StockLimitExceeded ->
            respond(HttpStatusCode.BadRequest, ApiError.StockLimitExceeded(error.onHand, error.received))
        // The admin service reports a shortage with the product's name, and changing stock doesn't
        // involve a reservation
        is InsufficientStock, is ActiveReservationExists, is ReservationClosed, is ReservationBeingBought,
        is ReservationNotFound, is StockAlreadyReturned, is ReservationAlreadyExists, is ReservationVersionConflict ->
            throw IllegalStateException("Changing stock can't be refused this way: $error")
    }
}

/** Answers with the dead letter, or with what went wrong */
private suspend fun RoutingCall.respondDeadLetter(result: Result<DeadLetter, DeadLetterServiceError>) {
    result.mapBoth(
        success = { deadLetter -> respond(deadLetter.toApi()) },
        failure = { error -> respondDeadLetterServiceError(error) }
    )
}

/** Answers with the status and body for [error] */
private suspend fun RoutingCall.respondDeadLetterServiceError(error: DeadLetterServiceError) {
    when (error) {
        is DeadLetterServiceError.DeadLetterRefused ->
            respondDeadLetterError(error.error)
        is DeadLetterServiceError.InvalidDismissalReason ->
            respond(HttpStatusCode.BadRequest, ApiError.InvalidDismissal(listOf(error.error).toApi()))
        // The subscription refused it again, which conflicts with the state it found
        is DeadLetterServiceError.ReplayFailed ->
            respond(HttpStatusCode.Conflict, ApiError.ReplayFailed(error.reason))
    }
}

/** Answers with the status and body for [error] */
private suspend fun RoutingCall.respondDeadLetterError(error: DeadLetterError) {
    when (error) {
        is DeadLetterNotFound ->
            respond(HttpStatusCode.NotFound)
        is DeadLetterClosed ->
            respond(HttpStatusCode.Conflict, ApiError.DeadLetterClosed)
        is EarlierDeadLetterWaiting ->
            respond(HttpStatusCode.Conflict, ApiError.EarlierDeadLetterWaiting(error.earlier.value))
        is DeadLetterVersionConflict ->
            respond(HttpStatusCode.Conflict, ApiError.DeadLetterChanged)
        // Only a subscription records a dead letter, each with a new random ID
        is DeadLetterAlreadyExists ->
            throw IllegalStateException("A dead letter can't be recorded twice: $error")
    }
}

/** Only the order can refuse a return. Once it's accepted, the other contexts finish it on their own. */
private suspend fun RoutingCall.respondReturnServiceError(error: ReturnServiceError) {
    when (error) {
        is ReturnServiceError.OrderRefused ->
            respondOrderError(error.error)
    }
}

/** Answers with the status and body for [error] */
private suspend fun RoutingCall.respondOrderError(error: OrderError) {
    when (error) {
        is OrderNotFound, is ProductNotInOrder ->
            respond(HttpStatusCode.NotFound)
        is NothingToReturn ->
            respond(HttpStatusCode.BadRequest, ApiError.NothingToReturn)
        is InvalidReturnQuantity ->
            respond(HttpStatusCode.BadRequest, ApiError.InvalidQuantity(error.quantity))
        is ReturnExceedsPurchase ->
            respond(HttpStatusCode.BadRequest, ApiError.ReturnExceedsPurchase(error.productId.value, error.returnable))
        is OrderVersionConflict ->
            respond(HttpStatusCode.Conflict, ApiError.OrderChanged)
        is ReturnRequestReused ->
            respond(HttpStatusCode.Conflict, ApiError.ReturnRequestReused)
        // A return is only started here, where one that was started already is returned as it is,
        // and an order is never placed by a route
        is ReturnAlreadyStarted, is ReturnNotFound, is UnexpectedReturnStatus, is OrderAlreadyExists ->
            throw IllegalStateException("Starting a return can't be refused this way: $error")
    }
}
