package io.dfox.commerce.http

import io.dfox.commerce.domain.catalog.family.DuplicateVariant
import io.dfox.commerce.domain.catalog.family.InvalidProductFamilyAttributes
import io.dfox.commerce.domain.catalog.family.InvalidProductFamilyText
import io.dfox.commerce.domain.catalog.family.ProductAlreadyInFamily
import io.dfox.commerce.domain.catalog.family.ProductFamily
import io.dfox.commerce.domain.catalog.family.ProductFamilyAlreadyExists
import io.dfox.commerce.domain.catalog.family.ProductFamilyError
import io.dfox.commerce.domain.catalog.family.ProductFamilyFull
import io.dfox.commerce.domain.catalog.family.ProductFamilyId
import io.dfox.commerce.domain.catalog.family.ProductFamilyNotFound
import io.dfox.commerce.domain.catalog.family.ProductFamilyVersionConflict
import io.dfox.commerce.domain.catalog.family.ProductNotInFamily
import io.dfox.commerce.domain.catalog.family.VariantAttributesMismatch
import io.dfox.commerce.domain.catalog.family.VariantValues
import io.dfox.commerce.domain.catalog.family.VariantValuesMissing
import io.dfox.commerce.domain.catalog.product.ProductInAnotherFamily
import io.dfox.commerce.service.catalog.family.NewVariant
import io.dfox.commerce.service.catalog.family.ProductFamilyServiceError
import io.dfox.commerce.service.catalog.family.ProductFamilyView
import io.dfox.commerce.domain.catalog.showcase.DuplicateShowcaseName
import io.dfox.commerce.domain.catalog.showcase.ProductAlreadyShown
import io.dfox.commerce.domain.catalog.showcase.ProductNotShown
import io.dfox.commerce.domain.catalog.showcase.Showcase
import io.dfox.commerce.domain.catalog.showcase.ShowcaseAlreadyExists
import io.dfox.commerce.domain.catalog.showcase.ShowcaseFull
import io.dfox.commerce.domain.catalog.showcase.ShowcaseId
import io.dfox.commerce.domain.catalog.showcase.ShowcaseName
import io.dfox.commerce.domain.catalog.showcase.ShowcaseOrderMismatch
import io.dfox.commerce.domain.catalog.showcase.ShowcaseVersionConflict
import io.dfox.commerce.service.catalog.showcase.ShowcaseServiceError
import io.dfox.commerce.service.catalog.showcase.ShowcaseServiceError.ShowcaseRefused
import io.dfox.commerce.service.catalog.showcase.ShowcaseView
import io.dfox.commerce.service.sales.cart.ProductView
import io.dfox.commerce.domain.catalog.showcase.ShowcaseNotFound as RepositoryShowcaseNotFound
import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.Page
import io.dfox.commerce.domain.catalog.attribute.Attribute
import io.dfox.commerce.domain.catalog.attribute.AttributeId
import io.dfox.commerce.domain.catalog.attribute.AttributeNotFound
import io.dfox.commerce.domain.catalog.attribute.AttributeVersionConflict
import io.dfox.commerce.domain.catalog.photo.Photo
import io.dfox.commerce.domain.catalog.photo.PhotoStore
import io.dfox.commerce.domain.catalog.photo.PhotoTooLarge
import io.dfox.commerce.domain.catalog.photo.pngBytes
import io.dfox.commerce.domain.catalog.product.DuplicateSku
import io.dfox.commerce.domain.catalog.product.PhotoAlreadyAdded
import io.dfox.commerce.domain.catalog.product.PhotoLimitReached
import io.dfox.commerce.domain.catalog.product.PhotoNotOnProduct
import io.dfox.commerce.domain.catalog.product.PhotoOrderMismatch
import io.dfox.commerce.domain.catalog.product.Product
import io.dfox.commerce.domain.catalog.product.ProductNotFound
import io.dfox.commerce.domain.catalog.product.ProductVersionConflict
import io.dfox.commerce.domain.catalog.product.cents
import io.dfox.commerce.domain.catalog.product.sku
import io.dfox.commerce.domain.catalog.published.PhotoId
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.catalog.published.ProductTextInput
import io.dfox.commerce.domain.catalog.published.ProductTranslations
import io.dfox.commerce.domain.inventory.InvalidStockQuantity
import io.dfox.commerce.domain.inventory.StockLevel
import io.dfox.commerce.domain.inventory.StockLimitExceeded
import io.dfox.commerce.domain.operations.deadletter.DeadLetter
import io.dfox.commerce.domain.operations.deadletter.DeadLetterClosed
import io.dfox.commerce.domain.operations.deadletter.DeadLetterId
import io.dfox.commerce.domain.operations.deadletter.DeadLetterNotFound
import io.dfox.commerce.domain.operations.deadletter.DeadLetterStatus
import io.dfox.commerce.domain.operations.deadletter.DeadLetterVersionConflict
import io.dfox.commerce.domain.operations.deadletter.EarlierDeadLetterWaiting
import io.dfox.commerce.domain.sales.cart.CartId
import io.dfox.commerce.domain.sales.order.InvalidReturnQuantity
import io.dfox.commerce.domain.sales.order.NothingToReturn
import io.dfox.commerce.domain.sales.order.Order
import io.dfox.commerce.domain.sales.order.OrderLine
import io.dfox.commerce.domain.sales.order.OrderNotFound
import io.dfox.commerce.domain.sales.order.OrderVersionConflict
import io.dfox.commerce.domain.sales.order.ProductNotInOrder
import io.dfox.commerce.domain.sales.order.ReturnExceedsPurchase
import io.dfox.commerce.domain.sales.order.ReturnRequestReused
import io.dfox.commerce.domain.sales.published.OrderId
import io.dfox.commerce.service.Actor
import io.dfox.commerce.service.ProductShortage
import io.dfox.commerce.service.Recorded
import io.dfox.commerce.service.backoffice.AdminProductView
import io.dfox.commerce.service.backoffice.AdminServiceError
import io.dfox.commerce.service.backoffice.DeadLetterServiceError
import io.dfox.commerce.service.backoffice.EntityEvent
import io.dfox.commerce.service.backoffice.EntityHistoryServiceError
import io.dfox.commerce.service.backoffice.EntityRef
import io.dfox.commerce.service.backoffice.RecordCursor
import io.dfox.commerce.service.backoffice.RecordView
import io.dfox.commerce.service.backoffice.ReplayRunView
import io.dfox.commerce.service.catalog.photo.PhotoService
import io.dfox.commerce.service.catalog.photo.PhotoServiceError
import io.dfox.commerce.service.catalog.search.ProductQuery
import io.dfox.commerce.service.catalog.search.SortLanguage
import io.dfox.commerce.service.coVerifyCalled
import io.dfox.commerce.service.sales.order.ReturnServiceError
import io.dfox.commerce.validation.FieldInvalid
import io.dfox.commerce.validation.Required
import io.ktor.client.HttpClient
import io.ktor.client.plugins.sse.SSE
import io.ktor.client.plugins.sse.sse
import io.mockk.every
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import io.mockk.coEvery
import io.mockk.mockk
import io.mockk.slot
import java.math.BigDecimal
import io.dfox.commerce.domain.sales.published.CheckoutId
import io.dfox.commerce.domain.inventory.published.ReservationId
import io.dfox.commerce.domain.inventory.published.RestockId
import io.dfox.commerce.domain.inventory.InsufficientStock
import io.dfox.commerce.domain.inventory.ReservationNotFound
import io.dfox.commerce.domain.inventory.ReservationBeingBought
import io.dfox.commerce.domain.inventory.StockAlreadyReturned
import io.dfox.commerce.domain.inventory.ReservationAlreadyExists
import io.dfox.commerce.domain.inventory.ReservationVersionConflict
import io.dfox.commerce.domain.catalog.product.ProductAlreadyExists
import io.dfox.commerce.domain.catalog.attribute.AttributeAlreadyExists
import io.dfox.commerce.domain.operations.deadletter.DeadLetterAlreadyExists
import io.dfox.commerce.domain.sales.order.ReturnAlreadyStarted
import io.dfox.commerce.domain.sales.order.ReturnNotFound
import io.dfox.commerce.domain.sales.order.UnexpectedReturnStatus
import io.dfox.commerce.domain.sales.order.OrderAlreadyExists
import io.dfox.commerce.domain.sales.order.ReturnStatus
import kotlin.test.Test
import io.dfox.commerce.domain.sales.shopper.ShopperId
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.time.Instant
import kotlin.uuid.Uuid

/** What each of the admin page's routes asks of the services, and how it answers, with the services mocked */
class AdminRoutingTest {

    private val services = MockedServices()
    private val at = Instant.parse("2026-01-01T12:00:00Z")

    // A lamp at $10.00, named in English and Spanish, with 10 on hand
    private val lamp = Product.applyCreate(
        Product.create(
            ProductId.random(),
            sku = "LAMP-1",
            texts = mapOf("en" to ProductTextInput("Lamp", "A lamp"), "es" to ProductTextInput("Lámpara", "Una lámpara")),
            attributes = emptyMap(),
            price = cents(1000),
            createdAt = at
        ).unwrap()
    )
    private val lampView = AdminProductView(lamp, StockLevel(10, 0), attributes = emptyMap())

    private val productJson = """{"sku":"LAMP-1","translations":{"en":{"name":"Lamp","description":"A lamp"}},"attributes":[],"price":"10.00"}"""

    // The texts that productJson, and the updates like it, hold
    private val lampTexts = mapOf("en" to ProductTextInput("Lamp", "A lamp"))

    private fun routeTest(block: suspend ApplicationTestBuilder.() -> Unit) = testApplication {
        routesOn(services)
        block()
    }

    /** A signed-in admin's browser */
    private val ApplicationTestBuilder.admin: HttpClient
        get() = adminClient()

    private suspend fun ApplicationTestBuilder.sendJson(path: String, body: String, method: HttpMethod = HttpMethod.Post): HttpResponse =
        admin.request(path) {
            this.method = method
            contentType(ContentType.Application.Json)
            setBody(body)
        }

    /** Compares the JSON values, so the order of the properties doesn't matter */
    private suspend fun assertErrorBody(status: HttpStatusCode, expected: String?, response: HttpResponse) {
        assertEquals(status, response.status)
        if (expected == null) {
            assertEquals("", response.bodyAsText())
        }
        else {
            assertEquals(commerceObjectMapper.readTree(expected), commerceObjectMapper.readTree(response.bodyAsText()))
        }
    }

    @Test
    fun `creating a product passes on what was sent and answers created`() = routeTest {
        coEvery {
            services.adminService.createProduct("LAMP-1", mapOf("en" to ProductTextInput("Lamp", "A lamp")), emptyMap(), cents(1000))
        } returns Ok(lampView)

        val response = sendJson("/admin/products", productJson)

        assertEquals(HttpStatusCode.Created, response.status)
        assertEquals(lamp.id.toString(), commerceObjectMapper.readTree(response.bodyAsText())["id"].asText())
    }

    @Test
    fun `a price is read and sent exactly far beyond what a JavaScript number holds`() = routeTest {
        val price = BigDecimal("123456789012345678.99")
        val dear = Product.applyCreate(
            Product.create(lamp.id, "LAMP-1", mapOf("en" to ProductTextInput("Lamp", "A lamp")), emptyMap(), price, at).unwrap()
        )
        coEvery { services.adminService.createProduct("LAMP-1", lampTexts, emptyMap(), price) } returns
            Ok(AdminProductView(dear, StockLevel(0, 0), attributes = emptyMap()))

        val response = sendJson("/admin/products", productJson.replace("\"10.00\"", "\"123456789012345678.99\""))

        assertEquals(HttpStatusCode.Created, response.status)
        assertEquals("123456789012345678.99", commerceObjectMapper.readTree(response.bodyAsText())["price"]["amount"].asText())
    }

    @Test
    fun `a price that isn't a number is a bad request`() = routeTest {
        assertEquals(HttpStatusCode.BadRequest, sendJson("/admin/products", productJson.replace("\"10.00\"", "\"lots\"")).status)
    }

    @Test
    fun `a product for editing has every translation as well as the reader's name`() = routeTest {
        coEvery { services.adminService.findProduct(lamp.id) } returns Ok(lampView)

        val product = commerceObjectMapper.readTree(admin.get("/admin/products/${lamp.id}") { header(HttpHeaders.AcceptLanguage, "es") }.bodyAsText())

        assertEquals("Lámpara", product["name"].asText())
        assertEquals(setOf("en", "es"), product["translations"].fieldNames().asSequence().toSet())
        assertEquals("Lamp", product["translations"]["en"]["name"].asText())
    }

    @Test
    fun `a cursor that can't be read is a bad request`() = routeTest {
        assertEquals(HttpStatusCode.BadRequest, admin.get("/admin/products?after=not%20a%20cursor!").status)
        assertEquals(HttpStatusCode.BadRequest, admin.get("/admin/orders?after=not%20a%20cursor!").status)
        assertEquals(HttpStatusCode.BadRequest, admin.get("/admin/sales?after=not%20a%20cursor!").status)
    }

    @Test
    fun `updating a product passes on the version that was read`() = routeTest {
        coEvery {
            services.adminService.updateProduct(lamp.id, 3, mapOf("en" to ProductTextInput("Lamp", "A lamp")), emptyMap(), cents(1000))
        } returns Ok(lampView)

        val body = """{"version":3,"translations":{"en":{"name":"Lamp","description":"A lamp"}},"attributes":[],"price":"10.00"}"""

        assertEquals(HttpStatusCode.OK, sendJson("/admin/products/${lamp.id}", body, HttpMethod.Put).status)
    }

    @Test
    fun `product refusals are answered with their status and error`() = routeTest {
        val photo = PhotoId.random()
        val attribute = AttributeId.random()
        val refusals = listOf(
            AdminServiceError.ProductRefused(ProductNotFound(lamp.id)) to (HttpStatusCode.NotFound to null),
            AdminServiceError.ProductRefused(DuplicateSku(sku("LAMP-1"))) to
                (HttpStatusCode.Conflict to """{"code":"DUPLICATE_SKU","sku":"LAMP-1"}"""),
            AdminServiceError.ProductRefused(ProductVersionConflict(lamp.id, 4, 4)) to (HttpStatusCode.Conflict to """{"code":"PRODUCT_CHANGED"}"""),
            AdminServiceError.ProductRefused(PhotoAlreadyAdded(lamp.id, photo)) to (HttpStatusCode.Conflict to """{"code":"PHOTO_ALREADY_ADDED"}"""),
            AdminServiceError.ProductRefused(PhotoLimitReached(lamp.id, 8)) to
                (HttpStatusCode.Conflict to """{"code":"PHOTO_LIMIT_REACHED","maxPhotos":8}"""),
            AdminServiceError.ProductRefused(PhotoNotOnProduct(lamp.id, photo)) to (HttpStatusCode.Conflict to """{"code":"PHOTO_NOT_ON_PRODUCT"}"""),
            AdminServiceError.ProductRefused(PhotoOrderMismatch(lamp.id, listOf(photo), emptyList())) to
                (HttpStatusCode.BadRequest to """{"code":"INVALID_PHOTO_ORDER"}"""),
            AdminServiceError.InvalidProduct(listOf(FieldInvalid("sku", Required))) to
                (HttpStatusCode.BadRequest to """{"code":"INVALID_PRODUCT","problems":[{"error":"REQUIRED","field":"sku"}]}"""),
            AdminServiceError.AttributesNotFound(setOf(attribute)) to
                (HttpStatusCode.BadRequest to """{"code":"ATTRIBUTES_NOT_FOUND","attributeIds":["$attribute"]}"""),
            AdminServiceError.PhotosNotFound(setOf(photo)) to
                (HttpStatusCode.BadRequest to """{"code":"PHOTOS_NOT_FOUND","photoIds":["$photo"]}""")
        )
        for ((error, answer) in refusals) {
            coEvery { services.adminService.updateProduct(lamp.id, 0, lampTexts, emptyMap(), BigDecimal("10.00")) } returns Err(error)

            val (status, body) = answer
            val update = """{"version":0,"translations":{"en":{"name":"Lamp","description":"A lamp"}},"attributes":[],"price":"10.00"}"""
            assertErrorBody(status, body, sendJson("/admin/products/${lamp.id}", update, HttpMethod.Put))
        }
    }

    @Test
    fun `a product is given with its stock or is not found`() = routeTest {
        val unknown = ProductId.random()
        coEvery { services.adminService.findProduct(lamp.id) } returns Ok(lampView)
        coEvery { services.adminService.findProduct(unknown) } returns Err(AdminServiceError.ProductRefused(ProductNotFound(unknown)))

        val found = commerceObjectMapper.readTree(admin.get("/admin/products/${lamp.id}").bodyAsText())

        assertEquals(10, found["stock"]["onHand"].asInt())
        assertEquals(HttpStatusCode.NotFound, admin.get("/admin/products/$unknown").status)
    }

    @Test
    fun `products are listed in the reader's order or the query is a bad request`() = routeTest {
        coEvery { services.adminService.findProducts(SortLanguage.SPANISH, ProductQuery.of("lamp").unwrap(), null) } returns
            Page(listOf(lampView), next = null)

        val listed = admin.get("/admin/products?q=lamp") { header(HttpHeaders.AcceptLanguage, "es") }

        assertEquals("Lámpara", commerceObjectMapper.readTree(listed.bodyAsText())["items"][0]["name"].asText())
        assertEquals(HttpStatusCode.BadRequest, admin.get("/admin/products?q=${"x".repeat(ProductQuery.MAX_LENGTH + 1)}").status)
    }

    @Test
    fun `stock changes pass on the quantity`() = routeTest {
        coEvery { services.adminService.receiveStock(lamp.id, 5) } returns Ok(lampView)
        coEvery { services.adminService.removeStock(lamp.id, 2) } returns Ok(lampView)

        assertEquals(HttpStatusCode.OK, sendJson("/admin/products/${lamp.id}/stock/receive", """{"quantity":5}""").status)
        assertEquals(HttpStatusCode.OK, sendJson("/admin/products/${lamp.id}/stock/remove", """{"quantity":2}""").status)
    }

    @Test
    fun `stock refusals are answered with their status and error`() = routeTest {
        val refusals = listOf(
            AdminServiceError.InventoryRefused(InvalidStockQuantity(0)) to
                (HttpStatusCode.BadRequest to """{"code":"INVALID_QUANTITY","quantity":0}"""),
            AdminServiceError.InventoryRefused(StockLimitExceeded(lamp.id, onHand = 10, received = Int.MAX_VALUE)) to
                (HttpStatusCode.BadRequest to """{"code":"STOCK_LIMIT_EXCEEDED","onHand":10,"received":${Int.MAX_VALUE}}"""),
            AdminServiceError.InsufficientStock(listOf(ProductShortage(lamp.id, lamp.translations, requested = 12, available = 10))) to
                (HttpStatusCode.Conflict to """{"code":"INSUFFICIENT_STOCK","shortages":[{"productId":"${lamp.id}","name":"Lamp","available":10}]}""")
        )
        for ((error, answer) in refusals) {
            coEvery { services.adminService.removeStock(lamp.id, 12) } returns Err(error)

            val (status, body) = answer
            assertErrorBody(status, body, sendJson("/admin/products/${lamp.id}/stock/remove", """{"quantity":12}"""))
        }
    }

    /**
     * The routes with a real photo service, on a mocked store. MockK can't stand in for a suspend
     * function whose Result holds a value class, such as upload's PhotoId: it hands back the Uuid inside.
     */
    private fun uploadTest(photoStore: PhotoStore, block: suspend ApplicationTestBuilder.() -> Unit) = testApplication {
        routesOn(services, photoService = PhotoService(photoStore, mockk(relaxed = true)))
        block()
    }

    @Test
    fun `an uploaded photo is stored and given its ID`() {
        val bytes = pngBytes()
        val photoStore = mockk<PhotoStore>()
        val id = slot<PhotoId>()
        val stored = slot<Photo>()
        coEvery { photoStore.save(capture(id), capture(stored)) } returns Unit

        uploadTest(photoStore) {
            val uploaded = admin.post("/admin/photos") { setBody(bytes) }

            assertEquals(HttpStatusCode.Created, uploaded.status)
            assertEquals(id.captured.toString(), commerceObjectMapper.readTree(uploaded.bodyAsText())["id"].asText())
            assertContentEquals(bytes, stored.captured.bytes())
        }
    }

    @Test
    fun `a file that isn't a photo is a bad request saying why`() = uploadTest(mockk()) {
        assertErrorBody(HttpStatusCode.BadRequest, """{"code":"UNSUPPORTED_PHOTO_TYPE"}""", admin.post("/admin/photos") { setBody("GIF89a") })
    }

    @Test
    fun `a photo that's too large is a bad request saying how large one can be`() = routeTest {
        coEvery { services.photoService.upload(match { bytes -> bytes.contentEquals("GIF89a".toByteArray()) }) } returns Err(PhotoServiceError.PhotoRefused(PhotoTooLarge(size = 6_000_000, maxSize = 5_000_000)))

        assertErrorBody(HttpStatusCode.BadRequest, """{"code":"PHOTO_TOO_LARGE","maxSize":5000000}""", admin.post("/admin/photos") { setBody("GIF89a") })
    }

    @Test
    fun `photo changes pass on the photos and the version that was read`() = routeTest {
        val first = PhotoId.random()
        val second = PhotoId.random()
        coEvery { services.adminService.addPhoto(lamp.id, 0, first) } returns Ok(lampView)
        coEvery { services.adminService.reorderPhotos(lamp.id, 1, listOf(second, first)) } returns Ok(lampView)
        coEvery { services.adminService.removePhoto(lamp.id, 2, first) } returns Ok(lampView)

        assertEquals(HttpStatusCode.OK, sendJson("/admin/products/${lamp.id}/photos", """{"version":0,"photoId":"$first"}""").status)
        assertEquals(HttpStatusCode.OK, sendJson("/admin/products/${lamp.id}/photos", """{"version":1,"photos":["$second","$first"]}""", HttpMethod.Put).status)
        assertEquals(HttpStatusCode.OK, sendJson("/admin/products/${lamp.id}/photos/$first/remove", """{"version":2}""").status)
    }

    // Version 1, showing the lamp
    private val showcase = Showcase.applyCreate(Showcase.create(ShowcaseId.random(), ShowcaseName.HOME, emptyList(), at).unwrap())
        .let { created -> created.applyEvent(created.addProduct(lamp.id, at).unwrap()) }
    private val showcaseView = ShowcaseView(showcase, listOf(ProductView(lamp, available = 10)))

    @Test
    fun `showcase changes pass on the products and the version that was read`() = routeTest {
        val vase = ProductId.random()
        coEvery { services.showcaseService.addProduct(ShowcaseName.HOME, 1, vase) } returns Ok(showcaseView)
        coEvery { services.showcaseService.reorder(ShowcaseName.HOME, 2, listOf(vase, lamp.id)) } returns Ok(showcaseView)
        coEvery { services.showcaseService.removeProduct(ShowcaseName.HOME, 3, vase) } returns Ok(showcaseView)

        assertEquals(HttpStatusCode.OK, sendJson("/admin/showcases/home/products", """{"version":1,"productId":"$vase"}""").status)
        assertEquals(HttpStatusCode.OK, sendJson("/admin/showcases/home/products", """{"version":2,"products":["$vase","${lamp.id}"]}""", HttpMethod.Put).status)
        assertEquals(HttpStatusCode.OK, sendJson("/admin/showcases/home/products/$vase/remove", """{"version":3}""").status)
    }

    @Test
    fun `showcase refusals are answered with their status and error`() = routeTest {
        val productId = ProductId.random()
        val refusals = listOf(
            ShowcaseServiceError.ShowcaseNotFound(ShowcaseName.HOME) to (HttpStatusCode.NotFound to null),
            ShowcaseServiceError.ProductNotFound(productId) to (HttpStatusCode.BadRequest to """{"code":"PRODUCT_NOT_FOUND","productId":"$productId"}"""),
            ShowcaseRefused(ShowcaseVersionConflict(showcase.id, 2, 2)) to (HttpStatusCode.Conflict to """{"code":"SHOWCASE_CHANGED"}"""),
            ShowcaseRefused(ProductAlreadyShown(showcase.id, productId)) to (HttpStatusCode.Conflict to """{"code":"PRODUCT_ALREADY_SHOWN"}"""),
            ShowcaseRefused(ShowcaseFull(showcase.id, 8)) to (HttpStatusCode.Conflict to """{"code":"SHOWCASE_FULL","maxProducts":8}"""),
            ShowcaseRefused(ProductNotShown(showcase.id, productId)) to (HttpStatusCode.Conflict to """{"code":"PRODUCT_NOT_SHOWN"}"""),
            ShowcaseRefused(ShowcaseOrderMismatch(showcase.id, listOf(lamp.id), listOf(productId))) to
                (HttpStatusCode.BadRequest to """{"code":"INVALID_SHOWCASE_ORDER"}""")
        )
        for ((error, answer) in refusals) {
            coEvery { services.showcaseService.addProduct(ShowcaseName.HOME, 1, productId) } returns Err(error)

            val (status, body) = answer
            assertErrorBody(status, body, sendJson("/admin/showcases/home/products", """{"version":1,"productId":"$productId"}"""))
        }
    }

    @Test
    fun `a refusal only creating a showcase could get is a bug answered as a server error`() = routeTest {
        val productId = ProductId.random()
        val bugs = listOf(ShowcaseAlreadyExists(showcase.id), RepositoryShowcaseNotFound(showcase.id), DuplicateShowcaseName(ShowcaseName.HOME))
        for (error in bugs) {
            coEvery { services.showcaseService.addProduct(ShowcaseName.HOME, 1, productId) } returns Err(ShowcaseRefused(error))

            val response = sendJson("/admin/showcases/home/products", """{"version":1,"productId":"$productId"}""")
            assertEquals(HttpStatusCode.InternalServerError, response.status, error.toString())
        }
    }

    @Test
    fun `a showcase change to a name no showcase could have is not found`() = routeTest {
        assertEquals(HttpStatusCode.NotFound, sendJson("/admin/showcases/Home/products", """{"version":1,"productId":"${lamp.id}"}""").status)
    }

    @Test
    fun `a product's history is given or it is not found`() = routeTest {
        val unknown = ProductId.random()
        coEvery { services.adminService.findProductHistory(lamp.id, null) } returns Ok(Page(emptyList(), next = null))
        coEvery { services.adminService.findProductHistory(unknown, null) } returns Err(AdminServiceError.ProductRefused(ProductNotFound(unknown)))

        assertEquals(HttpStatusCode.OK, admin.get("/admin/products/${lamp.id}/history").status)
        assertEquals(HttpStatusCode.NotFound, admin.get("/admin/products/$unknown/history").status)
    }

    @Test
    fun `attributes are created and renamed from the version that was read`() = routeTest {
        val color = Attribute.applyCreate(Attribute.create(AttributeId.random(), mapOf("en" to "Color"), at).unwrap())
        coEvery { services.adminService.createAttribute(mapOf("en" to "Color")) } returns Ok(color)
        coEvery { services.adminService.renameAttribute(color.id, 0, mapOf("en" to "Colour")) } returns Ok(color)

        assertEquals(HttpStatusCode.Created, sendJson("/admin/attributes", """{"names":{"en":"Color"}}""").status)
        assertEquals(HttpStatusCode.OK, sendJson("/admin/attributes/${color.id}", """{"version":0,"names":{"en":"Colour"}}""", HttpMethod.Put).status)
    }

    @Test
    fun `attribute refusals are answered with their status and error`() = routeTest {
        val id = AttributeId.random()
        val refusals = listOf(
            AdminServiceError.AttributeRefused(AttributeNotFound(id)) to (HttpStatusCode.NotFound to null),
            AdminServiceError.AttributeRefused(AttributeVersionConflict(id, 1, 1)) to (HttpStatusCode.Conflict to """{"code":"ATTRIBUTE_CHANGED"}"""),
            AdminServiceError.InvalidAttribute(listOf(FieldInvalid("names", Required))) to
                (HttpStatusCode.BadRequest to """{"code":"INVALID_ATTRIBUTE","problems":[{"error":"REQUIRED","field":"names"}]}""")
        )
        for ((error, answer) in refusals) {
            coEvery { services.adminService.renameAttribute(id, 0, emptyMap()) } returns Err(error)

            val (status, body) = answer
            assertErrorBody(status, body, sendJson("/admin/attributes/$id", """{"version":0,"names":{}}""", HttpMethod.Put))
        }
    }

    // A family of the lamp, which hasn't joined it
    private val color = Attribute.applyCreate(Attribute.create(AttributeId.random(), mapOf("en" to "Color"), at).unwrap())
    private val black = mapOf(color.id to "Black")
    private val blackValues = VariantValues.parse(black).unwrap()
    private val family = ProductFamily.applyCreate(
        ProductFamily.create(ProductFamilyId.random(), lampTexts, listOf(color.id), at).unwrap()
    ).let { created -> created.applyEvent(checkNotNull(created.addProduct(lamp.id, blackValues, at).unwrap())) }
    private val familyView = ProductFamilyView(family, listOf(lamp), mapOf(color.id to color))
    private val valuesJson = """[{"attributeId":"${color.id}","value":"Black"}]"""

    @Test
    fun `a family is given with its products and whether each has joined`() = routeTest {
        coEvery { services.productFamilyService.find(family.id) } returns Ok(familyView)

        val found = commerceObjectMapper.readTree(admin.get("/admin/families/${family.id}").bodyAsText())

        assertEquals("Lamp", found["name"].asText())
        assertEquals("Color", found["attributes"][0]["name"].asText())
        assertEquals("Black", found["products"][0]["values"][color.id.toString()].asText())
        assertEquals(false, found["products"][0]["joined"].asBoolean())
    }

    @Test
    fun `a family is made and changed with what was sent`() = routeTest {
        val variant = NewVariant("LAMP-2", lampTexts, emptyMap(), cents(1000), black)
        coEvery { services.productFamilyService.createFrom(lamp.id, black) } returns Ok(familyView)
        coEvery { services.productFamilyService.updateText(family.id, 1, lampTexts) } returns Ok(familyView)
        coEvery { services.productFamilyService.changeAttributes(family.id, 1, listOf(color.id)) } returns Ok(familyView)
        coEvery { services.productFamilyService.addProductWithSku(family.id, 1, "LAMP-1", black) } returns Ok(familyView)
        coEvery { services.productFamilyService.addNewProduct(family.id, 1, variant) } returns Ok(familyView)
        val path = "/admin/families/${family.id}"
        val texts = """"translations":{"en":{"name":"Lamp","description":"A lamp"}}"""

        val made = sendJson("/admin/families", """{"productId":"${lamp.id}","values":$valuesJson}""")
        val text = sendJson("$path/text", """{"version":1,$texts}""", HttpMethod.Put)
        val attributes = sendJson("$path/attributes", """{"version":1,"attributes":["${color.id}"]}""", HttpMethod.Put)
        val existing = sendJson("$path/products", """{"version":1,"sku":"LAMP-1","values":$valuesJson}""")
        val new = sendJson("$path/variants", """{"version":1,"sku":"LAMP-2",$texts,"attributes":[],"price":"10.00","values":$valuesJson}""")

        assertEquals(
            listOf(HttpStatusCode.Created, HttpStatusCode.OK, HttpStatusCode.OK, HttpStatusCode.OK, HttpStatusCode.Created),
            listOf(made, text, attributes, existing, new).map { it.status }
        )
    }

    @Test
    fun `family refusals are answered with their status and error`() = routeTest {
        val other = ProductId.random()
        fun refused(error: ProductFamilyError) = ProductFamilyServiceError.FamilyRefused(error)
        val conflict = HttpStatusCode.Conflict
        val invalid = HttpStatusCode.BadRequest
        val missing = """{"code":"VARIANT_VALUES_MISSING","attributeIds":["${color.id}"]}"""
        val refusals = listOf(
            refused(ProductFamilyNotFound(family.id)) to (HttpStatusCode.NotFound to null),
            refused(ProductFamilyVersionConflict(family.id, 1, 1)) to (conflict to """{"code":"FAMILY_CHANGED"}"""),
            refused(InvalidProductFamilyText(listOf(Required))) to
                (invalid to """{"code":"INVALID_FAMILY","problems":[{"error":"REQUIRED","field":"translations"}]}"""),
            refused(InvalidProductFamilyAttributes(emptyList(), 4)) to (invalid to """{"code":"INVALID_FAMILY_ATTRIBUTES","maxAttributes":4}"""),
            refused(ProductFamilyFull(family.id, 100)) to (conflict to """{"code":"FAMILY_FULL","maxProducts":100}"""),
            refused(DuplicateVariant(family.id, other, blackValues)) to (conflict to """{"code":"DUPLICATE_VARIANT","productId":"$other"}"""),
            refused(VariantValuesMissing(family.id, other, setOf(color.id))) to (invalid to missing),
            refused(VariantAttributesMismatch(family.id, listOf(color.id), emptySet())) to (invalid to missing),
            refused(ProductAlreadyInFamily(family.id, other, blackValues)) to (conflict to """{"code":"PRODUCT_ALREADY_IN_FAMILY"}"""),
            ProductFamilyServiceError.ProductRefused(ProductInAnotherFamily(other, family.id)) to
                (conflict to """{"code":"PRODUCT_IN_ANOTHER_FAMILY"}"""),
            ProductFamilyServiceError.SkuNotFound("NONE") to (invalid to """{"code":"SKU_NOT_FOUND","sku":"NONE"}"""),
            ProductFamilyServiceError.InvalidValues(listOf(FieldInvalid("x", Required))) to
                (invalid to """{"code":"INVALID_FAMILY","problems":[{"error":"REQUIRED","field":"attributes.x"}]}"""),
            ProductFamilyServiceError.InvalidProduct(listOf(FieldInvalid("sku", Required))) to
                (invalid to """{"code":"INVALID_PRODUCT","problems":[{"error":"REQUIRED","field":"sku"}]}"""),
            ProductFamilyServiceError.AttributesNotFound(setOf(color.id)) to
                (invalid to """{"code":"ATTRIBUTES_NOT_FOUND","attributeIds":["${color.id}"]}""")
        )
        for ((error, answer) in refusals) {
            coEvery { services.productFamilyService.find(family.id) } returns Err(error)

            val (status, body) = answer
            assertErrorBody(status, body, admin.get("/admin/families/${family.id}"))
        }
    }

    @Test
    fun `a family refusal that only a bug could cause is an error`() = routeTest {
        listOf(ProductFamilyAlreadyExists(family.id), ProductNotInFamily(family.id, lamp.id)).forEach { error ->
            coEvery { services.productFamilyService.find(family.id) } returns Err(ProductFamilyServiceError.FamilyRefused(error))

            assertEquals(HttpStatusCode.InternalServerError, admin.get("/admin/families/${family.id}").status, error.toString())
        }
    }

    @Test
    fun `an update its family refuses is answered as the family's refusal`() = routeTest {
        coEvery { services.adminService.updateProduct(lamp.id, 0, lampTexts, emptyMap(), cents(1000)) } returns
            Err(AdminServiceError.FamilyRefused(DuplicateVariant(family.id, lamp.id, blackValues)))

        val response = sendJson(
            "/admin/products/${lamp.id}",
            """{"version":0,"translations":{"en":{"name":"Lamp","description":"A lamp"}},"attributes":[],"price":"10.00"}""",
            HttpMethod.Put
        )

        assertErrorBody(HttpStatusCode.Conflict, """{"code":"DUPLICATE_VARIANT","productId":"${lamp.id}"}""", response)
    }

    // An order for 3 lamps at $10.00
    private val order = Order.applyPlaced(
        Order.place(
            OrderId.random(),
            cartId = CartId.random(),
            lines = listOf(OrderLine(lamp.id, lamp.sku, ProductTranslations.default("Lamp", "A lamp").unwrap(), 3, Money.usd(1000).unwrap(), photo = null)),
            captureId = "capture-1",
            placedAt = at
        )
    )

    @Test
    fun `starting a return adds up each product's quantity and answers created`() = routeTest {
        val requestId = Uuid.random()
        coEvery { services.returnService.startReturn(order.id, requestId, mapOf(lamp.id to 3)) } returns Ok(order)

        val body = """{"requestId":"$requestId","lines":[{"productId":"${lamp.id}","quantity":1},{"productId":"${lamp.id}","quantity":2}]}"""

        assertEquals(HttpStatusCode.Created, sendJson("/admin/orders/${order.id}/returns", body).status)
    }

    @Test
    fun `return refusals are answered with their status and error`() = routeTest {
        val refusals = listOf(
            OrderNotFound(order.id) to (HttpStatusCode.NotFound to null),
            ProductNotInOrder(lamp.id) to (HttpStatusCode.NotFound to null),
            NothingToReturn(order.id) to (HttpStatusCode.BadRequest to """{"code":"NOTHING_TO_RETURN"}"""),
            InvalidReturnQuantity(lamp.id, 0) to (HttpStatusCode.BadRequest to """{"code":"INVALID_QUANTITY","quantity":0}"""),
            ReturnExceedsPurchase(lamp.id, returnable = 1, requested = 2) to
                (HttpStatusCode.BadRequest to """{"code":"RETURN_EXCEEDS_PURCHASE","productId":"${lamp.id}","returnable":1}"""),
            OrderVersionConflict(order.id, 1, 1) to (HttpStatusCode.Conflict to """{"code":"ORDER_CHANGED"}"""),
            ReturnRequestReused(order.returnIdFor(Uuid.random())) to (HttpStatusCode.Conflict to """{"code":"RETURN_REQUEST_REUSED"}""")
        )
        val requestId = Uuid.random()
        for ((error, answer) in refusals) {
            coEvery { services.returnService.startReturn(order.id, requestId, mapOf(lamp.id to 2)) } returns Err(ReturnServiceError.OrderRefused(error))

            val (status, body) = answer
            val request = """{"requestId":"$requestId","lines":[{"productId":"${lamp.id}","quantity":2}]}"""
            assertErrorBody(status, body, sendJson("/admin/orders/${order.id}/returns", request))
        }
    }

    // Waiting since the inventory subscription gave up on a sale
    private val deadLetter = DeadLetter.applyCreate(
        DeadLetter.create(
            DeadLetterId.random(),
            subscription = "inventory-from-sales",
            source = "sales",
            position = "0@1",
            key = "order-1",
            eventType = "CheckoutPaid",
            reason = "InventoryRefused",
            attempts = 10,
            at = at
        )
    )

    @Test
    fun `a dead letter is replayed or dismissed with the reason given`() = routeTest {
        coEvery { services.deadLetterService.replay(deadLetter.id) } returns Ok(deadLetter)
        coEvery { services.deadLetterService.dismiss(deadLetter.id, "Refunded by hand") } returns Ok(deadLetter)

        assertEquals(HttpStatusCode.OK, admin.post("/admin/dead-letters/${deadLetter.id}/replay").status)
        assertEquals(HttpStatusCode.OK, sendJson("/admin/dead-letters/${deadLetter.id}/dismiss", """{"reason":"Refunded by hand"}""").status)
    }

    @Test
    fun `dead letter refusals are answered with their status and error`() = routeTest {
        val earlier = DeadLetterId.random()
        val refusals = listOf(
            DeadLetterServiceError.DeadLetterRefused(DeadLetterNotFound(deadLetter.id)) to (HttpStatusCode.NotFound to null),
            DeadLetterServiceError.DeadLetterRefused(DeadLetterClosed(DeadLetterStatus.Replayed(at))) to
                (HttpStatusCode.Conflict to """{"code":"DEAD_LETTER_CLOSED"}"""),
            DeadLetterServiceError.DeadLetterRefused(EarlierDeadLetterWaiting(earlier)) to
                (HttpStatusCode.Conflict to """{"code":"EARLIER_DEAD_LETTER_WAITING","earlierId":"$earlier"}"""),
            DeadLetterServiceError.DeadLetterRefused(DeadLetterVersionConflict(deadLetter.id, 1, 1)) to
                (HttpStatusCode.Conflict to """{"code":"DEAD_LETTER_CHANGED"}"""),
            DeadLetterServiceError.ReplayFailed(deadLetter, "InventoryRefused") to
                (HttpStatusCode.Conflict to """{"code":"REPLAY_FAILED","reason":"InventoryRefused"}""")
        )
        for ((error, answer) in refusals) {
            coEvery { services.deadLetterService.replay(deadLetter.id) } returns Err(error)

            val (status, body) = answer
            assertErrorBody(status, body, admin.post("/admin/dead-letters/${deadLetter.id}/replay"))
        }
    }

    @Test
    fun `a dismissal without a reason is a bad request saying why`() = routeTest {
        coEvery { services.deadLetterService.dismiss(deadLetter.id, " ") } returns
            Err(DeadLetterServiceError.InvalidDismissalReason(FieldInvalid("reason", Required)))

        assertErrorBody(
            HttpStatusCode.BadRequest,
            """{"code":"INVALID_DISMISSAL","problems":[{"error":"REQUIRED","field":"reason"}]}""",
            sendJson("/admin/dead-letters/${deadLetter.id}/dismiss", """{"reason":" "}""")
        )
    }

    @Test
    fun `replaying a subscriptions dead letters says what came of them`() = routeTest {
        coEvery { services.deadLetterService.replayWaiting("inventory-from-sales") } returns ReplayRunView(replayed = 2, failed = 1, skipped = 0)

        val run = commerceObjectMapper.readTree(admin.post("/admin/subscriptions/inventory-from-sales/replay").bodyAsText())

        assertEquals(listOf(2, 1, 0), listOf(run["replayed"].asInt(), run["failed"].asInt(), run["skipped"].asInt()))
    }

    @Test
    fun `revenue is sent as each whole total`() = routeTest {
        every { services.adminService.followRevenue() } returns flowOf(Money.usd(1000).unwrap(), Money.usd(2500).unwrap())

        val totals = mutableListOf<String>()
        adminClient { install(SSE) }.sse("/admin/revenue") {
            // A heartbeat has no data
            incoming.filter { it.data != null }.take(2).toList().forEach { event ->
                totals.add(commerceObjectMapper.readTree(event.data)["total"]["amount"].asText())
            }
        }

        assertEquals(listOf("10.00", "25.00"), totals)
    }

    @Test
    fun `rebuilding the search says how many products it wrote`() = routeTest {
        coEvery { services.adminService.rebuildSearch() } returns 12

        assertEquals(commerceObjectMapper.readTree("""{"products":12}"""), commerceObjectMapper.readTree(admin.post("/admin/search/rebuild").bodyAsText()))
    }

    @Test
    fun `each kind of entity is looked up by its ID or the kind is a bad request`() = routeTest {
        val id = Uuid.random()
        val kinds = mapOf(
            "products" to EntityRef.Product(ProductId(id)),
            "attributes" to EntityRef.Attribute(AttributeId(id)),
            "families" to EntityRef.ProductFamily(ProductFamilyId(id)),
            "showcases" to EntityRef.Showcase(ShowcaseId(id)),
            "carts" to EntityRef.Cart(CartId(id)),
            "checkouts" to EntityRef.Checkout(CheckoutId(id)),
            "orders" to EntityRef.Order(OrderId(id)),
            "reservations" to EntityRef.Reservation(ReservationId(id))
        )
        for ((kind, entity) in kinds) {
            coEvery { services.entityHistoryService.findEvents(entity, null) } returns Ok(Page(emptyList(), next = null))

            assertEquals(HttpStatusCode.OK, admin.get("/admin/entities/$kind/$id/events").status, kind)
        }
        assertEquals(HttpStatusCode.BadRequest, admin.get("/admin/entities/widgets/$id/events").status)
    }

    @Test
    fun `an entity's events are sent each with who it was for`() = routeTest {
        val entity = EntityRef.Order(order.id)
        val placed = Order.place(order.id, order.cartId, order.lines, order.captureId, placedAt = at)
        coEvery { services.entityHistoryService.findEvents(entity, null) } returns Ok(
            Page(
                listOf(Recorded(EntityEvent.Order(placed), correlationId = null, Actor.Process("sales-from-payments"), via = "sales-from-payments")),
                next = null
            )
        )

        val body = commerceObjectMapper.readTree(admin.get("/admin/entities/orders/${order.id}/events").bodyAsText())

        val event = body["items"].single()
        assertEquals("OrderPlaced", event["type"].asText())
        assertEquals(commerceObjectMapper.readTree("""{"kind":"PROCESS","name":"sales-from-payments"}"""), event["actor"])
        assertEquals("sales-from-payments", event["via"].asText())
    }

    // A cart's item, added by a shopper's request
    private val requestRecord = RecordView(
        id = "carts/0000000000@0000000000000000007",
        log = "carts",
        key = "cart-1",
        type = "CartItemAdded",
        level = "INFO",
        writtenAt = at,
        correlationId = Uuid.random(),
        actor = Actor.Shopper(ShopperId.random()),
        via = null,
        details = """{"type":"CartItemAdded","payload":{"quantity":1}}"""
    )

    @Test
    fun `a correlation ID's records are sent a page at a time, each with its details as JSON`() = routeTest {
        val correlationId = assertNotNull(requestRecord.correlationId)
        val next = RecordCursor(at, "carts/0@1")
        coEvery { services.recordService.findByCorrelationId(correlationId, null) } returns Page(listOf(requestRecord), next)
        coEvery { services.recordService.findByCorrelationId(correlationId, next) } returns Page(emptyList(), next = null)

        val first = commerceObjectMapper.readTree(admin.get("/admin/correlations/$correlationId/records").bodyAsText())
        val second = commerceObjectMapper.readTree(admin.get("/admin/correlations/$correlationId/records?after=${first["next"].asText()}").bodyAsText())

        val record = first["items"].single()
        assertEquals("CartItemAdded", record["type"].asText())
        assertEquals("SHOPPER", record["actor"]["kind"].asText())
        assertEquals(1, record["details"]["payload"]["quantity"].asInt())
        assertTrue(second["items"].isEmpty)
        assertTrue(second["next"].isNull)
    }

    @Test
    fun `an actor's records are found by the actor as a record names them`() = routeTest {
        val shopper = assertIs<Actor.Shopper>(requestRecord.actor)
        coEvery { services.recordService.findByActor(shopper, null) } returns Page(listOf(requestRecord), next = null)

        val response = admin.get("/admin/actors/shopper:${shopper.shopperId}/records")

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals("carts", commerceObjectMapper.readTree(response.bodyAsText())["items"].single()["log"].asText())
    }

    @Test
    fun `an actor, correlation ID or place in the records that can't be read is a bad request`() = routeTest {
        assertEquals(HttpStatusCode.BadRequest, admin.get("/admin/actors/robot:1/records").status)
        assertEquals(HttpStatusCode.BadRequest, admin.get("/admin/correlations/not-a-uuid/records").status)
        assertEquals(HttpStatusCode.BadRequest, admin.get("/admin/correlations/${Uuid.random()}/records?after=bm9wZQ").status)
    }

    @Test
    fun `an entity or version that isn't there is not found`() = routeTest {
        val entity = EntityRef.Order(order.id)
        coEvery { services.entityHistoryService.findEvents(entity, null) } returns Err(EntityHistoryServiceError.EntityNotFound(entity))
        coEvery { services.entityHistoryService.findVersion(entity, 3) } returns Err(EntityHistoryServiceError.VersionNotFound(entity, 3))

        assertEquals(HttpStatusCode.NotFound, admin.get("/admin/entities/orders/${order.id}/events").status)
        assertEquals(HttpStatusCode.NotFound, admin.get("/admin/entities/orders/${order.id}/versions/3").status)
        coVerifyCalled { services.entityHistoryService.findVersion(entity, 3) }
    }

    @Test
    fun `a stock shortage is named in the reader's language`() = routeTest {
        coEvery { services.adminService.removeStock(lamp.id, 12) } returns
            Err(AdminServiceError.InsufficientStock(listOf(ProductShortage(lamp.id, lamp.translations, requested = 12, available = 10))))

        val response = admin.request("/admin/products/${lamp.id}/stock/remove") {
            method = HttpMethod.Post
            header(HttpHeaders.AcceptLanguage, "es")
            contentType(ContentType.Application.Json)
            setBody("""{"quantity":12}""")
        }

        assertEquals("Lámpara", commerceObjectMapper.readTree(response.bodyAsText())["shortages"][0]["name"].asText())
    }

    @Test
    fun `a product, attribute or stock refusal no request can get is a bug answered as a server error`() = routeTest {
        val reservationId = ReservationId.random()
        coEvery { services.adminService.updateProduct(lamp.id, 0, lampTexts, emptyMap(), BigDecimal("10.00")) } returns
            Err(AdminServiceError.ProductRefused(ProductAlreadyExists(lamp.id)))
        val update = """{"version":0,"translations":{"en":{"name":"Lamp","description":"A lamp"}},"attributes":[],"price":"10.00"}"""
        val attributeId = AttributeId.random()
        coEvery { services.adminService.renameAttribute(attributeId, 0, emptyMap()) } returns
            Err(AdminServiceError.AttributeRefused(AttributeAlreadyExists(attributeId)))

        assertEquals(HttpStatusCode.InternalServerError, sendJson("/admin/products/${lamp.id}", update, HttpMethod.Put).status)
        assertEquals(HttpStatusCode.InternalServerError, sendJson("/admin/attributes/$attributeId", """{"version":0,"names":{}}""", HttpMethod.Put).status)
        val stockBugs = listOf(
            InsufficientStock(emptyList()),
            ReservationNotFound(reservationId),
            ReservationBeingBought(reservationId),
            StockAlreadyReturned(RestockId.random()),
            ReservationAlreadyExists(reservationId),
            ReservationVersionConflict(reservationId, 1, 1)
        )
        for (error in stockBugs) {
            coEvery { services.adminService.removeStock(lamp.id, 12) } returns Err(AdminServiceError.InventoryRefused(error))

            assertEquals(HttpStatusCode.InternalServerError, sendJson("/admin/products/${lamp.id}/stock/remove", """{"quantity":12}""").status, error.toString())
        }
    }

    @Test
    fun `a dead letter or return refusal no request can get is a bug answered as a server error`() = routeTest {
        coEvery { services.deadLetterService.replay(deadLetter.id) } returns
            Err(DeadLetterServiceError.DeadLetterRefused(DeadLetterAlreadyExists(deadLetter.id)))
        val requestId = Uuid.random()
        val returnId = order.returnIdFor(requestId)
        val returnBugs = listOf(
            ReturnAlreadyStarted(returnId),
            ReturnNotFound(returnId),
            UnexpectedReturnStatus(returnId, ReturnStatus.Started),
            OrderAlreadyExists(order.id)
        )

        assertEquals(HttpStatusCode.InternalServerError, admin.post("/admin/dead-letters/${deadLetter.id}/replay").status)
        for (error in returnBugs) {
            coEvery { services.returnService.startReturn(order.id, requestId, mapOf(lamp.id to 2)) } returns Err(ReturnServiceError.OrderRefused(error))

            val request = """{"requestId":"$requestId","lines":[{"productId":"${lamp.id}","quantity":2}]}"""
            assertEquals(HttpStatusCode.InternalServerError, sendJson("/admin/orders/${order.id}/returns", request).status, error.toString())
        }
    }
}
