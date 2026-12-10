package io.dfox.commerce.http

import kotlin.test.assertNotEquals
import io.ktor.client.plugins.cookies.HttpCookies
import io.dfox.commerce.api.AdminFamily
import kotlin.test.AfterTest
import io.dfox.commerce.infrastructure.productRepository
import io.dfox.commerce.infrastructure.cartRepository
import io.dfox.commerce.infrastructure.messaging.topics
import io.dfox.commerce.infrastructure.TestServers
import io.dfox.commerce.domain.catalog.published.ProductTextInput
import io.dfox.commerce.domain.catalog.attribute.AttributeId
import io.dfox.commerce.domain.sales.published.SaleRecorded
import io.dfox.commerce.domain.operations.deadletter.DeadLetter
import io.dfox.commerce.infrastructure.catalog.search.IndexedProductSearch
import io.dfox.commerce.infrastructure.search.FacetCount
import io.dfox.commerce.infrastructure.search.SearchCursor
import io.dfox.commerce.infrastructure.search.SearchIndex
import io.dfox.commerce.infrastructure.search.SearchPage
import kotlin.time.Duration.Companion.milliseconds
import io.dfox.commerce.infrastructure.messaging.CorrelationId
import io.dfox.commerce.infrastructure.messaging.Via
import io.dfox.commerce.service.Actor
import io.dfox.commerce.domain.inventory.StockCommitted
import com.fasterxml.jackson.databind.node.ObjectNode
import io.dfox.commerce.domain.sales.checkout.Checkout
import io.dfox.commerce.domain.sales.published.CheckoutId
import io.dfox.commerce.domain.sales.checkout.CheckoutLine
import io.dfox.commerce.domain.inventory.InventoryItem
import io.dfox.commerce.domain.sales.cart.CartId
import io.dfox.commerce.domain.sales.published.OrderId
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.inventory.published.ReservationId
import io.dfox.commerce.infrastructure.payments.fake.FakeProcessorRules
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.jacksonTypeRef
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.Dependencies
import io.dfox.commerce.correlateRequests
import io.dfox.commerce.seeded
import io.dfox.commerce.seed.Fixtures
import io.dfox.commerce.domain.catalog.product.cents
import io.dfox.commerce.domain.catalog.product.Product
import io.dfox.commerce.domain.sales.cart.Cart
import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.inventory.ReservationRequest
import io.dfox.commerce.domain.inventory.ReservationLine
import io.dfox.commerce.domain.catalog.product.changePrice
import io.dfox.commerce.service.now
import io.dfox.commerce.domain.catalog.product.saveNew
import io.ktor.client.plugins.sse.*
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.server.testing.*
import io.ktor.sse.*
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.delay
import kotlinx.coroutines.cancel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlin.uuid.Uuid
import io.dfox.commerce.api.AdminProduct as ApiAdminProduct
import io.dfox.commerce.api.Attribute as ApiAttribute
import io.dfox.commerce.api.AdminProductVersion as ApiAdminProductVersion
import io.dfox.commerce.api.ProductSales as ApiProductSales
import io.dfox.commerce.api.SalesSummary as ApiSalesSummary
import io.dfox.commerce.service.sales.cart.CartServiceError.CartRefused
import io.dfox.commerce.api.Cart as ApiCart
import io.dfox.commerce.api.Checkout as ApiCheckout
import io.dfox.commerce.api.CheckoutItem as ApiCheckoutItem
import io.dfox.commerce.api.Event as ApiEvent
import io.dfox.commerce.api.Money as ApiMoney
import io.dfox.commerce.api.Listing as ApiListing
import io.dfox.commerce.api.ProductDetails as ApiProductDetails
import io.dfox.commerce.api.Photo as ApiPhoto
import io.dfox.commerce.domain.catalog.photo.pngBytes
import io.dfox.commerce.api.Page as ApiPage
import io.dfox.commerce.api.DeadLetter as ApiDeadLetter
import io.dfox.commerce.api.Order as ApiOrder
import io.dfox.commerce.api.OrderLine as ApiOrderLine
import io.dfox.commerce.api.ProductChange as ApiProductChange
import io.dfox.commerce.api.Revenue as ApiRevenue
import io.dfox.commerce.api.Showcase as ApiShowcase
import io.dfox.commerce.api.Stock as ApiStock
import io.dfox.commerce.infrastructure.messaging.events

class ServerTest {

    private val servers = TestServers()

    @AfterTest
    fun closeServers() = servers.close()

    // The cart of the shopper whose session the client keeps, which each test makes through POST /cart
    private var cartId = CartId.random()
    private val productA = ProductId.random()
    private val productB = ProductId.random()
    private val createdAt = Instant.parse("2026-01-01T12:00:00Z")
    private val addedAt = Instant.parse("2026-01-02T12:00:00Z")

    /** The app on this test's servers, as a node serves it, with this test's cart */
    private fun serverTest(block: suspend ApplicationTestBuilder.(Dependencies) -> Unit) = testApplication {
        val topics = servers.topics()
        val searchIndex = CaughtUpSearchIndex(servers.searchIndex(IndexedProductSearch.SORTS))
        val dependencies = Dependencies(
            topics = topics,
            searchIndex = searchIndex,
            recordIndex = servers.recordIndex(),
            photoStore = servers.photoStore,
            aggregates = servers.aggregates,
            salesReport = servers.salesReport
        ).seeded()
        searchIndex.search = dependencies.productSearch

        application {
            correlateRequests()
            configureSerialization()
            val _ = dependencies.messaging.launchIn(this)
            configureRouting(
                cartService = dependencies.cartService,
                checkoutService = dependencies.checkoutService,
                adminService = dependencies.adminService,
                returnService = dependencies.returnService,
                deadLetterService = dependencies.deadLetterService,
                entityHistoryService = dependencies.entityHistoryService,
                recordService = dependencies.recordService,
                photoService = dependencies.photoService,
                showcaseService = dependencies.showcaseService,
                productFamilyService = dependencies.productFamilyService,
                eventFeed = dependencies.eventFeed,
                sessionKey = testSessionKey,
                keycloak = TestRealm.keycloak(),
                shopUrl = "http://localhost"
            )
        }
        // A shopper's browser, which keeps their session's cookie, and which an admin has signed in on
        // too, since the tests use both the shop and the admin's routes
        client = createClient { install(HttpCookies) { signedInAsAdmin() } }

        // As much stock as a cart can hold, so that these products only limit tests that want them to
        dependencies.saveProduct(productA, "Product A", Cart.MAX_QUANTITY)
        dependencies.saveProduct(productB, "Product B", Cart.MAX_QUANTITY)

        // The shopper's cart, at version 2, holding 1 of productA and 2 of productB
        cartId = CartId(client.post("/cart").toCart().id)
        val created = assertNotNull(dependencies.cartRepository.findCart(cartId))
        val itemAdded1 = created.addItem(
            productId = productA,
            productVersion = 0,
            quantity = 1,
            updatedAt = addedAt
        ).unwrap()
        val itemAdded2 = created.applyEvent(itemAdded1).addItem(
            productId = productB,
            productVersion = 0,
            quantity = 2,
            updatedAt = addedAt
        ).unwrap()
        dependencies.cartRepository.save(itemAdded1).unwrap()
        dependencies.cartRepository.save(itemAdded2).unwrap()

        block(dependencies)
    }

    /**
     * An index whose searches first wait until [search]'s subscriptions have handled every product and family
     * saved so far, and the index shows what it wrote. It runs in the background, and tests list products straight after
     * saving them, which the shop's own lag would otherwise make a race.
     */
    private class CaughtUpSearchIndex(
        private val delegate: SearchIndex
    ) : SearchIndex by delegate {
        lateinit var search: IndexedProductSearch

        override suspend fun find(
            text: String,
            sort: String,
            after: SearchCursor?,
            limit: Int,
            filters: Map<String, Set<String>>,
            grouped: Boolean
        ): SearchPage {
            catchUp()
            return delegate.find(
                text,
                sort,
                after,
                limit,
                filters,
                grouped
            )
        }

        override suspend fun countFacets(text: String, filters: Map<String, Set<String>>, limit: Int): Map<String, List<FacetCount>> {
            catchUp()
            return delegate.countFacets(text, filters, limit)
        }

        private suspend fun catchUp() {
            withTimeout(10.seconds) {
                while (search.subscription.progress().backlog > 0 || search.familySubscription.progress().backlog > 0) {
                    delay(10.milliseconds)
                }
            }
            delegate.refresh()
        }
    }

    private suspend fun Dependencies.saveProduct(id: ProductId, name: String = "Product $id", stock: Int = 100) {
        productRepository.saveNew(id, name)
        if (stock > 0) {
            inventory.receive(id, stock, createdAt).unwrap()
        }
    }

    /**
     * Starts a checkout of [forCart] for [quantity] of [productId] at $10.00, as the checkout
     * service does, expiring in [expiresIn]. Holds the cart too if [holdCart]. Returns its ID.
     */
    private suspend fun Dependencies.reserve(
        forCart: CartId,
        productId: ProductId,
        quantity: Int,
        expiresIn: Duration = 10.minutes,
        holdCart: Boolean = true
    ): CheckoutId {
        val reservation = ReservationRequest(
            id = ReservationId.random(),
            holder = forCart.toString(),
            lines = listOf(ReservationLine(productId, quantity)),
            expiresAt = now() + expiresIn
        )
        val _ = inventory.reserve(reservation, now()).unwrap()
        val started = Checkout.create(
            CheckoutId.random(),
            cartId = forCart,
            cartVersion = 2,
            reservationId = reservation.id,
            lines = listOf(CheckoutLine(productId, quantity, Money.usd(1000).unwrap())),
            expiresAt = reservation.expiresAt,
            at = now()
        )
        checkoutRepository.save(started).unwrap()
        if (holdCart) {
            cartRepository.findCart(forCart)?.let { cart ->
                cartRepository.save(cart.startCheckout(started.checkoutId, now()).unwrap()).unwrap()
            }
        }
        return started.checkoutId
    }

    private suspend fun HttpResponse.toCheckout(): ApiCheckout =
        commerceObjectMapper.readValue(bodyAsText(), ApiCheckout::class.java)

    private suspend fun ApplicationTestBuilder.startCheckout(): ApiCheckout {
        val response = client.post("/cart/checkout")
        assertEquals(HttpStatusCode.OK, response.status)
        return response.toCheckout()
    }

    private suspend fun ApplicationTestBuilder.completeCheckout(
        id: Uuid,
        paymentMethod: String = FakeProcessorRules.SUCCEEDS
    ): HttpResponse =
        sendJson(HttpMethod.Post, "/checkout/$id/complete", """{"paymentMethod":"$paymentMethod"}""")

    /** Cancelling ignores a body, so the same request can complete or cancel */
    private val succeedingCardBody = """{"paymentMethod":"${FakeProcessorRules.SUCCEEDS}"}"""

    /** A page of a list, read as what the client gets */
    private suspend inline fun <reified T> HttpResponse.toPage(): ApiPage<T> =
        commerceObjectMapper.readValue(bodyAsText(), jacksonTypeRef<ApiPage<T>>())

    // Each test has fewer products than a page holds, so the first page has them all
    private suspend fun HttpResponse.toProducts(): List<ApiListing> = toPage<ApiListing>().items

    private suspend fun HttpResponse.toCart(): ApiCart = jacksonObjectMapper()
        .registerModule(commerceJacksonModule)
        .readValue(bodyAsText(), ApiCart::class.java)

    private suspend fun ApplicationTestBuilder.patchQuantity(
        path: String = "/cart/items/$productA",
        body: String
    ) = client.patch(path) {
        contentType(ContentType.Application.Json)
        setBody(body)
    }

    private suspend fun ApplicationTestBuilder.acknowledgeChanges(productVersion: Int) =
        sendJson(HttpMethod.Post, "/cart/items/$productA/acknowledge", """{"productVersion":$productVersion}""")

    private suspend fun ApplicationTestBuilder.postItem(
        path: String = "/cart/items",
        body: String
    ) = client.post(path) {
        contentType(ContentType.Application.Json)
        setBody(body)
    }

    @Test
    fun `GET auth session says the shopper hasn't signed in`() = serverTest {
        assertEquals("""{"signedIn":false}""", client.get("/auth/session").bodyAsText())
    }

    @Test
    fun `POST cart makes a new visitor an empty cart that their session finds again`() = serverTest {
        val visitor = createClient { install(HttpCookies) }

        val created = visitor.post("/cart")

        assertEquals(HttpStatusCode.OK, created.status)
        val cart = created.toCart()
        assertEquals(emptyList(), cart.items)
        assertNotEquals(cartId.value, cart.id)
        assertEquals(cart.id, visitor.get("/cart").toCart().id)
        assertEquals(cart.id, visitor.post("/cart").toCart().id)
    }

    @Test
    fun `root serves the React app and its assets`() = serverTest {
        val response = client.get("/")

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals(ContentType.Text.Html, response.contentType()?.withoutParameters())

        val html = response.bodyAsText()
        assertTrue(html.contains("""<div id="root">"""))

        val script = assertNotNull(Regex("""src="(/[^"]+\.js)"""").find(html)).groupValues[1]
        assertEquals(HttpStatusCode.OK, client.get(script).status)

        val stylesheet = assertNotNull(Regex("""href="(/[^"]+\.css)"""").find(html)).groupValues[1]
        assertEquals(HttpStatusCode.OK, client.get(stylesheet).status)
    }

    @Test
    fun `post adds new item and stores it`() = serverTest { dependencies ->
        val newProduct = ProductId.random()
        dependencies.saveProduct(newProduct)

        val response = postItem(body = """{"productId":"$newProduct","quantity":3}""")

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals(3, response.toCart().items.first { it.productId == newProduct.value }.quantity)

        val stored = dependencies.cartRepository.findCart(cartId)
        assertEquals(3, stored?.version)
        assertEquals(3, stored?.findItemByProductId(newProduct)?.quantity)
    }

    @Test
    fun `patch updates quantity and stores it`() = serverTest { dependencies ->
        val response = patchQuantity(body = """{"quantity":5}""")

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals(5, response.toCart().items.first { it.productId == productA.value }.quantity)

        val stored = dependencies.cartRepository.findCart(cartId)
        assertEquals(3, stored?.version)
        assertEquals(5, stored?.findItemByProductId(productA)?.quantity)
    }

    @Test
    fun `delete removes item and stores it`() = serverTest { dependencies ->
        val response = client.delete("/cart/items/$productA")

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals(listOf(productB.value), response.toCart().items.map { it.productId })

        val stored = dependencies.cartRepository.findCart(cartId)
        assertEquals(3, stored?.version)
        assertNull(stored?.findItemByProductId(productA))
    }

    @Test
    fun `get products returns all products sorted by name`() = serverTest { dependencies ->
        val product = ProductId.random()
        dependencies.productRepository.saveNew(
            id = product,
            name = "Gadget",
            sku = "sku456",
            description = "A handy gadget"
        )

        val response = client.get("/products")

        assertEquals(HttpStatusCode.OK, response.status)

        val products = response.toProducts()
        val names = products.map { it.name }
        assertEquals(names.sortedBy { it.lowercase() }, names)
        assertEquals(
            ApiListing(
                id = product.value,
                sku = "sku456",
                name = "Gadget",
                description = "A handy gadget",
                price = ApiMoney("10.00", "USD"),
                available = 0,
                photos = emptyList(),
                family = null
            ),
            products.single { it.id == product.value }
        )
    }

    @Test
    fun `events replays recent events and streams new ones`() = serverTest { dependencies ->
        val newProduct = ProductId.random()
        dependencies.saveProduct(newProduct)
        val received = mutableListOf<ServerSentEvent>()
        val sseClient = createClient {
            install(SSE)
            install(HttpCookies) { signedInAsAdmin() }
        }

        // Seeding this test's cart saves 3 cart events, which all fit in the replay. Other events
        // aren't cart events.
        sseClient.sse("/events") {
            incoming
                .filter { it.eventType?.startsWith("Cart") == true }
                .take(4)
                .collect { event ->
                received.add(event)
                if (received.size == 3) {
                    val response = postItem(body = """{"productId":"$newProduct","quantity":3}""")
                    assertEquals(HttpStatusCode.OK, response.status)
                }
            }
        }

        assertEquals(
            listOf("cart:$cartId:0", "cart:$cartId:1", "cart:$cartId:2", "cart:$cartId:3"),
            received.map { it.id }
        )
        assertEquals("CartCreated", received.first().eventType)

        val added = received.last()
        assertEquals("cart:$cartId:3", added.id)
        assertEquals("CartItemAdded", added.eventType)

        // Sent with the work it was written for beside the event's own fields
        val recorded = commerceObjectMapper.readTree(added.data) as ObjectNode
        assertNotNull(recorded.remove("correlationId").asText().let(CorrelationId::parse))
        assertEquals("SHOPPER", recorded.remove("actor")["kind"].asText())
        assertTrue(recorded.remove("via").isNull)
        val event = commerceObjectMapper.treeToValue(recorded, ApiEvent.CartItemAdded::class.java)
        assertEquals("CartItemAdded", event.type)
        assertEquals(cartId.value, event.cartId)
        assertEquals(3, event.sequenceNumber)
        assertEquals(newProduct.value, event.productId)
        assertEquals(3, event.quantity)
    }

    /** Events carry their type in the data, so a heartbeat, which has no data, has none */
    private val ServerSentEvent.eventType: String?
        get() = data?.let { commerceObjectMapper.readTree(it)["type"].asText() }

    private suspend fun HttpResponse.toAdminProduct(): ApiAdminProduct =
        commerceObjectMapper.readValue(bodyAsText(), ApiAdminProduct::class.java)

    private suspend fun ApplicationTestBuilder.sendJson(
        method: HttpMethod,
        path: String,
        body: String
    ): HttpResponse =
        client.request(path) {
            this.method = method
            contentType(ContentType.Application.Json)
            setBody(body)
        }

    private suspend fun HttpResponse.toShowcase(): ApiShowcase =
        commerceObjectMapper.readValue(bodyAsText(), ApiShowcase::class.java)

    @Test
    fun `a product's own page reads it with what's available and its attributes`() = serverTest {
        val response = client.get("/products/$productA")

        assertEquals(HttpStatusCode.OK, response.status)
        val product = commerceObjectMapper.readValue(response.bodyAsText(), ApiProductDetails::class.java)
        assertEquals("Product A" to Cart.MAX_QUANTITY, product.name to product.available)
        assertEquals(emptyList(), product.attributes)
    }

    @Test
    fun `the home page's showcase shows the seeded featured products, and an admin can feature, move and remove one`() = serverTest {
        val home = client.get("/showcases/home").toShowcase()
        val featured = home.products.map { it.id }
        assertEquals(Fixtures.featuredSkus, home.products.map { it.sku })

        val added = sendJson(HttpMethod.Post, "/admin/showcases/home/products", """{"version":${home.version},"productId":"$productA"}""")
        assertEquals(featured + productA.value, added.toShowcase().products.map { it.id })

        val order = listOf(productA.value) + featured
        val moved = sendJson(
            HttpMethod.Put,
            "/admin/showcases/home/products",
            """{"version":${home.version + 1},"products":[${order.joinToString(",") { "\"$it\"" }}]}"""
        )
        assertEquals(order, moved.toShowcase().products.map { it.id })

        val removed = sendJson(HttpMethod.Post, "/admin/showcases/home/products/$productA/remove", """{"version":${home.version + 2}}""")
        assertEquals(featured, removed.toShowcase().products.map { it.id })
    }

    private suspend fun ApplicationTestBuilder.adminProduct(id: ProductId): ApiAdminProduct =
        client.get("/admin/products").toPage<ApiAdminProduct>().items.single { it.id == id.value }

    /** Uploads [bytes] and gives the photo's ID */
    private suspend fun ApplicationTestBuilder.uploadPhoto(bytes: ByteArray = pngBytes()): Uuid {
        val response = client.post("/admin/photos") {
            contentType(ContentType.Image.PNG)
            setBody(bytes)
        }
        assertEquals(HttpStatusCode.Created, response.status)
        return commerceObjectMapper.readTree(response.bodyAsText())["id"].asText().let(Uuid::parse)
    }

    private suspend fun ApplicationTestBuilder.addPhoto(product: ProductId, version: Int, photo: Uuid): HttpResponse =
        sendJson(HttpMethod.Post, "/admin/products/$product/photos", """{"version":$version,"photoId":"$photo"}""")

    @Test
    fun `an uploaded photo added to a product is served and shown with it in the shop, the admin page and the cart`() = serverTest {
        val bytes = pngBytes(fill = 7)
        val photo = uploadPhoto(bytes)

        val added = addPhoto(productA, version = 0, photo)

        assertEquals(HttpStatusCode.OK, added.status)
        val expected = listOf(ApiPhoto(photo, "/photos/$photo", alt = "Product A"))
        assertEquals(expected, added.toAdminProduct().photos)
        assertEquals(expected, client.get("/products").toProducts().single { it.id == productA.value }.photos)
        assertEquals(expected, client.get("/cart").toCart().items.single { it.productId == productA.value }.photos)
        val served = client.get("/photos/$photo")
        assertEquals(HttpStatusCode.OK, served.status)
        assertEquals(ContentType.Image.PNG, served.contentType())
        assertEquals("public, max-age=31536000, immutable", served.headers[HttpHeaders.CacheControl])
        assertContentEquals(bytes, served.bodyAsBytes())
    }

    @Test
    fun `photos can be reordered and removed`() = serverTest {
        val first = uploadPhoto()
        val second = uploadPhoto()
        val _ = addPhoto(productA, version = 0, first)
        val _ = addPhoto(productA, version = 1, second)

        val reordered = sendJson(HttpMethod.Put, "/admin/products/$productA/photos", """{"version":2,"photos":["$second","$first"]}""")
        val removed = sendJson(HttpMethod.Post, "/admin/products/$productA/photos/$second/remove", """{"version":3}""")

        assertEquals(listOf(second, first), reordered.toAdminProduct().photos.map { it.id })
        assertEquals(listOf(first), removed.toAdminProduct().photos.map { it.id })
    }

    @Test
    fun `a request's correlation ID comes back with it and is on the events and errors it caused`() = serverTest { dependencies ->
        val correlationId = CorrelationId.random()

        val added = client.post("/cart/items") {
            header(HttpHeaders.XCorrelationId, correlationId.toString())
            contentType(ContentType.Application.Json)
            setBody("""{"productId":"$productA","quantity":1}""")
        }
        val refused = client.post("/cart/items") {
            contentType(ContentType.Application.Json)
            setBody("""{"productId":"${ProductId.random()}","quantity":1}""")
        }

        assertEquals(correlationId.toString(), added.headers[HttpHeaders.XCorrelationId])
        val refusedId = assertNotNull(refused.headers[HttpHeaders.XCorrelationId]?.let(CorrelationId::parse))
        assertEquals(1, dependencies.topics.carts.readAll().toList().count { it.correlationId == correlationId })
        assertEquals(
            listOf("ProductNotFound"),
            dependencies.topics.operations.readAll().toList().filter { it.correlationId == refusedId }.map { it.event.unwrap().type }
        )
    }

    @Test
    fun `a request's records are found by its correlation ID, and by the shopper it was for`() = serverTest { dependencies ->
        val indexing = CoroutineScope(Dispatchers.Default)
        val _ = dependencies.records.launchIn(indexing)
        val correlationId = CorrelationId.random()

        val _ = client.post("/cart/items") {
            header(HttpHeaders.XCorrelationId, correlationId.toString())
            contentType(ContentType.Application.Json)
            setBody("""{"productId":"$productA","quantity":1}""")
        }

        // The index is written by its group, and shows a write within a second
        val records = withTimeout(10.seconds) {
            var found = commerceObjectMapper.readTree(client.get("/admin/correlations/$correlationId/records").bodyAsText())["items"]
            while (found.none { it["log"].asText() == "carts" }) {
                delay(100)
                found = commerceObjectMapper.readTree(client.get("/admin/correlations/$correlationId/records").bodyAsText())["items"]
            }
            found
        }
        indexing.cancel()

        // The cart already holds the product, so the request added to its quantity
        val added = records.first { it["log"].asText() == "carts" }
        assertEquals("CartItemQuantityUpdated", added["type"].asText())
        val shopper = "shopper:${added["actor"]["id"].asText()}"
        val byShopper = commerceObjectMapper.readTree(client.get("/admin/actors/$shopper/records").bodyAsText())["items"]
        assertTrue(byShopper.any { it["correlationId"].asText() == correlationId.toString() })
    }

    @Test
    fun `a checkout's correlation ID and actor reach what other contexts do because of it`() = serverTest { dependencies ->
        val checkout = startCheckout()
        val correlationId = CorrelationId.random()

        val _ = client.post("/checkout/${checkout.id}/complete") {
            header(HttpHeaders.XCorrelationId, correlationId.toString())
            contentType(ContentType.Application.Json)
            setBody(succeedingCardBody)
        }

        // Inventory commits the stock when it hears of the sale, a moment after the request
        val stock = withTimeout(10.seconds) {
            var found = dependencies.topics.stock.readAll().toList().filter { it.correlationId == correlationId }
            while (found.none { it.event.unwrap() is StockCommitted }) {
                delay(50)
                found = dependencies.topics.stock.readAll().toList().filter { it.correlationId == correlationId }
            }
            found
        }
        // The shopper whose cart it was paid. The request pinned the stock itself, and inventory's
        // subscription committed it for them.
        val shopper = assertIs<Actor.Shopper>(dependencies.topics.carts.readAll().toList().first { it.key == checkout.cartId.toString() }.actor)
        assertEquals(setOf<Actor?>(shopper), stock.map { it.actor }.toSet())
        val viaByType: Map<String?, Set<Via?>> =
            stock.groupBy({ record -> record.event.unwrap()::class.simpleName }, { record -> record.via }).mapValues { (_, vias) -> vias.toSet() }
        assertEquals(mapOf<String?, Set<Via?>>("StockPinned" to setOf(null), "StockCommitted" to setOf(Via("inventory-from-sales"))), viaByType)
    }

    private fun revenueOf(event: ServerSentEvent): ApiRevenue =
        commerceObjectMapper.readValue(event.data, ApiRevenue::class.java)

    @Test
    fun `admin revenue sends the total and then each new one`() = serverTest {
        val received = mutableListOf<ServerSentEvent>()

        createClient {
            install(SSE)
            install(HttpCookies) { signedInAsAdmin() }
        }.sse("/admin/revenue") {
            incoming
                .filter { it.data != null }
                .take(2)
                .collect { event ->
                    received.add(event)
                    if (received.size == 1) {
                        val checkout = startCheckout()
                        val _ = completeCheckout(checkout.id)
                    }
                }
        }

        assertEquals(
            listOf(ApiRevenue(ApiMoney("0.00", "USD")), ApiRevenue(ApiMoney("30.00", "USD"))),
            received.map { revenueOf(it) }
        )
    }

    private suspend fun ApplicationTestBuilder.adminOrders(): List<ApiOrder> =
        client.get("/admin/orders").toPage<ApiOrder>().items

    @Test
    fun `completing a checkout places an order that keeps what was bought`() = serverTest { dependencies ->
        val photo = uploadPhoto()
        val _ = addPhoto(productA, version = 0, photo)
        val checkout = startCheckout()
        dependencies.changePrice(productA, 9999)
        val _ = completeCheckout(checkout.id)
        val _ = sendJson(
            HttpMethod.Put,
            "/admin/products/$productB",
            """{"version":0,"translations":{"en":{"name":"Renamed","description":"A description"}},"attributes":[],"price":"0.01"}"""
        )
        // Version 2, after the photo was added and the price changed
        val removed = sendJson(HttpMethod.Post, "/admin/products/$productA/photos/$photo/remove", """{"version":2}""")
        assertEquals(HttpStatusCode.OK, removed.status)

        val order = adminOrders().single()

        assertEquals(checkout.id, order.id)
        assertEquals(cartId.value, order.cartId)
        assertEquals(ApiMoney("30.00", "USD"), order.total)
        assertEquals(
            listOf(
                ApiOrderLine(
                    productId = productA.value,
                    sku = "sku-$productA",
                    name = "Product A",
                    quantity = 1,
                    unitPrice = ApiMoney("10.00", "USD"),
                    lineTotal = ApiMoney("10.00", "USD"),
                    returnable = 1,
                    photo = ApiPhoto(photo, "/photos/$photo", alt = "Product A")
                ),
                ApiOrderLine(
                    productId = productB.value,
                    sku = "sku-$productB",
                    name = "Product B",
                    quantity = 2,
                    unitPrice = ApiMoney("10.00", "USD"),
                    lineTotal = ApiMoney("20.00", "USD"),
                    returnable = 2,
                    photo = null
                )
            ),
            order.lines
        )
    }

    @Test
    fun `a return starts at once and the other contexts finish it`() = serverTest {
        val checkout = startCheckout()
        val _ = completeCheckout(checkout.id)

        val response = sendJson(
            HttpMethod.Post,
            "/admin/orders/${checkout.id}/returns",
            """{"requestId":"${Uuid.random()}","lines":[{"productId":"$productB","quantity":1}]}"""
        )

        assertEquals(HttpStatusCode.Created, response.status)
        val order = commerceObjectMapper.readValue(response.bodyAsText(), ApiOrder::class.java)
        val orderReturn = order.returns.single()
        assertEquals("STARTED", orderReturn.status)
        assertEquals(ApiMoney("10.00", "USD"), orderReturn.amount)
        assertEquals(listOf(1, 1), order.lines.map { it.returnable })

        // Inventory restocks, payments refunds, and sales records each, as each hears of the last
        withTimeout(10.seconds) {
            while (adminOrders().single().returns.single().status != "REFUNDED") {
                delay(20)
            }
        }
    }

    @Test
    fun `products are narrowed by the attribute values picked and facets count them in the reader's language`() = serverTest {
        val color = createAttribute("""{"names":{"en":"Color","es":"Color"}}""")
        listOf("FACET-1" to "Blue", "FACET-2" to "Red").forEach { (sku, value) ->
            val response = sendJson(
                HttpMethod.Post,
                "/admin/products",
                """{"sku":"$sku","translations":{"en":{"name":"Lamp","description":"A lamp"}},""" +
                    """"attributes":[{"attributeId":"${color.id}","values":["$value"]}],"price":"1.00"}"""
            )
            assertEquals(HttpStatusCode.Created, response.status)
        }

        val blue = client.get("/products") { parameter("attribute", "${color.id}:Blue") }.toProducts()
        val facets = client.get("/products/facets") {
            parameter("attribute", "${color.id}:Blue")
            header(HttpHeaders.AcceptLanguage, "es")
        }.bodyAsText()

        assertEquals(listOf("FACET-1"), blue.map { it.sku })
        assertEquals(
            """[{"attributeId":"${color.id}","name":"Color","values":[""" +
                """{"value":"Blue","count":1,"picked":true},{"value":"Red","count":1,"picked":false}]}]""",
            facets
        )
    }

    @Test
    fun `a family is listed once, counted once and chosen from on its products' pages`() = serverTest { dependencies ->
        val color = createAttribute("""{"names":{"en":"Color","es":"Color"}}""")
        val colorId = AttributeId(color.id)
        val black = ProductId.random()
        val red = ProductId.random()
        dependencies.saveProduct(black, "Lead, Black")
        dependencies.saveProduct(red, "Lead, Red")
        val families = dependencies.productFamilyService
        val created = families.create(mapOf("en" to ProductTextInput("Zebra Lead", "A lead")), listOf(colorId)).unwrap().family
        val withBlack = families.addProduct(created.id, created.version, black, mapOf(colorId to "Black")).unwrap().family
        val _ = families.addProduct(created.id, withBlack.version, red, mapOf(colorId to "Red")).unwrap()

        val listed = client.get("/products") { parameter("q", "zebra") }.toProducts()
        val picked = client.get("/products") { parameter("attribute", "${color.id}:Red") }.toProducts()
        val facets = client.get("/products/facets") { parameter("q", "zebra") }
        val page = commerceObjectMapper.readValue(client.get("/products/$red").bodyAsText(), ApiProductDetails::class.java)

        assertEquals("Lead, Red" to "Zebra Lead", page.name to page.family?.name)
        assertEquals(listOf("Black", "Red"), page.family?.products?.map { it.values.getValue(color.id) })
        assertEquals(listOf("Zebra Lead" to black.value), listed.map { it.name to it.id })
        assertEquals(listOf(black.value, red.value), listed.single().family?.products)
        assertEquals(listOf("Zebra Lead" to red.value), picked.map { it.name to it.id })
        assertEquals(
            """[{"attributeId":"${color.id}","name":"Color","values":[""" +
                """{"value":"Black","count":1,"picked":false},{"value":"Red","count":1,"picked":false}]}]""",
            facets.bodyAsText()
        )
    }

    @Test
    fun `variants are made from a product, added to and changed, and an edit changes its family`() = serverTest { dependencies ->
        val color = createAttribute("""{"names":{"en":"Color"}}""")
        val size = createAttribute("""{"names":{"en":"Size"}}""")
        val hoodie = ProductId.random()
        val blue = ProductId.random()
        dependencies.saveProduct(hoodie, "Hoodie")
        dependencies.saveProduct(blue, "Hoodie, Blue")
        val blueSku = checkNotNull(dependencies.productRepository.findById(blue)).sku.value
        fun values(value: String) = """[{"attributeId":"${color.id}","value":"$value"}]"""
        suspend fun change(method: HttpMethod, path: String, body: String): AdminFamily {
            val response = client.request("/admin/families$path") {
                this.method = method
                contentType(ContentType.Application.Json)
                setBody(body)
            }
            assertTrue(response.status.isSuccess(), response.bodyAsText())
            return commerceObjectMapper.readValue(response.bodyAsText(), AdminFamily::class.java)
        }
        suspend fun editHoodie(attributes: String) {
            val version = checkNotNull(dependencies.productRepository.findById(hoodie)).version
            val response = client.put("/admin/products/$hoodie") {
                contentType(ContentType.Application.Json)
                setBody(
                    """{"version":$version,"translations":{"en":{"name":"Hoodie","description":"A hoodie"}},""" +
                        """"attributes":[$attributes],"price":"10.00"}"""
                )
            }
            assertEquals(HttpStatusCode.OK, response.status, response.bodyAsText())
        }

        val made = change(HttpMethod.Post, "", """{"productId":"$hoodie","values":${values("Black")}}""")
        val withBlue = change(
            HttpMethod.Post,
            "/${made.id}/products",
            """{"version":${made.version},"sku":"$blueSku","values":${values("Blue")}}"""
        )
        val withRed = change(
            HttpMethod.Post,
            "/${made.id}/variants",
            """{"version":${withBlue.version},"sku":"HOOD-RED","translations":{"en":{"name":"Hoodie, Red","description":"A hoodie"}},""" +
                """"attributes":[{"attributeId":"${size.id}","values":["M"]}],"price":"12.00","values":${values("Red")}}"""
        )
        val renamed = change(
            HttpMethod.Put,
            "/${made.id}/text",
            """{"version":${withRed.version},"translations":{"en":{"name":"Hoodies","description":"Warm"}}}"""
        )
        editHoodie("""{"attributeId":"${color.id}","values":["Navy"]}""")
        val edited = commerceObjectMapper.readValue(client.get("/admin/families/${made.id}").bodyAsText(), AdminFamily::class.java)
        val unchanged = change(
            HttpMethod.Put,
            "/${made.id}/attributes",
            """{"version":${edited.version},"attributes":["${color.id}"]}"""
        )

        assertEquals("Hoodies", renamed.name)
        assertEquals(listOf("Navy", "Blue", "Red"), edited.products.map { it.values.getValue(color.id) })
        assertTrue(edited.products.all { it.joined })
        assertEquals(edited, unchanged)
    }

    @Test
    fun `an attribute is created, renamed and listed`() = serverTest {
        val color = createAttribute("""{"names":{"en":"Shade"}}""")

        val renamed = sendJson(HttpMethod.Put, "/admin/attributes/${color.id}", """{"version":0,"names":{"en":"Color"}}""")

        assertEquals(HttpStatusCode.OK, renamed.status)
        assertEquals("Color", client.get("/admin/attributes").toPage<ApiAttribute>().items.single { it.id == color.id }.name)
    }

    private suspend fun ApplicationTestBuilder.createAttribute(body: String): ApiAttribute {
        val response = sendJson(HttpMethod.Post, "/admin/attributes", body)
        assertEquals(HttpStatusCode.Created, response.status)
        return commerceObjectMapper.readValue(response.bodyAsText(), ApiAttribute::class.java)
    }

    @Test
    fun `rebuilding the search writes every product again and says how many`() = serverTest {
        val listed = client.get("/admin/products").toPage<ApiAdminProduct>().items

        val response = client.post("/admin/search/rebuild")

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals(commerceObjectMapper.readTree("""{"products":${listed.size}}"""), commerceObjectMapper.readTree(response.bodyAsText()))
        assertEquals(listed, client.get("/admin/products").toPage<ApiAdminProduct>().items)
    }

    @Test
    fun `admin serves its own page and assets`() = serverTest {
        listOf("/admin", "/admin/").forEach { path ->
            val response = client.get(path)

            assertEquals(HttpStatusCode.OK, response.status)
            assertEquals(ContentType.Text.Html, response.contentType()?.withoutParameters())

            val html = response.bodyAsText()
            val script = assertNotNull(Regex("""src="(/[^"]+\.js)"""").find(html)).groupValues[1]
            assertEquals("/admin.js", script)
            assertEquals(HttpStatusCode.OK, client.get(script).status)

            val stylesheet = assertNotNull(Regex("""href="(/[^"]+\.css)"""").find(html)).groupValues[1]
            assertEquals(HttpStatusCode.OK, client.get(stylesheet).status)
        }
    }

    @Test
    fun `the entity log is a page of its own beside the admin page`() = serverTest {
        val response = client.get("/admin/log?kind=orders&id=${OrderId.random()}")

        assertEquals(HttpStatusCode.OK, response.status)
        assertTrue(response.bodyAsText().contains("/log.js"))
        assertEquals(HttpStatusCode.OK, client.get("/log.js").status)
    }

    @Test
    fun `the event log is a page of its own beside the admin page`() = serverTest {
        val response = client.get("/admin/events")

        assertEquals(HttpStatusCode.OK, response.status)
        assertTrue(response.bodyAsText().contains("/events.js"))
        assertEquals(HttpStatusCode.OK, client.get("/events.js").status)
    }

    @Test
    fun `get admin product finds one product`() = serverTest {
        val response = client.get("/admin/products/$productA")

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals(productA.value, response.toAdminProduct().id)
    }

    @Test
    fun `get admin products returns versions and stock levels`() = serverTest { dependencies ->
        val _ = dependencies.reserve(CartId.random(), productA, 4)

        val product = adminProduct(productA)

        assertEquals(0, product.version)
        assertEquals("sku-$productA", product.sku)
        assertEquals(ApiMoney("10.00", "USD"), product.price)
        assertEquals(ApiStock(Cart.MAX_QUANTITY, 4, Cart.MAX_QUANTITY - 4), product.stock)
    }

    @Test
    fun `post admin products creates a product that the shop can sell`() = serverTest { dependencies ->
        val response = sendJson(
            HttpMethod.Post,
            "/admin/products",
            """{"sku":"NEW-1","translations":{"en":{"name":"Aardvark","description":"New"}},"attributes":[],"price":"19.99"}"""
        )

        assertEquals(HttpStatusCode.Created, response.status)
        val created = response.toAdminProduct()
        assertEquals(0, created.version)
        assertEquals(ApiMoney("19.99", "USD"), created.price)
        assertEquals(ApiStock(0, 0, 0), created.stock)

        val _ = sendJson(HttpMethod.Post, "/admin/products/${created.id}/stock/receive", """{"quantity":5}""")
        val listed = client.get("/products").toProducts().single { it.id == created.id }
        assertEquals("Aardvark", listed.name)
        assertEquals(5, listed.available)
        assertEquals(HttpStatusCode.OK, postItem(body = """{"productId":"${created.id}","quantity":1}""").status)
    }

    @Test
    fun `admin product history gives every version, latest first, with what changed`() = serverTest {
        val _ = sendJson(
            HttpMethod.Put,
            "/admin/products/$productA",
            """{"version":0,"translations":{"en":{"name":"Renamed","description":"A product"}},"attributes":[],"price":"12.00"}"""
        )

        val response = client.get("/admin/products/$productA/history")

        assertEquals(HttpStatusCode.OK, response.status)
        val page = response.toPage<ApiAdminProductVersion>()
        val history = page.items
        assertEquals(null, page.next)
        assertEquals(listOf(1, 0), history.map { it.version })
        assertEquals(listOf("Renamed", "Product A"), history.map { it.name })
        assertEquals(
            listOf(
                ApiProductChange.PriceChanged(ApiMoney("10.00", "USD"), ApiMoney("12.00", "USD")),
                ApiProductChange.NameChanged("Product A", "Renamed")
            ),
            history[0].changes
        )
        assertEquals(emptyList(), history[1].changes)
    }

    @Test
    fun `an entity's log gives its events newest first with who made each, and the entity at any of them`() = serverTest {
        val events = commerceObjectMapper.readTree(client.get("/admin/entities/carts/$cartId/events").bodyAsText())
        val version = client.get("/admin/entities/carts/$cartId/versions/1")

        assertEquals(listOf(2, 1, 0), events["items"].map { it["sequenceNumber"].asInt() })
        assertEquals(listOf("CartItemAdded", "CartItemAdded", "CartCreated"), events["items"].map { it["type"].asText() })
        // The client's own request made the cart, as its shopper, and the setup added the items with no request behind them
        assertEquals("SHOPPER", events["items"].last()["actor"]["kind"].asText())
        assertEquals(listOf(true, true), events["items"].take(2).map { it["actor"].isNull })
        assertTrue(events["items"].all { it["via"].isNull })
        assertTrue(events["next"].isNull)
        assertEquals(HttpStatusCode.OK, version.status)
        val cart = commerceObjectMapper.readTree(version.bodyAsText())
        assertEquals("Cart", cart["type"].asText())
        assertEquals(listOf(productA.toString()), cart["items"].map { it["productId"].asText() })
    }

    @Test
    fun `rebuilding the sales counts every order, best seller first`() = serverTest {
        val _ = completeCheckout(startCheckout().id)

        val response = client.post("/admin/sales/rebuild")

        assertEquals(HttpStatusCode.OK, response.status)
        val summary = commerceObjectMapper.readValue(response.bodyAsText(), ApiSalesSummary::class.java)
        assertEquals(ApiSalesSummary(orders = 1, revenue = ApiMoney("30.00", "USD")), summary)
        assertEquals(summary, commerceObjectMapper.readValue(client.get("/admin/sales/summary").bodyAsText(), ApiSalesSummary::class.java))
        val sales = client.get("/admin/sales").toPage<ApiProductSales>()
        assertEquals(listOf(productB.value, productA.value), sales.items.map { it.productId })
        assertEquals(listOf(2, 1), sales.items.map { it.unitsSold })
        assertEquals(ApiMoney("20.00", "USD"), sales.items[0].revenue)
        assertEquals(null, sales.next)
    }

    @Test
    fun `put admin product changes it for the shop and cart`() = serverTest {
        val before = client.get("/cart").toCart().items.single { it.productId == productA.value }
        val response = sendJson(
            HttpMethod.Put,
            "/admin/products/$productA",
            """{"version":0,"translations":{"en":{"name":"Renamed","description":"New"}},"attributes":[],"price":"25.00"}"""
        )

        assertEquals(HttpStatusCode.OK, response.status)
        val updated = response.toAdminProduct()
        assertEquals(1, updated.version)
        assertEquals("sku-$productA", updated.sku)
        assertEquals("Renamed", updated.name)

        val item = client.get("/cart").toCart().items.single { it.productId == productA.value }
        assertEquals("Renamed", item.name)
        assertEquals(ApiMoney("25.00", "USD"), item.unitPrice)
        assertEquals(
            listOf(
                ApiProductChange.PriceChanged(before.unitPrice, ApiMoney("25.00", "USD")),
                ApiProductChange.NameChanged(before.name, "Renamed"),
                ApiProductChange.DescriptionChanged(before.description, "New")
            ),
            item.changes
        )
        assertEquals(emptyList(), before.changes)
    }

    @Test
    fun `acknowledging an item's changes stops them being shown`() = serverTest {
        val _ = sendJson(
            HttpMethod.Put,
            "/admin/products/$productA",
            """{"version":0,"translations":{"en":{"name":"Renamed","description":"New"}},"attributes":[],"price":"25.00"}"""
        )
        val before = client.get("/cart").toCart().items.single { it.productId == productA.value }

        val response = acknowledgeChanges(before.productVersion)

        assertEquals(HttpStatusCode.OK, response.status)
        val item = response.toCart().items.single { it.productId == productA.value }
        assertEquals(1, before.productVersion)
        assertEquals(1, item.productVersion)
        assertEquals(emptyList(), item.changes)
    }

    @Test
    fun `receive and remove change stock`() = serverTest { dependencies ->
        val product = ProductId.random()
        dependencies.saveProduct(product, stock = 10)

        val received = sendJson(HttpMethod.Post, "/admin/products/$product/stock/receive", """{"quantity":5}""")
        assertEquals(HttpStatusCode.OK, received.status)
        assertEquals(ApiStock(15, 0, 15), received.toAdminProduct().stock)

        val removed = sendJson(HttpMethod.Post, "/admin/products/$product/stock/remove", """{"quantity":12}""")
        assertEquals(HttpStatusCode.OK, removed.status)
        assertEquals(ApiStock(3, 0, 3), removed.toAdminProduct().stock)
    }

    @Test
    fun `post checkout holds stock for the cart`() = serverTest { dependencies ->
        val response = client.post("/cart/checkout")

        assertEquals(HttpStatusCode.OK, response.status)

        val checkout = response.toCheckout()
        assertEquals(cartId.value, checkout.cartId)
        assertEquals("ACTIVE", checkout.status)
        assertTrue(checkout.expiresAt > now())
        assertEquals(
            listOf(
                ApiCheckoutItem(
                    productId = productA.value,
                    sku = "sku-$productA",
                    name = "Product A",
                    quantity = 1,
                    unitPrice = ApiMoney("10.00", "USD"),
                    lineTotal = ApiMoney("10.00", "USD")
                ),
                ApiCheckoutItem(
                    productId = productB.value,
                    sku = "sku-$productB",
                    name = "Product B",
                    quantity = 2,
                    unitPrice = ApiMoney("10.00", "USD"),
                    lineTotal = ApiMoney("20.00", "USD")
                )
            ),
            checkout.items
        )
        assertEquals(1, dependencies.inventoryRepository.findItem(productA)?.reserved)
        assertEquals(2, dependencies.inventoryRepository.findItem(productB)?.reserved)
    }

    private suspend fun Dependencies.changePrice(id: ProductId, cents: Long) {
        productRepository.changePrice(id, cents)
    }

    @Test
    fun `get checkout returns the active checkout`() = serverTest {
        val checkout = startCheckout()

        val response = client.get("/cart/checkout")

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals(checkout, response.toCheckout())
    }

    @Test
    fun `complete buys the items and empties the cart`() = serverTest { dependencies ->
        val checkout = startCheckout()

        val response = completeCheckout(checkout.id)

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals("COMPLETED", response.toCheckout().status)
        assertEquals(emptyList(), client.get("/cart").toCart().items)

        val item = dependencies.soldItem(productA)
        assertEquals(Cart.MAX_QUANTITY - 1, item.onHand)
        assertEquals(0, item.reserved)
    }

    /** [productId]'s stock once inventory has sold what was held, which it does after hearing a checkout was paid */
    private suspend fun Dependencies.soldItem(productId: ProductId): InventoryItem {
        var item = inventoryRepository.findItem(productId)
        withTimeout(10.seconds) {
            while (item?.reserved != 0) {
                delay(20)
                item = inventoryRepository.findItem(productId)
            }
        }
        return assertNotNull(item)
    }

    @Test
    fun `cancel releases the stock and the cart can change again`() = serverTest { dependencies ->
        val checkout = startCheckout()

        val response = client.post("/checkout/${checkout.id}/cancel")

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals("CANCELLED", response.toCheckout().status)
        assertEquals(0, dependencies.inventoryRepository.findItem(productA)?.reserved)
        assertEquals(HttpStatusCode.OK, patchQuantity(body = """{"quantity":5}""").status)
    }

    /**
     * A dead letter of a sale that inventory's subscription gave up on, at its real place in the
     * sales topic, which the subscription handles once it's replayed, since inventory ignores a sale
     */
    private suspend fun recordDeadLetter(dependencies: Dependencies): DeadLetter {
        val position = dependencies.topics.sales.publish(SaleRecorded(OrderId.random(), lines = emptyList(), total = Money.usd(0).unwrap()))
        return dependencies.deadLetterService.record(
            subscription = "inventory-from-sales",
            source = "sales",
            position = position.encoded(),
            key = "order-1",
            eventType = "SaleRecorded",
            reason = "Refused",
            attempts = 10
        ).unwrap()
    }

    @Test
    fun `a dead letter is listed, and can be replayed or dismissed`() = serverTest { dependencies ->
        val replayed = recordDeadLetter(dependencies)
        val dismissed = recordDeadLetter(dependencies)

        val listed = client.get("/admin/dead-letters").toPage<ApiDeadLetter>().items
        val replay = client.post("/admin/dead-letters/${replayed.id}/replay")
        val dismissal = sendJson(HttpMethod.Post, "/admin/dead-letters/${dismissed.id}/dismiss", """{"reason":"Retired"}""")

        assertEquals(setOf(replayed.id.value, dismissed.id.value), listed.map { it.id }.toSet())
        assertEquals("REPLAYED", commerceObjectMapper.readValue(replay.bodyAsText(), ApiDeadLetter::class.java).status)
        assertEquals("DISMISSED", commerceObjectMapper.readValue(dismissal.bodyAsText(), ApiDeadLetter::class.java).status)
    }

    @Test
    fun `replaying a subscription's dead letters says what came of them`() = serverTest { dependencies ->
        val _ = recordDeadLetter(dependencies)

        val response = client.post("/admin/subscriptions/inventory-from-sales/replay")

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals(commerceObjectMapper.readTree("""{"replayed":1,"failed":0,"skipped":0}"""), commerceObjectMapper.readTree(response.bodyAsText()))
    }

    @Test
    fun `admin subscriptions say how far each has got`() = serverTest {
        val response = client.get("/admin/subscriptions")

        assertEquals(HttpStatusCode.OK, response.status)
        val names = commerceObjectMapper.readTree(response.bodyAsText())["subscriptions"].map { it["name"].asText() }
        assertTrue("inventory-from-sales" in names)
    }
}
