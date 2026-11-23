package io.dfox.commerce.http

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
import io.dfox.commerce.service.ProductShortage
import io.dfox.commerce.service.backoffice.AdminProductView
import io.dfox.commerce.service.backoffice.AdminServiceError
import io.dfox.commerce.service.backoffice.DeadLetterServiceError
import io.dfox.commerce.service.backoffice.EntityHistoryServiceError
import io.dfox.commerce.service.backoffice.EntityRef
import io.dfox.commerce.service.backoffice.ReplayRunView
import io.dfox.commerce.service.catalog.photo.PhotoService
import io.dfox.commerce.service.catalog.photo.PhotoServiceError
import io.dfox.commerce.service.catalog.search.ProductQuery
import io.dfox.commerce.service.catalog.search.SortLanguage
import io.dfox.commerce.service.coVerifyCalled
import io.dfox.commerce.service.sales.order.ReturnServiceError
import io.dfox.commerce.validation.FieldInvalid
import io.dfox.commerce.validation.Required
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
import kotlin.test.Test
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

    private suspend fun ApplicationTestBuilder.sendJson(path: String, body: String, method: HttpMethod = HttpMethod.Post): HttpResponse =
        client.request(path) {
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
    fun testCreatingAProductPassesOnWhatWasSentAndAnswersCreated() = routeTest {
        coEvery {
            services.adminService.createProduct("LAMP-1", mapOf("en" to ProductTextInput("Lamp", "A lamp")), emptyMap(), cents(1000))
        } returns Ok(lampView)

        val response = sendJson("/admin/products", productJson)

        assertEquals(HttpStatusCode.Created, response.status)
        assertEquals(lamp.id.toString(), commerceObjectMapper.readTree(response.bodyAsText())["id"].asText())
    }

    @Test
    fun testAPriceIsReadAndSentExactlyFarBeyondWhatAJavaScriptNumberHolds() = routeTest {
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
    fun testAPriceThatIsntANumberIsABadRequest() = routeTest {
        assertEquals(HttpStatusCode.BadRequest, sendJson("/admin/products", productJson.replace("\"10.00\"", "\"lots\"")).status)
    }

    @Test
    fun testAProductForEditingHasEveryTranslationAsWellAsTheReadersName() = routeTest {
        coEvery { services.adminService.findProduct(lamp.id) } returns Ok(lampView)

        val product = commerceObjectMapper.readTree(client.get("/admin/products/${lamp.id}") { header(HttpHeaders.AcceptLanguage, "es") }.bodyAsText())

        assertEquals("Lámpara", product["name"].asText())
        assertEquals(setOf("en", "es"), product["translations"].fieldNames().asSequence().toSet())
        assertEquals("Lamp", product["translations"]["en"]["name"].asText())
    }

    @Test
    fun testACursorThatCantBeReadIsABadRequest() = routeTest {
        assertEquals(HttpStatusCode.BadRequest, client.get("/admin/products?after=not%20a%20cursor!").status)
        assertEquals(HttpStatusCode.BadRequest, client.get("/admin/orders?after=not%20a%20cursor!").status)
        assertEquals(HttpStatusCode.BadRequest, client.get("/admin/sales?after=not%20a%20cursor!").status)
    }

    @Test
    fun testUpdatingAProductPassesOnTheVersionThatWasRead() = routeTest {
        coEvery {
            services.adminService.updateProduct(lamp.id, 3, mapOf("en" to ProductTextInput("Lamp", "A lamp")), emptyMap(), cents(1000))
        } returns Ok(lampView)

        val body = """{"version":3,"translations":{"en":{"name":"Lamp","description":"A lamp"}},"attributes":[],"price":"10.00"}"""

        assertEquals(HttpStatusCode.OK, sendJson("/admin/products/${lamp.id}", body, HttpMethod.Put).status)
    }

    @Test
    fun testProductRefusalsAreAnsweredWithTheirStatusAndError() = routeTest {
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
    fun testAProductIsGivenWithItsStockOrIsNotFound() = routeTest {
        val unknown = ProductId.random()
        coEvery { services.adminService.findProduct(lamp.id) } returns Ok(lampView)
        coEvery { services.adminService.findProduct(unknown) } returns Err(AdminServiceError.ProductRefused(ProductNotFound(unknown)))

        val found = commerceObjectMapper.readTree(client.get("/admin/products/${lamp.id}").bodyAsText())

        assertEquals(10, found["stock"]["onHand"].asInt())
        assertEquals(HttpStatusCode.NotFound, client.get("/admin/products/$unknown").status)
    }

    @Test
    fun testProductsAreListedInTheReadersOrderOrTheQueryIsABadRequest() = routeTest {
        coEvery { services.adminService.findProducts(SortLanguage.SPANISH, ProductQuery.of("lamp").unwrap(), null) } returns
            Page(listOf(lampView), next = null)

        val listed = client.get("/admin/products?q=lamp") { header(HttpHeaders.AcceptLanguage, "es") }

        assertEquals("Lámpara", commerceObjectMapper.readTree(listed.bodyAsText())["items"][0]["name"].asText())
        assertEquals(HttpStatusCode.BadRequest, client.get("/admin/products?q=${"x".repeat(ProductQuery.MAX_LENGTH + 1)}").status)
    }

    @Test
    fun testStockChangesPassOnTheQuantity() = routeTest {
        coEvery { services.adminService.receiveStock(lamp.id, 5) } returns Ok(lampView)
        coEvery { services.adminService.removeStock(lamp.id, 2) } returns Ok(lampView)

        assertEquals(HttpStatusCode.OK, sendJson("/admin/products/${lamp.id}/stock/receive", """{"quantity":5}""").status)
        assertEquals(HttpStatusCode.OK, sendJson("/admin/products/${lamp.id}/stock/remove", """{"quantity":2}""").status)
    }

    @Test
    fun testStockRefusalsAreAnsweredWithTheirStatusAndError() = routeTest {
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
    fun testAnUploadedPhotoIsStoredAndGivenItsId() {
        val bytes = pngBytes()
        val photoStore = mockk<PhotoStore>()
        val id = slot<PhotoId>()
        val stored = slot<Photo>()
        coEvery { photoStore.save(capture(id), capture(stored)) } returns Unit

        uploadTest(photoStore) {
            val uploaded = client.post("/admin/photos") { setBody(bytes) }

            assertEquals(HttpStatusCode.Created, uploaded.status)
            assertEquals(id.captured.toString(), commerceObjectMapper.readTree(uploaded.bodyAsText())["id"].asText())
            assertContentEquals(bytes, stored.captured.bytes())
        }
    }

    @Test
    fun testAFileThatIsntAPhotoIsABadRequestSayingWhy() = uploadTest(mockk()) {
        assertErrorBody(HttpStatusCode.BadRequest, """{"code":"UNSUPPORTED_PHOTO_TYPE"}""", client.post("/admin/photos") { setBody("GIF89a") })
    }

    @Test
    fun testAPhotoThatsTooLargeIsABadRequestSayingHowLargeOneCanBe() = routeTest {
        coEvery { services.photoService.upload(match { bytes -> bytes.contentEquals("GIF89a".toByteArray()) }) } returns Err(PhotoServiceError.PhotoRefused(PhotoTooLarge(size = 6_000_000, maxSize = 5_000_000)))

        assertErrorBody(HttpStatusCode.BadRequest, """{"code":"PHOTO_TOO_LARGE","maxSize":5000000}""", client.post("/admin/photos") { setBody("GIF89a") })
    }

    @Test
    fun testPhotoChangesPassOnThePhotosAndTheVersionThatWasRead() = routeTest {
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
    fun testShowcaseChangesPassOnTheProductsAndTheVersionThatWasRead() = routeTest {
        val vase = ProductId.random()
        coEvery { services.showcaseService.addProduct(ShowcaseName.HOME, 1, vase) } returns Ok(showcaseView)
        coEvery { services.showcaseService.reorder(ShowcaseName.HOME, 2, listOf(vase, lamp.id)) } returns Ok(showcaseView)
        coEvery { services.showcaseService.removeProduct(ShowcaseName.HOME, 3, vase) } returns Ok(showcaseView)

        assertEquals(HttpStatusCode.OK, sendJson("/admin/showcases/home/products", """{"version":1,"productId":"$vase"}""").status)
        assertEquals(HttpStatusCode.OK, sendJson("/admin/showcases/home/products", """{"version":2,"products":["$vase","${lamp.id}"]}""", HttpMethod.Put).status)
        assertEquals(HttpStatusCode.OK, sendJson("/admin/showcases/home/products/$vase/remove", """{"version":3}""").status)
    }

    @Test
    fun testShowcaseRefusalsAreAnsweredWithTheirStatusAndError() = routeTest {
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
    fun testARefusalOnlyCreatingAShowcaseCouldGetIsABugAnsweredAsAServerError() = routeTest {
        val productId = ProductId.random()
        val bugs = listOf(ShowcaseAlreadyExists(showcase.id), RepositoryShowcaseNotFound(showcase.id), DuplicateShowcaseName(ShowcaseName.HOME))
        for (error in bugs) {
            coEvery { services.showcaseService.addProduct(ShowcaseName.HOME, 1, productId) } returns Err(ShowcaseRefused(error))

            val response = sendJson("/admin/showcases/home/products", """{"version":1,"productId":"$productId"}""")
            assertEquals(HttpStatusCode.InternalServerError, response.status, error.toString())
        }
    }

    @Test
    fun testAShowcaseChangeToANameNoShowcaseCouldHaveIsNotFound() = routeTest {
        assertEquals(HttpStatusCode.NotFound, sendJson("/admin/showcases/Home/products", """{"version":1,"productId":"${lamp.id}"}""").status)
    }

    @Test
    fun testAProductsHistoryIsGivenOrItIsNotFound() = routeTest {
        val unknown = ProductId.random()
        coEvery { services.adminService.findProductHistory(lamp.id, null) } returns Ok(Page(emptyList(), next = null))
        coEvery { services.adminService.findProductHistory(unknown, null) } returns Err(AdminServiceError.ProductRefused(ProductNotFound(unknown)))

        assertEquals(HttpStatusCode.OK, client.get("/admin/products/${lamp.id}/history").status)
        assertEquals(HttpStatusCode.NotFound, client.get("/admin/products/$unknown/history").status)
    }

    @Test
    fun testAttributesAreCreatedAndRenamedFromTheVersionThatWasRead() = routeTest {
        val color = Attribute.applyCreate(Attribute.create(AttributeId.random(), mapOf("en" to "Color"), at).unwrap())
        coEvery { services.adminService.createAttribute(mapOf("en" to "Color")) } returns Ok(color)
        coEvery { services.adminService.renameAttribute(color.id, 0, mapOf("en" to "Colour")) } returns Ok(color)

        assertEquals(HttpStatusCode.Created, sendJson("/admin/attributes", """{"names":{"en":"Color"}}""").status)
        assertEquals(HttpStatusCode.OK, sendJson("/admin/attributes/${color.id}", """{"version":0,"names":{"en":"Colour"}}""", HttpMethod.Put).status)
    }

    @Test
    fun testAttributeRefusalsAreAnsweredWithTheirStatusAndError() = routeTest {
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
    fun testStartingAReturnAddsUpEachProductsQuantityAndAnswersCreated() = routeTest {
        val requestId = Uuid.random()
        coEvery { services.returnService.startReturn(order.id, requestId, mapOf(lamp.id to 3)) } returns Ok(order)

        val body = """{"requestId":"$requestId","lines":[{"productId":"${lamp.id}","quantity":1},{"productId":"${lamp.id}","quantity":2}]}"""

        assertEquals(HttpStatusCode.Created, sendJson("/admin/orders/${order.id}/returns", body).status)
    }

    @Test
    fun testReturnRefusalsAreAnsweredWithTheirStatusAndError() = routeTest {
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
    fun testADeadLetterIsReplayedOrDismissedWithTheReasonGiven() = routeTest {
        coEvery { services.deadLetterService.replay(deadLetter.id) } returns Ok(deadLetter)
        coEvery { services.deadLetterService.dismiss(deadLetter.id, "Refunded by hand") } returns Ok(deadLetter)

        assertEquals(HttpStatusCode.OK, client.post("/admin/dead-letters/${deadLetter.id}/replay").status)
        assertEquals(HttpStatusCode.OK, sendJson("/admin/dead-letters/${deadLetter.id}/dismiss", """{"reason":"Refunded by hand"}""").status)
    }

    @Test
    fun testDeadLetterRefusalsAreAnsweredWithTheirStatusAndError() = routeTest {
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
            assertErrorBody(status, body, client.post("/admin/dead-letters/${deadLetter.id}/replay"))
        }
    }

    @Test
    fun testADismissalWithoutAReasonIsABadRequestSayingWhy() = routeTest {
        coEvery { services.deadLetterService.dismiss(deadLetter.id, " ") } returns
            Err(DeadLetterServiceError.InvalidDismissalReason(FieldInvalid("reason", Required)))

        assertErrorBody(
            HttpStatusCode.BadRequest,
            """{"code":"INVALID_DISMISSAL","problems":[{"error":"REQUIRED","field":"reason"}]}""",
            sendJson("/admin/dead-letters/${deadLetter.id}/dismiss", """{"reason":" "}""")
        )
    }

    @Test
    fun testReplayingASubscriptionsDeadLettersSaysWhatCameOfThem() = routeTest {
        coEvery { services.deadLetterService.replayWaiting("inventory-from-sales") } returns ReplayRunView(replayed = 2, failed = 1, skipped = 0)

        val run = commerceObjectMapper.readTree(client.post("/admin/subscriptions/inventory-from-sales/replay").bodyAsText())

        assertEquals(listOf(2, 1, 0), listOf(run["replayed"].asInt(), run["failed"].asInt(), run["skipped"].asInt()))
    }

    @Test
    fun testRevenueIsSentAsEachWholeTotal() = routeTest {
        every { services.adminService.followRevenue() } returns flowOf(Money.usd(1000).unwrap(), Money.usd(2500).unwrap())

        val totals = mutableListOf<String>()
        createClient { install(SSE) }.sse("/admin/revenue") {
            // A heartbeat has no data
            incoming.filter { it.data != null }.take(2).toList().forEach { event ->
                totals.add(commerceObjectMapper.readTree(event.data)["total"]["amount"].asText())
            }
        }

        assertEquals(listOf("10.00", "25.00"), totals)
    }

    @Test
    fun testRebuildingTheSearchSaysHowManyProductsItWrote() = routeTest {
        coEvery { services.adminService.rebuildSearch() } returns 12

        assertEquals(commerceObjectMapper.readTree("""{"products":12}"""), commerceObjectMapper.readTree(client.post("/admin/search/rebuild").bodyAsText()))
    }

    @Test
    fun testEachKindOfEntityIsLookedUpByItsIdOrTheKindIsABadRequest() = routeTest {
        val id = Uuid.random()
        val kinds = mapOf(
            "products" to EntityRef.Product(ProductId(id)),
            "attributes" to EntityRef.Attribute(AttributeId(id)),
            "showcases" to EntityRef.Showcase(ShowcaseId(id)),
            "carts" to EntityRef.Cart(CartId(id)),
            "orders" to EntityRef.Order(OrderId(id))
        )
        for ((kind, entity) in kinds) {
            coEvery { services.entityHistoryService.findEvents(entity, null) } returns Ok(Page(emptyList(), next = null))

            assertEquals(HttpStatusCode.OK, client.get("/admin/entities/$kind/$id/events").status, kind)
        }
        assertEquals(HttpStatusCode.BadRequest, client.get("/admin/entities/widgets/$id/events").status)
    }

    @Test
    fun testAnEntityOrVersionThatIsntThereIsNotFound() = routeTest {
        val entity = EntityRef.Order(order.id)
        coEvery { services.entityHistoryService.findEvents(entity, null) } returns Err(EntityHistoryServiceError.EntityNotFound(entity))
        coEvery { services.entityHistoryService.findVersion(entity, 3) } returns Err(EntityHistoryServiceError.VersionNotFound(entity, 3))

        assertEquals(HttpStatusCode.NotFound, client.get("/admin/entities/orders/${order.id}/events").status)
        assertEquals(HttpStatusCode.NotFound, client.get("/admin/entities/orders/${order.id}/versions/3").status)
        coVerifyCalled { services.entityHistoryService.findVersion(entity, 3) }
    }

    @Test
    fun testAStockShortageIsNamedInTheReadersLanguage() = routeTest {
        coEvery { services.adminService.removeStock(lamp.id, 12) } returns
            Err(AdminServiceError.InsufficientStock(listOf(ProductShortage(lamp.id, lamp.translations, requested = 12, available = 10))))

        val response = client.request("/admin/products/${lamp.id}/stock/remove") {
            method = HttpMethod.Post
            header(HttpHeaders.AcceptLanguage, "es")
            contentType(ContentType.Application.Json)
            setBody("""{"quantity":12}""")
        }

        assertEquals("Lámpara", commerceObjectMapper.readTree(response.bodyAsText())["shortages"][0]["name"].asText())
    }
}
