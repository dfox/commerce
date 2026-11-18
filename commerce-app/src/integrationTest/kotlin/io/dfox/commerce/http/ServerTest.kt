package io.dfox.commerce.http

import kotlin.test.AfterTest
import io.dfox.commerce.infrastructure.paymentProcessor
import io.dfox.commerce.infrastructure.productRepository
import io.dfox.commerce.infrastructure.cartRepository
import io.dfox.commerce.infrastructure.messaging.topics
import io.dfox.commerce.infrastructure.TestServers
import io.dfox.commerce.service.catalog.search.ProductQuery
import io.dfox.commerce.infrastructure.catalog.search.IndexedProductSearch
import io.dfox.commerce.infrastructure.search.FacetCount
import io.dfox.commerce.infrastructure.search.SearchCursor
import io.dfox.commerce.infrastructure.search.SearchIndex
import io.dfox.commerce.infrastructure.search.SearchPage
import kotlin.time.Duration.Companion.milliseconds
import io.dfox.commerce.infrastructure.messaging.CorrelationId
import io.dfox.commerce.infrastructure.messaging.types
import io.dfox.commerce.domain.sales.checkout.Checkout
import io.dfox.commerce.domain.sales.checkout.CheckoutEnded
import io.dfox.commerce.domain.sales.published.CheckoutId
import io.dfox.commerce.domain.sales.checkout.CheckoutLine
import io.dfox.commerce.domain.sales.checkout.EndReason
import io.dfox.commerce.domain.catalog.product.ProductNotFound as DomainProductNotFound
import io.dfox.commerce.domain.inventory.InventoryItem
import io.dfox.commerce.domain.sales.cart.CartNotFound as DomainCartNotFound
import io.dfox.commerce.domain.catalog.product.ProductRepository
import io.dfox.commerce.domain.sales.cart.CartId
import io.dfox.commerce.domain.sales.published.OrderId
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.inventory.published.ReservationId
import io.dfox.commerce.infrastructure.payments.fake.FakeProcessorRules
import com.github.michaelbull.result.Err
import io.dfox.commerce.domain.inventory.StockReleased
import io.dfox.commerce.domain.payments.PaymentUnavailable
import io.dfox.commerce.domain.payments.PaymentMethod
import io.dfox.commerce.domain.payments.PaymentProcessor
import io.dfox.commerce.domain.catalog.product.toInput
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.jacksonTypeRef
import com.github.michaelbull.result.Result
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.Dependencies
import io.dfox.commerce.correlateRequests
import io.dfox.commerce.seeded
import io.dfox.commerce.domain.catalog.product.cents
import io.dfox.commerce.domain.catalog.product.Product
import io.dfox.commerce.domain.catalog.published.ProductTranslations
import io.dfox.commerce.domain.catalog.published.ProductText
import io.dfox.commerce.domain.sales.cart.Cart
import io.dfox.commerce.domain.sales.cart.CartEvent
import io.dfox.commerce.domain.sales.cart.CartItemQuantityUpdated
import io.dfox.commerce.domain.sales.cart.CartRepository
import io.dfox.commerce.domain.sales.cart.CartRepositoryError
import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.inventory.ReservationRequest
import io.dfox.commerce.domain.inventory.ReservationLine
import io.dfox.commerce.domain.inventory.ReservationStatus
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
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import java.util.Locale
import java.math.BigDecimal
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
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
import io.dfox.commerce.service.sales.checkout.CheckoutServiceError.CheckoutRefused
import io.dfox.commerce.service.backoffice.AdminServiceError
import io.dfox.commerce.service.backoffice.AdminServiceError.ProductRefused
import io.dfox.commerce.api.Cart as ApiCart
import io.dfox.commerce.api.Checkout as ApiCheckout
import io.dfox.commerce.api.CheckoutItem as ApiCheckoutItem
import io.dfox.commerce.api.Event as ApiEvent
import io.dfox.commerce.api.Money as ApiMoney
import io.dfox.commerce.api.Product as ApiProduct
import io.dfox.commerce.api.Photo as ApiPhoto
import io.dfox.commerce.domain.catalog.photo.Photo as DomainPhoto
import io.dfox.commerce.domain.catalog.photo.pngBytes
import io.dfox.commerce.api.Page as ApiPage
import io.dfox.commerce.api.DeadLetter as ApiDeadLetter
import io.dfox.commerce.api.Order as ApiOrder
import io.dfox.commerce.api.OrderLine as ApiOrderLine
import io.dfox.commerce.api.ProductText as ApiProductText
import io.dfox.commerce.api.ProductChange as ApiProductChange
import io.dfox.commerce.api.Revenue as ApiRevenue
import io.dfox.commerce.api.Stock as ApiStock
import io.dfox.commerce.domain.Page
import io.dfox.commerce.infrastructure.messaging.events

class ServerTest {

    private val servers = TestServers()

    // For a repository or processor a test passes in, which has topics of its own, so its events don't reach the event stream
    private val apart = TestServers()

    @AfterTest
    fun closeServers() {
        servers.close()
        apart.close()
    }

    private val cartId = CartId.random()
    private val productA = ProductId.random()
    private val productB = ProductId.random()
    private val createdAt = Instant.parse("2026-01-01T12:00:00Z")
    private val addedAt = Instant.parse("2026-01-02T12:00:00Z")

    /** Runs an action just before the next save, as if another writer got in after the caller's read */
    private class InterleavingCartRepository(
        private val delegate: CartRepository
    ) : CartRepository by delegate {

        var beforeNextSave: (suspend () -> Unit)? = null

        override suspend fun save(event: CartEvent): Result<Unit, CartRepositoryError> {
            val action = beforeNextSave
            beforeNextSave = null
            action?.invoke()
            return delegate.save(event)
        }
    }

    /** Hides products from [findByIds], as if they had gone since the checkout started */
    private class HidingProductRepository(
        private val delegate: ProductRepository
    ) : ProductRepository by delegate {

        var hidden: Set<ProductId> = emptySet()

        override suspend fun findByIds(ids: Set<ProductId>): Map<ProductId, Product> =
            delegate.findByIds(ids - hidden)
    }

    /**
     * The app with this test's cart. A repository or processor that's left out is the usual one,
     * writing to the topic that the event stream reads. One that's passed in has its own, so its
     * events don't reach the stream.
     */
    private fun serverTest(
        repository: CartRepository? = null,
        productRepository: ProductRepository? = null,
        paymentProcessor: PaymentProcessor? = null,
        block: suspend ApplicationTestBuilder.(Dependencies) -> Unit
    ) = testApplication {
        val topics = servers.topics()
        val searchIndex = CaughtUpSearchIndex(servers.searchIndex(IndexedProductSearch.SORTS))
        val dependencies = Dependencies(
            topics = topics,
            searchIndex = searchIndex,
            photoStore = servers.photoStore,
            aggregates = servers.aggregates,
            salesReport = servers.salesReport,
            cartRepository = repository ?: servers.cartRepository(),
            productRepository = productRepository ?: servers.productRepository(),
            paymentProcessor = paymentProcessor ?: servers.paymentProcessor()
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
                photoService = dependencies.photoService,
                eventFeed = dependencies.eventFeed
            )
        }

        // As much stock as a cart can hold, so that these products only limit tests that want them to
        dependencies.saveProduct(productA, "Product A", Cart.MAX_QUANTITY)
        dependencies.saveProduct(productB, "Product B", Cart.MAX_QUANTITY)

        // Version 2, holding 1 of productA and 2 of productB
        val created = Cart.create(cartId, createdAt)
        val itemAdded1 = Cart.applyCreate(created).addItem(
            productId = productA,
            productVersion = 0,
            quantity = 1,
            updatedAt = addedAt
        ).unwrap()
        val itemAdded2 = Cart.applyCreate(created).applyEvent(itemAdded1).addItem(
            productId = productB,
            productVersion = 0,
            quantity = 2,
            updatedAt = addedAt
        ).unwrap()
        dependencies.cartRepository.save(created).unwrap()
        dependencies.cartRepository.save(itemAdded1).unwrap()
        dependencies.cartRepository.save(itemAdded2).unwrap()

        block(dependencies)
    }

    /** The app as it starts for real, with only the seeded data */
    private fun seededServerTest(block: suspend ApplicationTestBuilder.() -> Unit) = testApplication {
        val searchIndex = CaughtUpSearchIndex(servers.searchIndex(IndexedProductSearch.SORTS))
        val dependencies = Dependencies(servers.topics(), searchIndex, servers.photoStore, servers.aggregates, servers.salesReport).seeded()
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
                photoService = dependencies.photoService,
                eventFeed = dependencies.eventFeed
            )
        }

        block()
    }

    /**
     * An index whose searches first wait until [search]'s subscription has handled every product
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
            filters: Map<String, Set<String>>
        ): SearchPage {
            catchUp()
            return delegate.find(
                text,
                sort,
                after,
                limit,
                filters
            )
        }

        override suspend fun countFacets(text: String, filters: Map<String, Set<String>>, limit: Int): Map<String, List<FacetCount>> {
            catchUp()
            return delegate.countFacets(text, filters, limit)
        }

        private suspend fun catchUp() {
            withTimeout(10.seconds) {
                while (search.subscription.progress().backlog > 0) {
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
        val response = client.post("/cart/$cartId/checkout")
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
    private suspend fun HttpResponse.toProducts(): List<ApiProduct> = toPage<ApiProduct>().items

    private suspend fun HttpResponse.toCart(): ApiCart = jacksonObjectMapper()
        .registerModule(commerceJacksonModule)
        .readValue(bodyAsText(), ApiCart::class.java)

    private suspend fun ApplicationTestBuilder.patchQuantity(
        path: String = "/cart/$cartId/items/$productA",
        body: String
    ) = client.patch(path) {
        contentType(ContentType.Application.Json)
        setBody(body)
    }

    private suspend fun ApplicationTestBuilder.acknowledgeChanges(productVersion: Int) =
        sendJson(HttpMethod.Post, "/cart/$cartId/items/$productA/acknowledge", """{"productVersion":$productVersion}""")

    private suspend fun ApplicationTestBuilder.postItem(
        path: String = "/cart/$cartId/items",
        body: String
    ) = client.post(path) {
        contentType(ContentType.Application.Json)
        setBody(body)
    }

    /** Compares the JSON values, so the order of the properties doesn't matter */
    private suspend fun assertErrorBody(expected: String, response: HttpResponse) {
        assertEquals(ContentType.Application.Json, response.contentType()?.withoutParameters())
        assertEquals(commerceObjectMapper.readTree(expected), commerceObjectMapper.readTree(response.bodyAsText()))
    }

    @Test
    fun `POST carts makes an empty cart that can be read back`() = serverTest {
        val created = client.post("/carts")

        assertEquals(HttpStatusCode.Created, created.status)
        val cart = created.toCart()
        assertEquals(emptyList(), cart.items)
        assertEquals(cart.id, client.get("/cart/${cart.id}").toCart().id)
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
    fun `get cart returns timestamps in UTC`() = serverTest {
        val response = client.get("/cart/$cartId")

        assertEquals(HttpStatusCode.OK, response.status)
        assertTrue(response.bodyAsText().contains("\"updatedAt\":\"2026-01-02T12:00:00Z\""))
        assertEquals(addedAt, response.toCart().items.first().updatedAt)
    }

    @Test
    fun `get cart rejects malformed id`() = serverTest {
        assertEquals(HttpStatusCode.BadRequest, client.get("/cart/not-a-uuid").status)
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
    fun `post sums quantity of existing item`() = serverTest {
        val response = postItem(body = """{"productId":"$productA","quantity":3}""")

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals(4, response.toCart().items.first { it.productId == productA.value }.quantity)
    }

    @Test
    fun `items stay in the order they were added when quantities change`() = serverTest { dependencies ->
        val newProduct = ProductId.random()
        dependencies.saveProduct(newProduct)
        val _ = postItem(body = """{"productId":"$newProduct","quantity":1}""")

        val response = patchQuantity(body = """{"quantity":5}""")

        assertEquals(listOf(productA.value, productB.value, newProduct.value), response.toCart().items.map { it.productId })
    }

    @Test
    fun `post rejects invalid quantities without storing them`() = serverTest { dependencies ->
        listOf(0, -1).forEach { quantity ->
            val response = postItem(body = """{"productId":"$productA","quantity":$quantity}""")

            assertEquals(HttpStatusCode.BadRequest, response.status)
            assertErrorBody("""{"code":"INVALID_QUANTITY","quantity":$quantity}""", response)
        }

        assertEquals(2, dependencies.cartRepository.findCart(cartId)?.version)
    }

    @Test
    fun `post rejects quantity above the limit`() = serverTest { dependencies ->
        val response = postItem(
            body = """{"productId":"$productA","quantity":${Cart.MAX_QUANTITY}}"""
        )

        assertEquals(HttpStatusCode.BadRequest, response.status)
        assertErrorBody(
            """{"code":"QUANTITY_LIMIT_EXCEEDED","existingQuantity":1,"requestedQuantity":${Cart.MAX_QUANTITY}}""",
            response
        )
        assertEquals(2, dependencies.cartRepository.findCart(cartId)?.version)
    }

    @Test
    fun `post returns not found for unknown product without storing it`() = serverTest { dependencies ->
        val response = postItem(body = """{"productId":"${Uuid.random()}","quantity":1}""")

        assertEquals(HttpStatusCode.NotFound, response.status)
        assertEquals(2, dependencies.cartRepository.findCart(cartId)?.version)
    }

    @Test
    fun `post returns conflict naming a product with too little stock`() = serverTest { dependencies ->
        val product = ProductId.random()
        dependencies.saveProduct(product, "Limited Lamp", 2)

        val response = postItem(body = """{"productId":"$product","quantity":3}""")

        assertEquals(HttpStatusCode.Conflict, response.status)
        assertErrorBody(
            """{"code":"INSUFFICIENT_STOCK","shortages":[{"productId":"$product","name":"Limited Lamp","available":2}]}""",
            response
        )
        assertEquals(2, dependencies.cartRepository.findCart(cartId)?.version)
    }

    @Test
    fun `post returns conflict naming a product that is out of stock`() = serverTest { dependencies ->
        val product = ProductId.random()
        dependencies.saveProduct(product, "Missing Mug", 0)

        val response = postItem(body = """{"productId":"$product","quantity":1}""")

        assertEquals(HttpStatusCode.Conflict, response.status)
        assertErrorBody(
            """{"code":"INSUFFICIENT_STOCK","shortages":[{"productId":"$product","name":"Missing Mug","available":0}]}""",
            response
        )
    }

    @Test
    fun `post rejects bad request bodies`() = serverTest {
        listOf(
            "{}",
            "not json",
            """{"quantity":1}""",
            """{"productId":"not-a-uuid","quantity":1}""",
            """{"productId":"$productA","quantity":"lots"}"""
        ).forEach { body ->
            assertEquals(HttpStatusCode.BadRequest, postItem(body = body).status)
        }
    }

    @Test
    fun `post returns not found for unknown cart`() = serverTest {
        val response = postItem(
            "/cart/${Uuid.random()}/items",
            """{"productId":"$productA","quantity":1}"""
        )

        assertEquals(HttpStatusCode.NotFound, response.status)
    }

    @Test
    fun `post rejects malformed cart id`() = serverTest {
        val response = postItem(
            "/cart/not-a-uuid/items",
            """{"productId":"$productA","quantity":1}"""
        )

        assertEquals(HttpStatusCode.BadRequest, response.status)
    }

    @Test
    fun `post returns conflict when the cart changes before the save`() {
        val repository = InterleavingCartRepository(apart.cartRepository())

        serverTest(repository) {
            repository.beforeNextSave = {
                repository.save(
                    CartItemQuantityUpdated(
                        id = cartId,
                        sequenceNumber = 3,
                        createdAt = addedAt,
                        productId = productA,
                        quantity = 3
                    )
                ).unwrap()
            }

            val response = postItem(body = """{"productId":"$productB","quantity":1}""")

            assertEquals(HttpStatusCode.Conflict, response.status)
            assertEquals(3, repository.findCart(cartId)?.version)
        }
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
    fun `patch accepts max quantity`() = serverTest {
        val response = patchQuantity(body = """{"quantity":${Cart.MAX_QUANTITY}}""")

        assertEquals(HttpStatusCode.OK, response.status)
    }

    @Test
    fun `patch returns conflict when increasing beyond the stock`() = serverTest { dependencies ->
        val product = ProductId.random()
        dependencies.saveProduct(product, "Limited Lamp", 2)
        val _ = postItem(body = """{"productId":"$product","quantity":1}""")

        val response = patchQuantity("/cart/$cartId/items/$product", """{"quantity":3}""")

        assertEquals(HttpStatusCode.Conflict, response.status)
        assertErrorBody(
            """{"code":"INSUFFICIENT_STOCK","shortages":[{"productId":"$product","name":"Limited Lamp","available":2}]}""",
            response
        )
    }

    @Test
    fun `patch can decrease when more is in the cart than is available`() = serverTest { dependencies ->
        val product = ProductId.random()
        dependencies.saveProduct(product, "Limited Lamp", 5)
        val _ = postItem(body = """{"productId":"$product","quantity":4}""")
        val _ = dependencies.reserve(CartId.random(), product, 4)

        val response = patchQuantity("/cart/$cartId/items/$product", """{"quantity":2}""")

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals(2, response.toCart().items.first { it.productId == product.value }.quantity)
    }

    @Test
    fun `cart changes return conflict during checkout`() = serverTest { dependencies ->
        val _ = dependencies.reserve(cartId, productA, 1)

        listOf(
            postItem(body = """{"productId":"$productB","quantity":1}"""),
            patchQuantity(body = """{"quantity":5}"""),
            client.delete("/cart/$cartId/items/$productA"),
            acknowledgeChanges(0)
        ).forEach { response ->
            assertEquals(HttpStatusCode.Conflict, response.status)
            assertErrorBody("""{"code":"CHECKOUT_IN_PROGRESS"}""", response)
        }

        // Version 3 is the checkout holding the cart
        assertEquals(3, dependencies.cartRepository.findCart(cartId)?.version)
    }

    @Test
    fun `patch rejects invalid quantities without storing them`() = serverTest { dependencies ->
        listOf(0, -1, Cart.MAX_QUANTITY + 1).forEach { quantity ->
            val response = patchQuantity(body = """{"quantity":$quantity}""")

            assertEquals(HttpStatusCode.BadRequest, response.status)
            assertErrorBody("""{"code":"INVALID_QUANTITY","quantity":$quantity}""", response)
        }

        assertEquals(2, dependencies.cartRepository.findCart(cartId)?.version)
    }

    @Test
    fun `patch rejects bad request bodies`() = serverTest {
        listOf("{}", "not json", """{"quantity":"lots"}""").forEach { body ->
            assertEquals(HttpStatusCode.BadRequest, patchQuantity(body = body).status)
        }
    }

    @Test
    fun `patch returns not found for unknown cart or product`() = serverTest {
        listOf(
            "/cart/${Uuid.random()}/items/$productA",
            "/cart/$cartId/items/${Uuid.random()}"
        ).forEach { path ->
            assertEquals(
                HttpStatusCode.NotFound,
                patchQuantity(path, """{"quantity":5}""").status
            )
        }
    }

    @Test
    fun `patch returns not found for missing item with invalid quantity`() = serverTest {
        val response = patchQuantity("/cart/$cartId/items/${Uuid.random()}", """{"quantity":0}""")

        assertEquals(HttpStatusCode.NotFound, response.status)
    }

    @Test
    fun `patch rejects malformed ids`() = serverTest {
        listOf(
            "/cart/not-a-uuid/items/$productA",
            "/cart/$cartId/items/not-a-uuid"
        ).forEach { path ->
            assertEquals(
                HttpStatusCode.BadRequest,
                patchQuantity(path, """{"quantity":5}""").status
            )
        }
    }

    @Test
    fun `patch returns conflict when the cart changes before the save`() {
        val repository = InterleavingCartRepository(apart.cartRepository())

        serverTest(repository) {
            repository.beforeNextSave = {
                repository.save(
                    CartItemQuantityUpdated(
                        id = cartId,
                        sequenceNumber = 3,
                        createdAt = addedAt,
                        productId = productA,
                        quantity = 3
                    )
                ).unwrap()
            }

            val response = patchQuantity(body = """{"quantity":5}""")

            assertEquals(HttpStatusCode.Conflict, response.status)

            val stored = repository.findCart(cartId)
            assertEquals(3, stored?.version)
            assertEquals(3, stored?.findItemByProductId(productA)?.quantity)
        }
    }

    @Test
    fun `delete removes item and stores it`() = serverTest { dependencies ->
        val response = client.delete("/cart/$cartId/items/$productA")

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals(listOf(productB.value), response.toCart().items.map { it.productId })

        val stored = dependencies.cartRepository.findCart(cartId)
        assertEquals(3, stored?.version)
        assertNull(stored?.findItemByProductId(productA))
    }

    @Test
    fun `delete returns not found when repeated`() = serverTest {
        client.delete("/cart/$cartId/items/$productA")

        assertEquals(HttpStatusCode.NotFound, client.delete("/cart/$cartId/items/$productA").status)
    }

    @Test
    fun `delete returns not found for unknown cart`() = serverTest {
        assertEquals(
            HttpStatusCode.NotFound,
            client.delete("/cart/${Uuid.random()}/items/$productA").status
        )
    }

    @Test
    fun `delete rejects malformed ids`() = serverTest {
        assertEquals(
            HttpStatusCode.BadRequest,
            client.delete("/cart/$cartId/items/not-a-uuid").status
        )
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
            ApiProduct(
                id = product.value,
                sku = "sku456",
                name = "Gadget",
                description = "A handy gadget",
                price = ApiMoney("10.00", "USD"),
                available = 0,
                photos = emptyList()
            ),
            products.single { it.id == product.value }
        )
    }

    @Test
    fun `get products subtracts reserved stock from what is available`() = serverTest { dependencies ->
        val product = ProductId.random()
        dependencies.saveProduct(product, "Limited Lamp", 7)
        val _ = dependencies.reserve(CartId.random(), product, 2)

        val products = client.get("/products").toProducts()

        assertEquals(5, products.single { it.id == product.value }.available)
    }

    @Test
    fun `get products counts expired stock as available without releasing it`() = serverTest { dependencies ->
        val product = ProductId.random()
        dependencies.saveProduct(product, "Limited Lamp", 7)
        val reservation = ReservationRequest(
            id = ReservationId.random(),
            holder = "cart-1",
            lines = listOf(ReservationLine(product, 2)),
            expiresAt = now() - 1.minutes
        )
        val _ = dependencies.inventory.reserve(reservation, now()).unwrap()

        val products = client.get("/products").toProducts()

        assertEquals(7, products.single { it.id == product.value }.available)
        assertEquals(2, dependencies.inventoryRepository.findItem(product)?.reserved)
        assertEquals(
            ReservationStatus.Active,
            dependencies.inventory.findReservation(reservation.id)?.status
        )
    }

    @Test
    fun `seeded products have unique skus`() = seededServerTest {
        val products = client.get("/products").toProducts()

        assertEquals(12, products.size)
        assertEquals(12, products.map { it.sku }.toSet().size)
    }

    @Test
    fun `seeded stock shows healthy, low and out of stock products`() = seededServerTest {
        val available = client.get("/products").toProducts().map { it.available }

        assertTrue(available.any { it >= 10 })
        assertTrue(available.any { it in 1..3 })
        assertEquals(1, available.count { it == 0 })
    }

    @Test
    fun `cart changes return product details for every item`() = serverTest { dependencies ->
        val newProduct = ProductId.random()
        dependencies.saveProduct(newProduct, "Product C")

        val added = postItem(body = """{"productId":"$newProduct","quantity":1}""").toCart()
        assertEquals(setOf("Product A", "Product B", "Product C"), added.items.map { it.name }.toSet())

        val patched = patchQuantity(body = """{"quantity":5}""").toCart()
        assertEquals(setOf("Product A", "Product B", "Product C"), patched.items.map { it.name }.toSet())

        val removed = client.delete("/cart/$cartId/items/$newProduct").toCart()
        assertEquals(setOf("Product A", "Product B"), removed.items.map { it.name }.toSet())
    }

    @Test
    fun `events replays recent events and streams new ones`() = serverTest { dependencies ->
        val newProduct = ProductId.random()
        dependencies.saveProduct(newProduct)
        val received = mutableListOf<ServerSentEvent>()
        val sseClient = createClient { install(SSE) }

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
            listOf("$cartId:0", "$cartId:1", "$cartId:2", "$cartId:3"),
            received.map { it.id }
        )
        assertEquals("CartCreated", received.first().eventType)

        val added = received.last()
        assertEquals("$cartId:3", added.id)
        assertEquals("CartItemAdded", added.eventType)

        val event = commerceObjectMapper.readValue(added.data, ApiEvent.CartItemAdded::class.java)
        assertEquals("CartItemAdded", event.type)
        assertEquals(cartId.value, event.cartId)
        assertEquals(3, event.sequenceNumber)
        assertEquals(newProduct.value, event.productId)
        assertEquals(3, event.quantity)
    }

    @Test
    fun `events replays recent stock changes and streams new ones`() = serverTest { dependencies ->
        val received = mutableListOf<ServerSentEvent>()
        val sseClient = createClient { install(SSE) }
        var started = false

        // The replay holds the newest stock events in each partition, which include this test's 2
        // receipts. Products are kept in order, but the partitions are interleaved however they arrive.
        sseClient.sse("/events") {
            val _ = incoming
                // A heartbeat has no data, but the client gives it the last event's ID, as SSE says
                .filter { it.data != null && it.id?.startsWith("inventory:") == true }
                .first { event ->
                    received.add(event)
                    val ids = received.map { it.id }
                    if (!started && "inventory:$productA:1" in ids && "inventory:$productB:1" in ids) {
                        started = true
                        val _ = startCheckout()
                    }
                    received.count { it.eventType == "StockReserved" } == 2
                }
        }

        val receipts = received.filter { it.id == "inventory:$productA:1" || it.id == "inventory:$productB:1" }
        assertEquals(listOf("StockReceived", "StockReceived"), receipts.map { it.eventType })

        val checkout = dependencies.checkoutService.findActive(cartId).unwrap()
        val reserved = received.filter { it.eventType == "StockReserved" }
        assertEquals(
            setOf("inventory:$productA:2", "inventory:$productB:2"),
            reserved.map { it.id }.toSet()
        )

        val event = commerceObjectMapper.readValue(
            reserved.single { it.id == "inventory:$productB:2" }.data,
            ApiEvent.StockReserved::class.java
        )
        assertEquals("StockReserved", event.type)
        assertEquals(productB.value, event.productId)
        assertEquals(2, event.sequenceNumber)
        assertEquals(2, event.quantity)
        assertEquals(checkout?.checkout?.reservationId?.value, event.reservationId)
    }

    @Test
    fun `events reports why a checkout ended and that its stock was released`() = serverTest {
        val checkout = startCheckout()
        val _ = client.post("/checkout/${checkout.id}/cancel")
        val received = mutableListOf<ServerSentEvent>()

        createClient { install(SSE) }.sse("/events") {
            incoming.filter { it.eventType == "StockReleased" || it.eventType == "CheckoutEnded" }
                .take(3)
                .collect { received.add(it) }
        }

        val ended = commerceObjectMapper.readValue(
            received.single { it.eventType == "CheckoutEnded" }.data,
            ApiEvent.CheckoutEnded::class.java
        )
        assertEquals(checkout.id, ended.checkoutId)
        assertEquals("CANCELLED", ended.reason)
        // Inventory only knows that it was asked to let the stock go, not why
        val released = commerceObjectMapper.readValue(
            received.first { it.eventType == "StockReleased" }.data,
            ApiEvent.StockReleased::class.java
        )
        assertEquals("REQUESTED", released.reason)
    }

    @Test
    fun `events reports the cart being checked out`() = serverTest {
        val checkout = startCheckout()
        val _ = completeCheckout(checkout.id)
        val received = mutableListOf<ServerSentEvent>()

        createClient { install(SSE) }.sse("/events") {
            incoming.filter { it.eventType == "CartCheckedOut" }.take(1).collect { received.add(it) }
        }

        // Version 3 is the checkout holding the cart
        assertEquals("$cartId:4", received.single().id)

        val event = commerceObjectMapper.readValue(received.single().data, ApiEvent.CartCheckedOut::class.java)
        assertEquals("CartCheckedOut", event.type)
        assertEquals(cartId.value, event.cartId)
        assertEquals(checkout.id, event.checkoutId)
    }

    @Test
    fun `events reports payments and their failures`() = serverTest {
        val checkout = startCheckout()
        val _ = completeCheckout(checkout.id, "pm_card_chargeDeclined")
        val _ = completeCheckout(checkout.id)
        val received = mutableListOf<ServerSentEvent>()

        createClient { install(SSE) }.sse("/events") {
            incoming.filter { it.eventType?.startsWith("Payment") == true }.take(3).collect { received.add(it) }
        }

        // Failures and successes are separate flows, so they can arrive in either order
        assertEquals(
            setOf("PaymentFailed", "PaymentAuthorized", "PaymentCaptured"),
            received.map { it.eventType }.toSet()
        )
        // Each is named by the call it answered, so none is dropped as a duplicate
        assertEquals(3, received.mapNotNull { it.id?.removePrefix("payment:") }.toSet().size)
        val failed = commerceObjectMapper.readValue(
            received.single { it.eventType == "PaymentFailed" }.data,
            ApiEvent.PaymentFailed::class.java
        )
        assertEquals(checkout.id.toString(), failed.reference)
        assertEquals("DECLINED", failed.error)
        assertEquals("CARD_DECLINED", failed.reason)
    }

    /** Events carry their type in the data, so a heartbeat, which has no data, has none */
    private val ServerSentEvent.eventType: String?
        get() = data?.let { commerceObjectMapper.readTree(it)["type"].asText() }

    @Test
    fun `events are sent as one kind of message with their type in the data`() = serverTest {
        val received = mutableListOf<ServerSentEvent>()
        val types = setOf("CartCreated", "CartItemAdded", "StockReceived", "ProductCreated")

        // The replay holds the cart's events, and the newest stock and product events in each
        // partition, which arrive in no particular order, and can include others, such as a seeded
        // product's photo
        createClient { install(SSE) }.sse("/events") {
            val _ = incoming.filter { it.data != null }.first { event ->
                received.add(event)
                received.map { it.eventType }.containsAll(types)
            }
        }

        assertEquals(setOf(null), received.map { it.event }.toSet())
    }

    @Test
    fun `an event holds only the fields that its type has`() = serverTest { dependencies ->
        val product = ProductId.random()
        dependencies.saveProduct(product, "Lamp", 0)
        val received = mutableListOf<ServerSentEvent>()

        createClient { install(SSE) }.sse("/events") {
            incoming
                .filter { it.id == "product:$product:0" }
                .take(1)
                .collect { received.add(it) }
        }

        val fields = commerceObjectMapper.readTree(received.single().data).fieldNames().asSequence().toSet()
        assertEquals(
            setOf("type", "productId", "sequenceNumber", "createdAt", "sku", "name", "description", "price"),
            fields
        )
    }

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
        assertEquals(expected, client.get("/cart/$cartId").toCart().items.single { it.productId == productA.value }.photos)
        val served = client.get("/photos/$photo")
        assertEquals(HttpStatusCode.OK, served.status)
        assertEquals(ContentType.Image.PNG, served.contentType())
        assertEquals("public, max-age=31536000, immutable", served.headers[HttpHeaders.CacheControl])
        assertContentEquals(bytes, served.bodyAsBytes())
    }

    @Test
    fun `photos can be reordered and removed, and a stale version is a conflict`() = serverTest {
        val first = uploadPhoto()
        val second = uploadPhoto()
        val _ = addPhoto(productA, version = 0, first)
        val _ = addPhoto(productA, version = 1, second)

        val reordered = sendJson(HttpMethod.Put, "/admin/products/$productA/photos", """{"version":2,"photos":["$second","$first"]}""")
        val removed = sendJson(HttpMethod.Post, "/admin/products/$productA/photos/$second/remove", """{"version":3}""")
        val stale = sendJson(HttpMethod.Post, "/admin/products/$productA/photos/$first/remove", """{"version":3}""")

        assertEquals(listOf(second, first), reordered.toAdminProduct().photos.map { it.id })
        assertEquals(listOf(first), removed.toAdminProduct().photos.map { it.id })
        assertEquals(HttpStatusCode.Conflict, stale.status)
        assertErrorBody("""{"code":"PRODUCT_CHANGED"}""", stale)
    }

    @Test
    fun `photo requests that can't be done say why`() = serverTest {
        val photo = uploadPhoto()
        val _ = addPhoto(productA, version = 0, photo)
        val unknown = Uuid.random()

        val notAPhoto = client.post("/admin/photos") { setBody("GIF89a".toByteArray()) }
        val tooLarge = client.post("/admin/photos") { setBody(pngBytes(size = DomainPhoto.MAX_SIZE)) }
        val neverUploaded = addPhoto(productA, version = 1, unknown)
        val twice = addPhoto(productA, version = 1, photo)
        val badOrder = sendJson(HttpMethod.Put, "/admin/products/$productA/photos", """{"version":1,"photos":["$unknown"]}""")
        val notOnProduct = sendJson(HttpMethod.Post, "/admin/products/$productA/photos/$unknown/remove", """{"version":1}""")

        assertErrorBody("""{"code":"UNSUPPORTED_PHOTO_TYPE"}""", notAPhoto)
        assertErrorBody("""{"code":"PHOTO_TOO_LARGE","maxSize":${DomainPhoto.MAX_SIZE}}""", tooLarge)
        assertErrorBody("""{"code":"PHOTOS_NOT_FOUND","photoIds":["$unknown"]}""", neverUploaded)
        assertErrorBody("""{"code":"PHOTO_ALREADY_ADDED"}""", twice)
        assertErrorBody("""{"code":"INVALID_PHOTO_ORDER"}""", badOrder)
        assertErrorBody("""{"code":"PHOTO_NOT_ON_PRODUCT"}""", notOnProduct)
        assertEquals(
            listOf(HttpStatusCode.BadRequest, HttpStatusCode.BadRequest, HttpStatusCode.BadRequest, HttpStatusCode.Conflict, HttpStatusCode.BadRequest, HttpStatusCode.Conflict),
            listOf(notAPhoto, tooLarge, neverUploaded, twice, badOrder, notOnProduct).map { it.status }
        )
        assertEquals(HttpStatusCode.NotFound, client.get("/photos/$unknown").status)
    }

    @Test
    fun `failed requests reach the operations topic`() = serverTest { dependencies ->
        val unknown = Uuid.random()

        val _ = client.get("/cart/$unknown")
        val _ = client.post("/checkout/$unknown/cancel")
        val _ = sendJson(HttpMethod.Post, "/admin/products/$unknown/stock/receive", """{"quantity":1}""")

        val errors = dependencies.topics.operations.types()
        assertEquals(listOf("CartRefused", "CheckoutRefused", "ProductRefused"), errors.sorted())
    }

    @Test
    fun `a request's correlation ID comes back with it and is on the events and errors it caused`() = serverTest { dependencies ->
        val correlationId = CorrelationId.random()

        val added = client.post("/cart/$cartId/items") {
            header(HttpHeaders.XCorrelationId, correlationId.toString())
            contentType(ContentType.Application.Json)
            setBody("""{"productId":"$productA","quantity":1}""")
        }
        val refused = client.get("/cart/${Uuid.random()}")

        assertEquals(correlationId.toString(), added.headers[HttpHeaders.XCorrelationId])
        val refusedId = assertNotNull(refused.headers[HttpHeaders.XCorrelationId]?.let(CorrelationId::parse))
        assertEquals(1, dependencies.topics.carts.readAll().toList().count { it.correlationId == correlationId })
        assertEquals(
            listOf("CartRefused"),
            dependencies.topics.operations.readAll().toList().filter { it.correlationId == refusedId }.map { it.event.unwrap().type }
        )
    }

    @Test
    fun `a checkout's correlation ID reaches what other contexts do because of it`() = serverTest { dependencies ->
        val checkout = startCheckout()
        val correlationId = CorrelationId.random()

        val _ = client.post("/checkout/${checkout.id}/complete") {
            header(HttpHeaders.XCorrelationId, correlationId.toString())
            contentType(ContentType.Application.Json)
            setBody(succeedingCardBody)
        }

        // Inventory commits the stock when it hears of the sale, a moment after the request
        withTimeout(10.seconds) {
            while (dependencies.topics.stock.readAll().toList().none { it.correlationId == correlationId }) {
                delay(50)
            }
        }
    }

    private fun revenueOf(event: ServerSentEvent): ApiRevenue =
        commerceObjectMapper.readValue(event.data, ApiRevenue::class.java)

    @Test
    fun `admin revenue sends the total and then each new one`() = serverTest {
        val received = mutableListOf<ServerSentEvent>()

        createClient { install(SSE) }.sse("/admin/revenue") {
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

    @Test
    fun `admin revenue gives a new client the total so far`() = serverTest {
        val checkout = startCheckout()
        val _ = completeCheckout(checkout.id)
        val received = mutableListOf<ServerSentEvent>()

        createClient { install(SSE) }.sse("/admin/revenue") {
            incoming
                .filter { it.data != null && revenueOf(it).total.amount != "0.00" }
                .take(1)
                .collect { received.add(it) }
        }

        assertEquals(ApiRevenue(ApiMoney("30.00", "USD")), revenueOf(received.single()))
    }

    @Test
    fun `admin revenue uses the prices fixed at checkout, and retrying or cancelling adds nothing`() = serverTest { dependencies ->
        val checkout = startCheckout()
        dependencies.changePrice(productA, 9999)
        val _ = completeCheckout(checkout.id)
        val _ = completeCheckout(checkout.id)
        val _ = client.post("/checkout/${checkout.id}/cancel")
        val received = mutableListOf<ServerSentEvent>()

        createClient { install(SSE) }.sse("/admin/revenue") {
            incoming
                .filter { it.data != null && revenueOf(it).total.amount != "0.00" }
                .take(1)
                .collect { received.add(it) }
        }

        assertEquals(ApiRevenue(ApiMoney("30.00", "USD")), revenueOf(received.single()))
        assertEquals(1, dependencies.orderRepository.findPage(after = null, Page.SIZE).items.size)
    }

    private suspend fun ApplicationTestBuilder.adminOrders(): List<ApiOrder> =
        client.get("/admin/orders").toPage<ApiOrder>().items

    @Test
    fun `admin orders is empty before any sale`() = serverTest {
        assertEquals(emptyList(), adminOrders())
    }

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
    fun `a return request sent again starts one return, and sent with other items is 409`() = serverTest {
        val checkout = startCheckout()
        val _ = completeCheckout(checkout.id)
        val requestId = Uuid.random()
        fun request(quantity: Int) = """{"requestId":"$requestId","lines":[{"productId":"$productB","quantity":$quantity}]}"""

        val first = sendJson(HttpMethod.Post, "/admin/orders/${checkout.id}/returns", request(1))
        val again = sendJson(HttpMethod.Post, "/admin/orders/${checkout.id}/returns", request(1))
        val reused = sendJson(HttpMethod.Post, "/admin/orders/${checkout.id}/returns", request(2))

        assertEquals(HttpStatusCode.Created, first.status)
        assertEquals(HttpStatusCode.Created, again.status)
        assertEquals(1, commerceObjectMapper.readValue(again.bodyAsText(), ApiOrder::class.java).returns.size)
        assertEquals(HttpStatusCode.Conflict, reused.status)
        assertErrorBody("""{"code":"RETURN_REQUEST_REUSED"}""", reused)
    }

    @Test
    fun `a return is refused when it returns nothing, too much or an unknown order`() = serverTest {
        val checkout = startCheckout()
        val _ = completeCheckout(checkout.id)

        val nothing = sendJson(HttpMethod.Post, "/admin/orders/${checkout.id}/returns", """{"requestId":"${Uuid.random()}","lines":[]}""")
        assertEquals(HttpStatusCode.BadRequest, nothing.status)
        assertErrorBody("""{"code":"NOTHING_TO_RETURN"}""", nothing)

        val tooMany = sendJson(
            HttpMethod.Post,
            "/admin/orders/${checkout.id}/returns",
            """{"requestId":"${Uuid.random()}","lines":[{"productId":"$productB","quantity":3}]}"""
        )
        assertEquals(HttpStatusCode.BadRequest, tooMany.status)
        assertErrorBody("""{"code":"RETURN_EXCEEDS_PURCHASE","productId":"$productB","returnable":2}""", tooMany)

        val unknown = sendJson(
            HttpMethod.Post,
            "/admin/orders/${OrderId.random()}/returns",
            """{"requestId":"${Uuid.random()}","lines":[{"productId":"$productB","quantity":1}]}"""
        )
        assertEquals(HttpStatusCode.NotFound, unknown.status)
        assertEquals(emptyList(), adminOrders().single().returns)
    }

    @Test
    fun `only a completed checkout places an order, and only once`() = serverTest {
        val cancelled = startCheckout()
        val _ = client.post("/checkout/${cancelled.id}/cancel")
        assertEquals(emptyList(), adminOrders())

        val completed = startCheckout()
        val _ = completeCheckout(completed.id)
        val _ = completeCheckout(completed.id)

        assertEquals(listOf(completed.id), adminOrders().map { it.id })
    }

    @Test
    fun `events reports an order being placed`() = serverTest {
        val checkout = startCheckout()
        val _ = completeCheckout(checkout.id)
        val received = mutableListOf<ServerSentEvent>()

        createClient { install(SSE) }.sse("/events") {
            incoming.filter { it.eventType == "OrderPlaced" }.take(1).collect { received.add(it) }
        }

        assertEquals("order:${checkout.id}:0", received.single().id)
        val event = commerceObjectMapper.readValue(received.single().data, ApiEvent.OrderPlaced::class.java)
        assertEquals(checkout.id, event.orderId)
        assertEquals(cartId.value, event.cartId)
        assertEquals(ApiMoney("30.00", "USD"), event.total)
        assertEquals(2, event.lines.size)
    }

    private val translatedBody =
        """"translations":{"en":{"name":"Lamp","description":"A lamp"},"es":{"name":"Lámpara","description":"Una lámpara"}}"""

    /** Saves [id] with English and Spanish text */
    private suspend fun ApplicationTestBuilder.translate(id: ProductId) {
        val response = sendJson(
            HttpMethod.Put,
            "/admin/products/$id",
            """{"version":0,$translatedBody,"attributes":[],"price":"10.00"}"""
        )
        assertEquals(HttpStatusCode.OK, response.status)
    }

    private suspend fun ApplicationTestBuilder.nameOf(id: ProductId, acceptLanguage: String?): String {
        val response = client.get("/products") {
            acceptLanguage?.let { header(HttpHeaders.AcceptLanguage, it) }
        }
        return response.toProducts().single { it.id == id.value }.name
    }

    @Test
    fun `products come in the language that the client asks for`() = serverTest {
        translate(productA)

        val response = client.get("/products") { header(HttpHeaders.AcceptLanguage, "es") }
        val product = response.toProducts().single { it.id == productA.value }

        assertEquals("Lámpara", product.name)
        assertEquals("Una lámpara", product.description)
    }

    @Test
    fun `the language falls back from a region and then to the default`() = serverTest {
        translate(productA)

        assertEquals("Lámpara", nameOf(productA, "es-MX"))
        assertEquals("Lamp", nameOf(productA, "fr"))
        assertEquals("Lamp", nameOf(productA, "*"))
        assertEquals("Lamp", nameOf(productA, null))
    }

    @Test
    fun `a client's languages are tried in order of preference`() = serverTest {
        translate(productA)

        assertEquals("Lámpara", nameOf(productA, "fr, es;q=0.8, en;q=0.5"))
        assertEquals("Lamp", nameOf(productA, "es;q=0.5, en;q=0.9"))
    }

    @Test
    fun `a product with no translation still has text in every language`() = serverTest {
        assertEquals("Product A", nameOf(productA, "es"))
    }

    @Test
    fun `products are in order of their names in the reader's language`() = serverTest { dependencies ->
        listOf("Zapato" to "C", "Árbol" to "A", "Barco" to "B").forEachIndexed { index, (spanish, english) ->
            val _ = dependencies.adminService.createProduct(
                sku = "SORT-$index",
                texts = ProductTranslations.of(
                    mapOf(
                        ProductTranslations.DEFAULT_LOCALE to ProductText.of(english, "A description").unwrap(),
                        Locale.forLanguageTag("es") to ProductText.of(spanish, "A description").unwrap()
                    )
                ).unwrap().toInput(),
                attributes = emptyMap(),
                price = cents(100)
            ).unwrap()
        }

        fun names(products: List<ApiProduct>) = products.filter { it.sku.startsWith("SORT-") }.map { it.name }

        assertEquals(
            listOf("Árbol", "Barco", "Zapato"),
            names(client.get("/products") { header(HttpHeaders.AcceptLanguage, "es") }.toProducts())
        )
        assertEquals(listOf("A", "B", "C"), names(client.get("/products").toProducts()))
    }

    @Test
    fun `following next reads every product once, a page at a time`() = serverTest { dependencies ->
        repeat(Page.SIZE + 5) { index ->
            dependencies.productRepository.saveNew(ProductId.random(), sku = "PAGE-${index.toString().padStart(3, '0')}")
        }

        val first = client.get("/products").toPage<ApiProduct>()
        val next = assertNotNull(first.next)
        val second = client.get("/products") { parameter("after", next) }.toPage<ApiProduct>()

        assertEquals(Page.SIZE, first.items.size)
        assertNull(second.next)
        val skus = (first.items + second.items).map { it.sku }
        val names = (first.items + second.items).map { it.name }
        assertEquals(names.sortedBy { it.lowercase() }, names)
        assertEquals(skus.distinct(), skus)
        assertTrue(skus.containsAll(List(Page.SIZE + 5) { "PAGE-${it.toString().padStart(3, '0')}" }))
    }

    @Test
    fun `products are found by the start of their SKU or of a word of their name`() = serverTest { dependencies ->
        // Words that none of the seeded products have
        dependencies.productRepository.saveNew(ProductId.random(), name = "Quokka lamp", sku = "QUOKKA-1")
        dependencies.productRepository.saveNew(ProductId.random(), name = "Wombat chair", sku = "WOMBAT-1")

        suspend fun found(path: String, query: String) =
            client.get(path) { parameter("q", query) }.toPage<ApiProduct>().items.map { it.sku }

        assertEquals(listOf("QUOKKA-1"), found("/products", "quok"))
        assertEquals(listOf("WOMBAT-1"), found("/products", "wombat-"))
        assertEquals(listOf("QUOKKA-1"), client.get("/admin/products") { parameter("q", "QUOKKA LA") }.toPage<ApiAdminProduct>().items.map { it.sku })
        assertEquals(emptyList(), found("/products", "sofa"))
    }

    @Test
    fun `a product is found by its name in any language and shown in the reader's`() = serverTest { dependencies ->
        val _ = dependencies.adminService.createProduct(
            sku = "QUOKKA-1",
            texts = ProductTranslations.of(
                mapOf(
                    ProductTranslations.DEFAULT_LOCALE to ProductText.of("Quokka lamp", "A lamp").unwrap(),
                    Locale.forLanguageTag("es") to ProductText.of("Lámpara de quokka", "Una lámpara").unwrap()
                )
            ).unwrap().toInput(),
            attributes = emptyMap(),
            price = cents(100)
        ).unwrap()

        val found = client.get("/products") { parameter("q", "lampara de quo") }.toProducts()

        assertEquals(listOf("Quokka lamp"), found.map { it.name })
    }

    @Test
    fun `following next keeps to what the query matches`() = serverTest { dependencies ->
        repeat(Page.SIZE + 5) { index ->
            dependencies.productRepository.saveNew(ProductId.random(), name = "Quokka $index", sku = "QUOKKA-$index")
        }

        val first = client.get("/products") { parameter("q", "quokka") }.toPage<ApiProduct>()
        val second = client.get("/products") {
            parameter("q", "quokka")
            parameter("after", assertNotNull(first.next))
        }.toPage<ApiProduct>()

        assertNull(second.next)
        val skus = (first.items + second.items).map { it.sku }
        assertEquals(List(Page.SIZE + 5) { "QUOKKA-$it" }.toSet(), skus.toSet())
        assertEquals(skus.distinct(), skus)
    }

    @Test
    fun `a query longer than the limit is a bad request naming it`() = serverTest {
        listOf("/products", "/admin/products").forEach { path ->
            val response = client.get(path) { parameter("q", "a".repeat(ProductQuery.MAX_LENGTH + 1)) }

            assertEquals(HttpStatusCode.BadRequest, response.status, path)
            assertErrorBody(
                """{"code":"INVALID_QUERY","problems":[{"field":"q","error":"MAX_LENGTH_EXCEEDED","expected":200,"actual":201}]}""",
                response
            )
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
    fun `an attribute filter that isn't an ID and a value is a bad request naming it`() = serverTest {
        val response = client.get("/products") { parameter("attribute", "color:Blue") }

        assertEquals(HttpStatusCode.BadRequest, response.status)
        assertErrorBody(
            """{"code":"INVALID_QUERY","problems":[{"field":"attribute","error":"INVALID_UUID","actual":"color"}]}""",
            response
        )
    }

    @Test
    fun `a product with values for an attribute that doesn't exist is a bad request`() = serverTest {
        val unknown = Uuid.random()
        val response = sendJson(
            HttpMethod.Post,
            "/admin/products",
            """{"sku":"NEW-1","translations":{"en":{"name":"Lamp","description":"A lamp"}},""" +
                """"attributes":[{"attributeId":"$unknown","values":["Blue"]}],"price":"1.00"}"""
        )

        assertEquals(HttpStatusCode.BadRequest, response.status)
        assertErrorBody("""{"code":"ATTRIBUTES_NOT_FOUND","attributeIds":["$unknown"]}""", response)
    }

    @Test
    fun `renaming an attribute from a stale version is a conflict`() = serverTest {
        val color = createAttribute("""{"names":{"en":"Shade"}}""")
        val renamed = sendJson(HttpMethod.Put, "/admin/attributes/${color.id}", """{"version":0,"names":{"en":"Color"}}""")
        val stale = sendJson(HttpMethod.Put, "/admin/attributes/${color.id}", """{"version":0,"names":{"en":"Hue"}}""")

        assertEquals(HttpStatusCode.OK, renamed.status)
        assertEquals(HttpStatusCode.Conflict, stale.status)
        assertErrorBody("""{"code":"ATTRIBUTE_CHANGED"}""", stale)
        assertEquals("Color", client.get("/admin/attributes").toPage<ApiAttribute>().items.single { it.id == color.id }.name)
    }

    @Test
    fun `an attribute without an English name is a bad request naming it`() = serverTest {
        val response = sendJson(HttpMethod.Post, "/admin/attributes", """{"names":{"es":"Color"}}""")

        assertEquals(HttpStatusCode.BadRequest, response.status)
        assertErrorBody(
            """{"code":"INVALID_ATTRIBUTE","problems":[{"field":"names","error":"MISSING_KEY","expected":"en"}]}""",
            response
        )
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
    fun `a cursor that can't be read is a bad request`() = serverTest {
        listOf("/products", "/admin/products", "/admin/orders").forEach { path ->
            val response = client.get(path) { parameter("after", "not a cursor!") }

            assertEquals(HttpStatusCode.BadRequest, response.status, path)
        }
    }

    @Test
    fun `the cart and checkout come in the language asked for`() = serverTest {
        translate(productA)

        val cart = client.get("/cart/$cartId") { header(HttpHeaders.AcceptLanguage, "es") }.toCart()
        assertEquals("Lámpara", cart.items.single { it.productId == productA.value }.name)
        assertEquals("Una lámpara", cart.items.single { it.productId == productA.value }.description)

        val checkout = client.post("/cart/$cartId/checkout") { header(HttpHeaders.AcceptLanguage, "es") }.toCheckout()
        assertEquals("Lámpara", checkout.items.single { it.productId == productA.value }.name)
    }

    @Test
    fun `stock errors name the product in the language asked for`() = serverTest { dependencies ->
        val product = ProductId.random()
        dependencies.saveProduct(product, "Lamp", 1)
        translate(product)

        val response = client.post("/cart/$cartId/items") {
            header(HttpHeaders.AcceptLanguage, "es")
            contentType(ContentType.Application.Json)
            setBody("""{"productId":"$product","quantity":5}""")
        }

        assertEquals(HttpStatusCode.Conflict, response.status)
        assertTrue(response.bodyAsText().contains(""""name":"Lámpara""""), response.bodyAsText())
    }

    @Test
    fun `admin products include every translation for editing`() = serverTest {
        translate(productA)

        val response = client.get("/admin/products") { header(HttpHeaders.AcceptLanguage, "es") }
        val product = response.toPage<ApiAdminProduct>().items.single { it.id == productA.value }

        assertEquals("Lámpara", product.name)
        assertEquals(
            mapOf(
                "en" to ApiProductText("Lamp", "A lamp"),
                "es" to ApiProductText("Lámpara", "Una lámpara")
            ),
            product.translations
        )
    }

    @Test
    fun `saving without a translation removes it`() = serverTest {
        translate(productA)

        val response = sendJson(
            HttpMethod.Put,
            "/admin/products/$productA",
            """{"version":1,"translations":{"en":{"name":"Lamp","description":"A description"}},"attributes":[],"price":"10.00"}"""
        )

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals(setOf("en"), response.toAdminProduct().translations.keys)
        assertEquals("Lamp", nameOf(productA, "es"))
    }

    @Test
    fun `saving reports a missing default language and an invalid language`() = serverTest {
        val noDefault = sendJson(
            HttpMethod.Put,
            "/admin/products/$productA",
            """{"version":0,"translations":{"es":{"name":"Lámpara","description":"A description"}},"attributes":[],"price":"0.01"}"""
        )
        assertEquals(HttpStatusCode.BadRequest, noDefault.status)
        assertEquals(
            """{"problems":[{"field":"translations","expected":"en","error":"MISSING_KEY"}],"code":"INVALID_PRODUCT"}""",
            noDefault.bodyAsText()
        )

        val badLanguage = sendJson(
            HttpMethod.Put,
            "/admin/products/$productA",
            """{"version":0,"translations":{"en":{"name":"Lamp","description":"A description"},"not a language":{"name":"Lamp","description":"A description"}},"attributes":[],"price":"0.01"}"""
        )
        assertEquals(HttpStatusCode.BadRequest, badLanguage.status)
        assertEquals(
            """{"problems":[{"field":"translations.not a language","tag":"not a language","error":"MALFORMED_LANGUAGE_TAG"}],"code":"INVALID_PRODUCT"}""",
            badLanguage.bodyAsText()
        )
    }

    @Test
    fun `an order keeps every translation as it was`() = serverTest {
        translate(productA)
        val checkout = startCheckout()
        val _ = completeCheckout(checkout.id)
        val _ = sendJson(
            HttpMethod.Put,
            "/admin/products/$productA",
            """{"version":1,"translations":{"en":{"name":"Renamed","description":"A description"},"es":{"name":"Renombrada","description":"A description"}},"attributes":[],"price":"0.01"}"""
        )

        val orders = client.get("/admin/orders") { header(HttpHeaders.AcceptLanguage, "es") }.bodyAsText()
        val english = adminOrders().single().lines.single { it.productId == productA.value }

        assertTrue(orders.contains("Lámpara"), orders)
        assertEquals("Lamp", english.name)
    }

    @Test
    fun `the event stream shows products in the default language`() = serverTest {
        translate(productA)
        val received = mutableListOf<ServerSentEvent>()

        createClient { install(SSE) }.sse("/events", { header(HttpHeaders.AcceptLanguage, "es") }) {
            incoming.filter { it.eventType == "ProductUpdated" }.take(1).collect { received.add(it) }
        }

        val event = commerceObjectMapper.readValue(received.single().data, ApiEvent.ProductUpdated::class.java)
        assertEquals("Lamp", event.name)
    }

    @Test
    fun `seeded products are all translated into Spanish`() = seededServerTest {
        val english = client.get("/products").toProducts().associateBy { it.id }
        val spanish = client.get("/products") { header(HttpHeaders.AcceptLanguage, "es") }.toProducts()

        assertEquals(12, spanish.size)
        spanish.forEach { product ->
            assertNotEquals(english.getValue(product.id).name, product.name)
            assertNotEquals(english.getValue(product.id).description, product.description)
        }
    }

    @Test
    fun `a malformed Accept-Language header falls back to the default rather than failing`() = serverTest {
        translate(productA)

        val response = client.get("/products") { header(HttpHeaders.AcceptLanguage, "not a range!!") }

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals("Lamp", response.toProducts().single { it.id == productA.value }.name)
    }

    @Test
    fun `a tag with no language is rejected by the product`() = serverTest {
        val response = sendJson(
            HttpMethod.Put,
            "/admin/products/$productA",
            """{"version":0,"translations":{"en":{"name":"Lamp","description":"A description"},"und":{"name":"Lamp","description":"A description"}},"attributes":[],"price":"1.00"}"""
        )

        assertEquals(HttpStatusCode.BadRequest, response.status)
        assertEquals(
            """{"problems":[{"field":"translations.und","actual":"und","error":"NO_LANGUAGE"}],"code":"INVALID_PRODUCT"}""",
            response.bodyAsText()
        )
    }

    @Test
    fun `a malformed tag on a new product is the service's error, like the product's others`() = serverTest { dependencies ->
        val response = sendJson(
            HttpMethod.Post,
            "/admin/products",
            """{"sku":"NEW-1","translations":{"en":{"name":"Lamp","description":"A description"},"en_US":{"name":"Lamp","description":"A description"}},"attributes":[],"price":"1.00"}"""
        )

        assertEquals(HttpStatusCode.BadRequest, response.status)
        assertEquals(
            """{"problems":[{"field":"translations.en_US","tag":"en_US","error":"MALFORMED_LANGUAGE_TAG"}],"code":"INVALID_PRODUCT"}""",
            response.bodyAsText()
        )
        assertEquals(listOf("InvalidProduct"), dependencies.topics.operations.types())
    }

    @Test
    fun `a tag that is only partly well formed is rejected rather than truncated`() = serverTest {
        val response = sendJson(
            HttpMethod.Put,
            "/admin/products/$productA",
            """{"version":0,"translations":{"en":{"name":"Lamp","description":"A description"},"es-MX-!!":{"name":"Lámpara","description":"A description"}},"attributes":[],"price":"1.00"}"""
        )

        assertEquals(HttpStatusCode.BadRequest, response.status)
        assertEquals(
            """{"problems":[{"field":"translations.es-MX-!!","tag":"es-MX-!!","error":"MALFORMED_LANGUAGE_TAG"}],"code":"INVALID_PRODUCT"}""",
            response.bodyAsText()
        )
    }

    @Test
    fun `tags are written in their standard case`() = serverTest {
        val response = sendJson(
            HttpMethod.Put,
            "/admin/products/$productA",
            """{"version":0,"translations":{"EN":{"name":"Lamp","description":"A description"},"es-mx":{"name":"Lamparita","description":"A description"}},"attributes":[],"price":"1.00"}"""
        )

        assertEquals(setOf("en", "es-MX"), response.toAdminProduct().translations.keys)
        assertEquals("Lamparita", nameOf(productA, "es-MX"))
        assertEquals("Lamparita", nameOf(productA, "es-mx"))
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
    fun `root still serves the shop rather than the admin page`() = serverTest {
        assertTrue(client.get("/").bodyAsText().contains("/main.js"))
    }

    @Test
    fun `get admin product finds one product, and 404 for one that doesn't exist`() = serverTest {
        val response = client.get("/admin/products/$productA")
        val unknown = client.get("/admin/products/${ProductId.random()}")

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals(productA.value, response.toAdminProduct().id)
        assertEquals(HttpStatusCode.NotFound, unknown.status)
        assertEquals("", unknown.bodyAsText())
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
    fun `post admin products reports every problem`() = serverTest {
        val description = "x".repeat(Product.MAX_DESCRIPTION_LENGTH + 1)
        val response = sendJson(
            HttpMethod.Post,
            "/admin/products",
            """{"sku":"","translations":{"en":{"name":" ","description":"$description"},"en_US":{"name":"Lamp","description":"A description"}},"attributes":[],"price":"-0.01"}"""
        )

        assertEquals(HttpStatusCode.BadRequest, response.status)
        assertEquals(
            """{"problems":[""" +
                """{"field":"sku","error":"PATTERN_MISMATCH"},""" +
                """{"field":"translations.en.name","error":"REQUIRED"},""" +
                """{"field":"translations.en.description","expected":2000,"actual":2001,"error":"MAX_LENGTH_EXCEEDED"},""" +
                """{"field":"translations.en_US","tag":"en_US","error":"MALFORMED_LANGUAGE_TAG"},""" +
                """{"field":"price","actual":"-0.01","error":"NEGATIVE"}""" +
                """],"code":"INVALID_PRODUCT"}""",
            response.bodyAsText()
        )
    }

    @Test
    fun `put admin product reports every problem`() = serverTest {
        val response = sendJson(
            HttpMethod.Put,
            "/admin/products/$productA",
            """{"version":0,"translations":{"es":{"name":"","description":"A description"}},"attributes":[],"price":"19.999"}"""
        )

        assertEquals(HttpStatusCode.BadRequest, response.status)
        assertEquals(
            """{"problems":[""" +
                """{"field":"translations.es.name","error":"REQUIRED"},""" +
                """{"field":"price","expected":2,"actual":3,"error":"MAX_DECIMAL_PLACES_EXCEEDED"}""" +
                """],"code":"INVALID_PRODUCT"}""",
            response.bodyAsText()
        )
    }

    @Test
    fun `post admin products rejects a duplicate sku`() = serverTest {
        val response = sendJson(
            HttpMethod.Post,
            "/admin/products",
            """{"sku":"sku-$productA","translations":{"en":{"name":"Copy","description":"A description"}},"attributes":[],"price":"0.01"}"""
        )

        assertEquals(HttpStatusCode.Conflict, response.status)
        assertEquals("""{"sku":"sku-$productA","code":"DUPLICATE_SKU"}""", response.bodyAsText())
    }

    @Test
    fun `a price in dollars is read exactly`() = serverTest {
        val response = sendJson(
            HttpMethod.Post,
            "/admin/products",
            """{"sku":"NEW-1","translations":{"en":{"name":"Lamp","description":"A description"}},"attributes":[],"price":19.99}"""
        )

        assertEquals(HttpStatusCode.Created, response.status)
        assertEquals(ApiMoney("19.99", "USD"), response.toAdminProduct().price)
    }

    @Test
    fun `a fraction of a cent is rejected`() = serverTest {
        val response = sendJson(
            HttpMethod.Post,
            "/admin/products",
            """{"sku":"NEW-1","translations":{"en":{"name":"Lamp","description":"A description"}},"attributes":[],"price":"19.999"}"""
        )

        assertEquals(HttpStatusCode.BadRequest, response.status)
        assertEquals(
            """{"problems":[{"field":"price","expected":2,"actual":3,"error":"MAX_DECIMAL_PLACES_EXCEEDED"}],"code":"INVALID_PRODUCT"}""",
            response.bodyAsText()
        )
        assertTrue(client.get("/products").toProducts().none { it.sku == "NEW-1" })
    }

    @Test
    fun `a price with too many digits is rejected`() = serverTest {
        val response = sendJson(
            HttpMethod.Post,
            "/admin/products",
            """{"sku":"NEW-1","translations":{"en":{"name":"Lamp","description":"A description"}},"attributes":[],"price":"1e30"}"""
        )

        assertEquals(HttpStatusCode.BadRequest, response.status)
        assertEquals(
            """{"problems":[{"field":"price","expected":30,"actual":31,"error":"MAX_WHOLE_DIGITS_EXCEEDED"}],"code":"INVALID_PRODUCT"}""",
            response.bodyAsText()
        )
    }

    @Test
    fun `tags for the same language are each rejected rather than one replacing another`() = serverTest {
        val response = sendJson(
            HttpMethod.Post,
            "/admin/products",
            """{"sku":"NEW-1","translations":{"en":{"name":"Lamp","description":"A description"},"es-MX":{"name":"A","description":"A"},"es-mx":{"name":"B","description":"B"}},"attributes":[],"price":"1"}"""
        )

        assertEquals(HttpStatusCode.BadRequest, response.status)
        assertEquals(
            """{"problems":[""" +
                """{"field":"translations.es-MX","actual":"es-MX","error":"DUPLICATE_KEY"},""" +
                """{"field":"translations.es-mx","actual":"es-MX","error":"DUPLICATE_KEY"}""" +
                """],"code":"INVALID_PRODUCT"}""",
            response.bodyAsText()
        )
    }

    @Test
    fun `names and descriptions are saved without surrounding spaces`() = serverTest {
        val response = sendJson(
            HttpMethod.Post,
            "/admin/products",
            """{"sku":"NEW-1","translations":{"en":{"name":"  Lamp ","description":" A description  "}},"attributes":[],"price":"1"}"""
        )

        assertEquals(HttpStatusCode.Created, response.status)
        val product = client.get("/products").toProducts().single { it.sku == "NEW-1" }
        assertEquals("Lamp", product.name)
        assertEquals("A description", product.description)
    }

    @Test
    fun `a price that isn't a number is a bad request`() = serverTest {
        val response = sendJson(
            HttpMethod.Post,
            "/admin/products",
            """{"sku":"NEW-1","translations":{"en":{"name":"Lamp","description":"A description"}},"attributes":[],"price":"lots"}"""
        )

        assertEquals(HttpStatusCode.BadRequest, response.status)
    }

    @Test
    fun `prices and totals far beyond what a JavaScript number holds stay exact`() = serverTest { dependencies ->
        val price = "123456789012345678.99"
        val response = sendJson(
            HttpMethod.Put,
            "/admin/products/$productA",
            """{"version":0,"translations":{"en":{"name":"Product A","description":"A description"}},"attributes":[],"price":"$price"}"""
        )
        assertEquals(HttpStatusCode.OK, response.status)

        val item = client.get("/cart/$cartId").toCart().items.single { it.productId == productA.value }
        val checkout = startCheckout()
        val _ = completeCheckout(checkout.id)

        assertEquals(ApiMoney(price, "USD"), item.unitPrice)
        assertEquals(ApiMoney("123456789012345698.99", "USD"), adminOrders().single().total)
        assertEquals(1, dependencies.orderRepository.findPage(after = null, Page.SIZE).items.size)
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
    fun `admin product history returns not found for an unknown product`() = serverTest {
        assertEquals(HttpStatusCode.NotFound, client.get("/admin/products/${ProductId.random()}/history").status)
    }

    @Test
    fun `an entity's log gives its events newest first, and the entity at any of them`() = serverTest {
        val events = commerceObjectMapper.readTree(client.get("/admin/entities/carts/$cartId/events").bodyAsText())
        val version = client.get("/admin/entities/carts/$cartId/versions/1")

        assertEquals(listOf(2, 1, 0), events["items"].map { it["sequenceNumber"].asInt() })
        assertEquals(listOf("CartItemAdded", "CartItemAdded", "CartCreated"), events["items"].map { it["type"].asText() })
        assertTrue(events["next"].isNull)
        assertEquals(HttpStatusCode.OK, version.status)
        val cart = commerceObjectMapper.readTree(version.bodyAsText())
        assertEquals("Cart", cart["type"].asText())
        assertEquals(listOf(productA.toString()), cart["items"].map { it["productId"].asText() })
    }

    @Test
    fun `an entity's log returns not found for an unknown entity or version, and bad request for an unknown kind`() = serverTest {
        assertEquals(HttpStatusCode.NotFound, client.get("/admin/entities/orders/${OrderId.random()}/events").status)
        assertEquals(HttpStatusCode.NotFound, client.get("/admin/entities/carts/$cartId/versions/3").status)
        assertEquals(HttpStatusCode.BadRequest, client.get("/admin/entities/payments/$cartId/events").status)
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
    fun `admin sales refuse a cursor they can't read`() = serverTest {
        assertEquals(HttpStatusCode.BadRequest, client.get("/admin/sales?after=nonsense").status)
    }

    @Test
    fun `put admin product changes it for the shop and cart`() = serverTest {
        val before = client.get("/cart/$cartId").toCart().items.single { it.productId == productA.value }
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

        val item = client.get("/cart/$cartId").toCart().items.single { it.productId == productA.value }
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
        val before = client.get("/cart/$cartId").toCart().items.single { it.productId == productA.value }

        val response = acknowledgeChanges(before.productVersion)

        assertEquals(HttpStatusCode.OK, response.status)
        val item = response.toCart().items.single { it.productId == productA.value }
        assertEquals(1, before.productVersion)
        assertEquals(1, item.productVersion)
        assertEquals(emptyList(), item.changes)
    }

    @Test
    fun `acknowledging changes rejects versions already acknowledged or not yet reached`() = serverTest { dependencies ->
        val alreadyAcknowledged = acknowledgeChanges(0)
        assertEquals(HttpStatusCode.Conflict, alreadyAcknowledged.status)
        assertErrorBody("""{"code":"CHANGES_ALREADY_ACKNOWLEDGED"}""", alreadyAcknowledged)

        val notReached = acknowledgeChanges(1)
        assertEquals(HttpStatusCode.BadRequest, notReached.status)
        assertErrorBody("""{"code":"INVALID_PRODUCT_VERSION"}""", notReached)

        assertEquals(2, dependencies.cartRepository.findCart(cartId)?.version)
    }

    @Test
    fun `acknowledging changes returns not found for a product not in the cart`() = serverTest {
        val response = sendJson(
            HttpMethod.Post,
            "/cart/$cartId/items/${ProductId.random()}/acknowledge",
            """{"productVersion":1}"""
        )

        assertEquals(HttpStatusCode.NotFound, response.status)
    }

    @Test
    fun `put admin product rejects a stale version`() = serverTest {
        val body = """{"version":0,"translations":{"en":{"name":"Mine","description":"A description"}},"attributes":[],"price":"0.01"}"""
        val _ = sendJson(HttpMethod.Put, "/admin/products/$productA", body)

        val response = sendJson(HttpMethod.Put, "/admin/products/$productA", body)

        assertEquals(HttpStatusCode.Conflict, response.status)
        assertEquals("""{"code":"PRODUCT_CHANGED"}""", response.bodyAsText())
        assertEquals(1, adminProduct(productA).version)
    }

    @Test
    fun `put admin product reports an unknown product`() = serverTest {
        val response = sendJson(
            HttpMethod.Put,
            "/admin/products/${Uuid.random()}",
            """{"version":0,"translations":{"en":{"name":"Lamp","description":"A description"}},"attributes":[],"price":"0.01"}"""
        )

        assertEquals(HttpStatusCode.NotFound, response.status)
    }

    @Test
    fun `an admin price change does not affect a checkout in progress`() = serverTest {
        val checkout = startCheckout()

        val _ = sendJson(
            HttpMethod.Put,
            "/admin/products/$productA",
            """{"version":0,"translations":{"en":{"name":"Product A","description":"A description"}},"attributes":[],"price":"50.00"}"""
        )

        assertEquals(checkout, client.get("/cart/$cartId/checkout").toCheckout())
        assertEquals(ApiMoney("30.00", "USD"), completeCheckout(checkout.id).toCheckout().total)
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
    fun `remove cannot take stock that a checkout holds`() = serverTest { dependencies ->
        val product = ProductId.random()
        dependencies.saveProduct(product, "Lamp", 10)
        val _ = dependencies.reserve(CartId.random(), product, 8)

        val response = sendJson(HttpMethod.Post, "/admin/products/$product/stock/remove", """{"quantity":3}""")

        assertEquals(HttpStatusCode.Conflict, response.status)
        assertEquals(
            """{"shortages":[{"productId":"$product","name":"Lamp","available":2}],"code":"INSUFFICIENT_STOCK"}""",
            response.bodyAsText()
        )
        assertEquals(ApiStock(10, 8, 2), adminProduct(product).stock)
    }

    @Test
    fun `stock changes report invalid quantities and unknown products`() = serverTest {
        val invalid = sendJson(HttpMethod.Post, "/admin/products/$productA/stock/receive", """{"quantity":0}""")
        assertEquals(HttpStatusCode.BadRequest, invalid.status)
        assertEquals("""{"quantity":0,"code":"INVALID_QUANTITY"}""", invalid.bodyAsText())

        val tooMuch = sendJson(HttpMethod.Post, "/admin/products/$productA/stock/receive", """{"quantity":1}""")
        assertEquals(HttpStatusCode.BadRequest, tooMuch.status)
        assertEquals(
            """{"onHand":${Cart.MAX_QUANTITY},"received":1,"code":"STOCK_LIMIT_EXCEEDED"}""",
            tooMuch.bodyAsText()
        )

        val unknown = sendJson(HttpMethod.Post, "/admin/products/${Uuid.random()}/stock/remove", """{"quantity":1}""")
        assertEquals(HttpStatusCode.NotFound, unknown.status)
    }

    @Test
    fun `events reports product changes and removed stock`() = serverTest { dependencies ->
        val product = ProductId.random()
        dependencies.saveProduct(product, "Lamp", 10)
        val _ = sendJson(
            HttpMethod.Put,
            "/admin/products/$product",
            """{"version":0,"translations":{"en":{"name":"Desk Lamp","description":"New"}},"attributes":[],"price":"25.00"}"""
        )
        val _ = sendJson(HttpMethod.Post, "/admin/products/$product/stock/remove", """{"quantity":4}""")
        val received = mutableListOf<ServerSentEvent>()

        createClient { install(SSE) }.sse("/events") {
            incoming
                .filter { it.eventType == "ProductUpdated" || it.eventType == "StockRemoved" }
                .take(2)
                .collect { received.add(it) }
        }

        val updated = received.single { it.eventType == "ProductUpdated" }
        assertEquals("product:$product:1", updated.id)
        val event = commerceObjectMapper.readValue(updated.data, ApiEvent.ProductUpdated::class.java)
        assertEquals(product.value, event.productId)
        assertEquals("Desk Lamp", event.name)
        assertEquals(ApiMoney("25.00", "USD"), event.price)

        val removed = received.single { it.eventType == "StockRemoved" }
        assertEquals("inventory:$product:2", removed.id)
        assertEquals(4, commerceObjectMapper.readValue(removed.data, ApiEvent.StockRemoved::class.java).quantity)
    }

    @Test
    fun `post checkout holds stock for the cart`() = serverTest { dependencies ->
        val response = client.post("/cart/$cartId/checkout")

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
    fun `get cart returns prices and totals`() = serverTest { dependencies ->
        dependencies.changePrice(productB, 250)

        val cart = client.get("/cart/$cartId").toCart()

        val item = cart.items.single { it.productId == productB.value }
        assertEquals(ApiMoney("2.50", "USD"), item.unitPrice)
        assertEquals(ApiMoney("5.00", "USD"), item.lineTotal)
        assertEquals(ApiMoney("15.00", "USD"), cart.total)
    }

    @Test
    fun `an empty cart totals zero`() = serverTest {
        val _ = client.delete("/cart/$cartId/items/$productA")
        val response = client.delete("/cart/$cartId/items/$productB")

        assertEquals(ApiMoney("0.00", "USD"), response.toCart().total)
    }

    @Test
    fun `money is sent as an amount in minor units and a currency code`() = serverTest {
        val body = client.get("/cart/$cartId").bodyAsText()

        assertTrue(body.contains(""""total":{"amount":"30.00","currency":"USD"}"""), body)
    }

    @Test
    fun `seeded products all have a price in dollars`() = seededServerTest {
        val prices = client.get("/products").toProducts().map { it.price }

        assertTrue(prices.all { BigDecimal(it.amount) > BigDecimal.ZERO && it.currency == "USD" })
    }

    @Test
    fun `a checkout keeps its prices when a product's price changes`() = serverTest { dependencies ->
        val checkout = startCheckout()
        assertEquals(ApiMoney("30.00", "USD"), checkout.total)

        dependencies.changePrice(productA, 5000)

        // The cart shows what a new checkout would cost, and the one in progress is unaffected
        assertEquals(ApiMoney("70.00", "USD"), client.get("/cart/$cartId").toCart().total)
        assertEquals(checkout, client.get("/cart/$cartId/checkout").toCheckout())

        val completed = completeCheckout(checkout.id).toCheckout()
        assertEquals("COMMITTED", completed.status)
        assertEquals(checkout.items, completed.items)
        assertEquals(ApiMoney("30.00", "USD"), completed.total)
    }

    @Test
    fun `post checkout returns the active checkout when repeated`() = serverTest { dependencies ->
        val first = startCheckout()

        assertEquals(first, startCheckout())
        assertEquals(1, dependencies.inventoryRepository.findItem(productA)?.reserved)
    }

    @Test
    fun `post checkout returns not found for unknown cart`() = serverTest {
        assertEquals(HttpStatusCode.NotFound, client.post("/cart/${Uuid.random()}/checkout").status)
    }

    @Test
    fun `post checkout rejects malformed cart id`() = serverTest {
        assertEquals(HttpStatusCode.BadRequest, client.post("/cart/not-a-uuid/checkout").status)
    }

    @Test
    fun `post checkout returns conflict for an empty cart`() = serverTest { dependencies ->
        val emptyCart = CartId.random()
        dependencies.cartRepository.save(Cart.create(emptyCart, createdAt)).unwrap()

        val response = client.post("/cart/$emptyCart/checkout")

        assertEquals(HttpStatusCode.Conflict, response.status)
        assertErrorBody("""{"code":"CART_EMPTY"}""", response)
    }

    @Test
    fun `post checkout returns conflict naming every short item`() = serverTest { dependencies ->
        val lamp = ProductId.random()
        val mug = ProductId.random()
        dependencies.saveProduct(lamp, "Limited Lamp", 2)
        dependencies.saveProduct(mug, "Missing Mug", 1)
        val _ = postItem(body = """{"productId":"$lamp","quantity":2}""")
        val _ = postItem(body = """{"productId":"$mug","quantity":1}""")
        val _ = dependencies.reserve(CartId.random(), lamp, 1)
        val _ = dependencies.reserve(CartId.random(), mug, 1)

        val response = client.post("/cart/$cartId/checkout")

        assertEquals(HttpStatusCode.Conflict, response.status)
        assertErrorBody(
            """
            {"code":"INSUFFICIENT_STOCK","shortages":[
                {"productId":"$lamp","name":"Limited Lamp","available":1},
                {"productId":"$mug","name":"Missing Mug","available":0}
            ]}
            """,
            response
        )
        assertEquals(0, dependencies.inventoryRepository.findItem(productA)?.reserved)
    }

    @Test
    fun `get checkout returns the active checkout`() = serverTest {
        val checkout = startCheckout()

        val response = client.get("/cart/$cartId/checkout")

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals(checkout, response.toCheckout())
    }

    @Test
    fun `get checkout returns no content when the cart has none`() = serverTest {
        assertEquals(HttpStatusCode.NoContent, client.get("/cart/$cartId/checkout").status)

        val _ = client.post("/checkout/${startCheckout().id}/cancel")

        assertEquals(HttpStatusCode.NoContent, client.get("/cart/$cartId/checkout").status)
    }

    @Test
    fun `get checkout returns not found for an unknown cart`() = serverTest {
        val response = client.get("/cart/${Uuid.random()}/checkout")

        assertEquals(HttpStatusCode.NotFound, response.status)
        assertEquals("", response.bodyAsText())
    }

    @Test
    fun `get checkout rejects malformed cart id`() = serverTest {
        assertEquals(HttpStatusCode.BadRequest, client.get("/cart/not-a-uuid/checkout").status)
    }

    @Test
    fun `complete buys the items and empties the cart`() = serverTest { dependencies ->
        val checkout = startCheckout()

        val response = completeCheckout(checkout.id)

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals("COMMITTED", response.toCheckout().status)
        assertEquals(emptyList(), client.get("/cart/$cartId").toCart().items)

        val item = dependencies.soldItem(productA)
        assertEquals(Cart.MAX_QUANTITY - 1, item.onHand)
        assertEquals(0, item.reserved)
    }

    @Test
    fun `complete returns the same result when repeated`() = serverTest { dependencies ->
        val checkout = startCheckout()
        val first = completeCheckout(checkout.id).toCheckout()

        val response = completeCheckout(checkout.id)

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals(first, response.toCheckout())
        assertEquals(Cart.MAX_QUANTITY - 1, dependencies.soldItem(productA).onHand)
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
    fun `complete and cancel return not found for unknown checkout`() = serverTest {
        listOf("complete", "cancel").forEach { action ->
            assertEquals(
                HttpStatusCode.NotFound,
                sendJson(HttpMethod.Post, "/checkout/${Uuid.random()}/$action", succeedingCardBody).status
            )
        }
    }

    @Test
    fun `complete and cancel reject malformed ids`() = serverTest {
        listOf("complete", "cancel").forEach { action ->
            assertEquals(HttpStatusCode.BadRequest, client.post("/checkout/not-a-uuid/$action").status)
        }
    }

    @Test
    fun `a declined card is 402 and the checkout can be completed with another card`() = serverTest {
        val checkout = startCheckout()

        val declined = completeCheckout(checkout.id, "pm_card_chargeDeclinedInsufficientFunds")

        assertEquals(HttpStatusCode.PaymentRequired, declined.status)
        assertErrorBody("""{"code":"PAYMENT_DECLINED","reason":"INSUFFICIENT_FUNDS"}""", declined)
        assertEquals("ACTIVE", client.get("/cart/$cartId/checkout").toCheckout().status)

        assertEquals("COMMITTED", completeCheckout(checkout.id).toCheckout().status)
    }

    @Test
    fun `an unknown payment method is a bad request`() = serverTest {
        val checkout = startCheckout()

        val response = completeCheckout(checkout.id, "pm_card_unknown")

        assertEquals(HttpStatusCode.BadRequest, response.status)
        assertErrorBody("""{"code":"INVALID_PAYMENT_METHOD"}""", response)
    }

    @Test
    fun `an unavailable payment processor is 503 and the checkout stays active`() {
        val processor = apart.paymentProcessor()
        val unavailable = object : PaymentProcessor by processor {
            override suspend fun authorize(amount: Money, method: PaymentMethod, reference: String, idempotencyKey: String) =
                Err(PaymentUnavailable)
        }

        serverTest(paymentProcessor = unavailable) {
            val checkout = startCheckout()

            val response = completeCheckout(checkout.id)

            assertEquals(HttpStatusCode.ServiceUnavailable, response.status)
            assertErrorBody("""{"code":"PAYMENT_UNAVAILABLE"}""", response)
            assertEquals("ACTIVE", client.get("/cart/$cartId/checkout").toCheckout().status)
        }
    }

    @Test
    fun `completing a checkout released because the cart changed is a conflict saying so`() {
        val repository = InterleavingCartRepository(apart.cartRepository())

        serverTest(repository) { dependencies ->
            repository.beforeNextSave = {
                repository.save(
                    CartItemQuantityUpdated(
                        id = cartId,
                        sequenceNumber = 3,
                        createdAt = addedAt,
                        productId = productA,
                        quantity = 3
                    )
                ).unwrap()
            }
            assertEquals(HttpStatusCode.Conflict, client.post("/cart/$cartId/checkout").status)
            val ended = dependencies.topics.checkouts.events()
                .filterIsInstance<CheckoutEnded>()
                .single { it.reason == EndReason.CART_CHANGED }

            val response = completeCheckout(ended.checkoutId.value)

            assertEquals(HttpStatusCode.Conflict, response.status)
            assertErrorBody("""{"code":"CART_CHANGED"}""", response)
        }
    }

    @Test
    fun `the cart and starting a checkout are a conflict naming every product that is gone`() {
        val products = HidingProductRepository(apart.productRepository())

        serverTest(productRepository = products) { dependencies ->
            products.hidden = setOf(productA, productB)

            listOf(client.get("/cart/$cartId"), client.post("/cart/$cartId/checkout")).forEach { response ->
                assertEquals(HttpStatusCode.Conflict, response.status)
                val body = commerceObjectMapper.readTree(response.bodyAsText())
                assertEquals("PRODUCTS_NOT_FOUND", body["code"].asText())
                assertEquals(setOf(productA.toString(), productB.toString()), body["productIds"].map { it.asText() }.toSet())
            }
            assertEquals(HttpStatusCode.NoContent, client.get("/cart/$cartId/checkout").status)
            assertEquals(0, dependencies.inventoryRepository.findItem(productA)?.reserved)
        }
    }

    @Test
    fun `completing a checkout whose products are gone is a conflict naming them, and takes no money`() {
        val products = HidingProductRepository(apart.productRepository())

        serverTest(productRepository = products) { dependencies ->
            val checkout = startCheckout()
            products.hidden = setOf(productA, productB)

            val response = completeCheckout(checkout.id)

            assertEquals(HttpStatusCode.Conflict, response.status)
            val body = commerceObjectMapper.readTree(response.bodyAsText())
            assertEquals("PRODUCTS_NOT_FOUND", body["code"].asText())
            assertEquals(setOf(productA.toString(), productB.toString()), body["productIds"].map { it.asText() }.toSet())
            assertEquals("ACTIVE", client.get("/cart/$cartId/checkout").toCheckout().status)
            assertEquals(
                emptyList(),
                dependencies.topics.paymentWebhooks.events()
            )
            assertEquals(emptyList(), dependencies.orderRepository.findPage(after = null, Page.SIZE).items)
        }
    }

    @Test
    fun `completing without a payment method is a bad request`() = serverTest {
        val checkout = startCheckout()

        assertEquals(HttpStatusCode.BadRequest, sendJson(HttpMethod.Post, "/checkout/${checkout.id}/complete", "{}").status)
        assertEquals("ACTIVE", client.get("/cart/$cartId/checkout").toCheckout().status)
    }

    @Test
    fun `complete returns conflict after cancelling`() = serverTest {
        val checkout = startCheckout()
        val _ = client.post("/checkout/${checkout.id}/cancel")

        val response = completeCheckout(checkout.id)

        assertEquals(HttpStatusCode.Conflict, response.status)
        assertErrorBody("""{"code":"CHECKOUT_CANCELLED"}""", response)
    }

    @Test
    fun `complete returns conflict after expiry and returns the stock`() = serverTest { dependencies ->
        val checkoutId = dependencies.reserve(cartId, productA, 1, expiresIn = (-1).minutes, holdCart = false)

        assertEquals(HttpStatusCode.NoContent, client.get("/cart/$cartId/checkout").status)

        val response = completeCheckout(checkoutId.value)

        assertEquals(HttpStatusCode.Conflict, response.status)
        assertErrorBody("""{"code":"CHECKOUT_EXPIRED"}""", response)
        assertEquals(0, dependencies.inventoryRepository.findItem(productA)?.reserved)
        assertEquals(2, client.get("/cart/$cartId").toCart().items.size)
    }

    @Test
    fun `starting a checkout returns conflict when the cart changes before it is held`() {
        val repository = InterleavingCartRepository(apart.cartRepository())

        serverTest(repository) { dependencies ->
            repository.beforeNextSave = {
                repository.save(
                    CartItemQuantityUpdated(
                        id = cartId,
                        sequenceNumber = 3,
                        createdAt = addedAt,
                        productId = productA,
                        quantity = 3
                    )
                ).unwrap()
            }

            val response = client.post("/cart/$cartId/checkout")

            assertEquals(HttpStatusCode.Conflict, response.status)
            assertErrorBody("""{"code":"CART_CHANGED"}""", response)
            assertEquals(0, dependencies.inventoryRepository.findItem(productA)?.reserved)
            assertEquals(HttpStatusCode.NoContent, client.get("/cart/$cartId/checkout").status)

            // Nothing holds the cart, so the shopper can start again with what it now holds
            assertEquals(3, startCheckout().items.single { it.productId == productA.value }.quantity)
        }
    }

    @Test
    fun `complete and cancel return conflict while completing`() {
        val repository = InterleavingCartRepository(apart.cartRepository())

        // A processor of its own, whose capture webhook doesn't reach the subscription that would
        // otherwise finish the sale while the request is held, so only the request finishes it
        serverTest(repository, paymentProcessor = apart.paymentProcessor()) {
            val checkout = startCheckout()
            repository.beforeNextSave = {
                listOf("complete", "cancel").forEach { action ->
                    val response = sendJson(HttpMethod.Post, "/checkout/${checkout.id}/$action", succeedingCardBody)

                    assertEquals(HttpStatusCode.Conflict, response.status)
                    assertErrorBody("""{"code":"CHECKOUT_IN_PROGRESS"}""", response)
                }
            }

            assertEquals(
                "COMMITTED",
                completeCheckout(checkout.id).toCheckout().status
            )
        }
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

    @Test
    fun `cancel returns the same result when repeated`() = serverTest {
        val checkout = startCheckout()
        val first = client.post("/checkout/${checkout.id}/cancel").toCheckout()

        val response = client.post("/checkout/${checkout.id}/cancel")

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals(first, response.toCheckout())
    }

    @Test
    fun `cancel returns conflict after completing`() = serverTest {
        val checkout = startCheckout()
        val _ = completeCheckout(checkout.id)

        val response = client.post("/checkout/${checkout.id}/cancel")

        assertEquals(HttpStatusCode.Conflict, response.status)
        assertErrorBody("""{"code":"CHECKOUT_COMPLETED"}""", response)
    }

    @Test
    fun `the cart can be used again after completing`() = serverTest {
        val _ = completeCheckout(startCheckout().id)

        val response = postItem(body = """{"productId":"$productA","quantity":2}""")

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals(listOf(productA.value), response.toCart().items.map { it.productId })
        assertEquals(1, startCheckout().items.size)
    }

    @Test
    fun `a dead letter is listed, says why its replay failed, and can be dismissed only with a reason`() = serverTest { dependencies ->
        val deadLetter = dependencies.deadLetterService.record(
            subscription = "retired",
            source = "sales",
            position = "0@0",
            key = "order-1",
            eventType = "SaleRecorded",
            reason = "Refused",
            attempts = 10
        ).unwrap()

        val listed = client.get("/admin/dead-letters").toPage<ApiDeadLetter>().items
        val replay = client.post("/admin/dead-letters/${deadLetter.id}/replay")
        val unexplained = sendJson(HttpMethod.Post, "/admin/dead-letters/${deadLetter.id}/dismiss", """{"reason":" "}""")
        val dismissed = sendJson(HttpMethod.Post, "/admin/dead-letters/${deadLetter.id}/dismiss", """{"reason":"Retired"}""")
        val again = client.post("/admin/dead-letters/${deadLetter.id}/replay")

        assertEquals(listOf(deadLetter.id.value), listed.map { it.id })
        assertEquals(HttpStatusCode.Conflict, replay.status)
        assertErrorBody("""{"code":"REPLAY_FAILED","reason":"No subscription is named retired"}""", replay)
        assertEquals(HttpStatusCode.BadRequest, unexplained.status)
        assertErrorBody("""{"problems":[{"field":"reason","error":"REQUIRED"}],"code":"INVALID_DISMISSAL"}""", unexplained)
        assertEquals(HttpStatusCode.OK, dismissed.status)
        assertEquals("DISMISSED", commerceObjectMapper.readValue(dismissed.bodyAsText(), ApiDeadLetter::class.java).status)
        assertEquals(HttpStatusCode.Conflict, again.status)
        assertErrorBody("""{"code":"DEAD_LETTER_CLOSED"}""", again)
        assertEquals(HttpStatusCode.NotFound, client.post("/admin/dead-letters/${Uuid.random()}/replay").status)
    }

    @Test
    fun `replaying a subscription's dead letters says what came of them`() = serverTest { dependencies ->
        val _ = dependencies.deadLetterService.record(
            subscription = "retired",
            source = "sales",
            position = "0@0",
            key = "order-1",
            eventType = "SaleRecorded",
            reason = "Refused",
            attempts = 10
        ).unwrap()

        val response = client.post("/admin/subscriptions/retired/replay")

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals(commerceObjectMapper.readTree("""{"replayed":0,"failed":1,"skipped":0}"""), commerceObjectMapper.readTree(response.bodyAsText()))
    }
}
