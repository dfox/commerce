package io.dfox.commerce.http

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.github.michaelbull.result.Result
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.Dependencies
import io.dfox.commerce.domain.Cart
import io.dfox.commerce.domain.CartEvent
import io.dfox.commerce.domain.CartItemQuantityUpdated
import io.dfox.commerce.domain.CartRepository
import io.dfox.commerce.domain.CartRepositoryError
import io.dfox.commerce.domain.InMemoryCartRepository
import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.Product
import io.dfox.commerce.domain.Reservation
import io.dfox.commerce.domain.ReservationLine
import io.dfox.commerce.domain.ReservationStatus
import io.dfox.commerce.domain.now
import io.ktor.client.plugins.sse.*
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.server.testing.*
import io.ktor.sse.*
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.take
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import kotlin.uuid.Uuid
import io.dfox.commerce.api.Cart as ApiCart
import io.dfox.commerce.api.Checkout as ApiCheckout
import io.dfox.commerce.api.CheckoutItem as ApiCheckoutItem
import io.dfox.commerce.api.Event as ApiEvent
import io.dfox.commerce.api.InventoryEvent as ApiInventoryEvent
import io.dfox.commerce.api.Money as ApiMoney
import io.dfox.commerce.api.Product as ApiProduct

class ServerTest {

    private val cartId = Uuid.random()
    private val productA = Uuid.random()
    private val productB = Uuid.random()
    private val createdAt = Instant.parse("2026-01-01T12:00:00Z")
    private val addedAt = Instant.parse("2026-01-02T12:00:00Z")

    /** Runs an action just before the next save, as if another writer got in after the caller's read */
    private class InterleavingCartRepository(
        private val delegate: CartRepository = InMemoryCartRepository()
    ) : CartRepository by delegate {

        var beforeNextSave: (suspend () -> Unit)? = null

        override suspend fun save(event: CartEvent): Result<Unit, CartRepositoryError> {
            val action = beforeNextSave
            beforeNextSave = null
            action?.invoke()
            return delegate.save(event)
        }
    }

    private fun serverTest(
        repository: CartRepository = InMemoryCartRepository(),
        block: suspend ApplicationTestBuilder.(Dependencies) -> Unit
    ) = testApplication {
        val dependencies = Dependencies(repository)

        application {
            configureSerialization()
            configureRouting(dependencies.cartService, dependencies.checkoutService)
        }

        // As much stock as a cart can hold, so that these products only limit tests that want them to
        dependencies.saveProduct(productA, "Product A", Cart.MAX_QUANTITY)
        dependencies.saveProduct(productB, "Product B", Cart.MAX_QUANTITY)

        // Version 2, holding 1 of productA and 2 of productB
        val created = Cart.create(cartId, createdAt)
        val itemAdded1 = Cart.applyCreate(created).addItem(productA, 1, addedAt).unwrap()
        val itemAdded2 = Cart.applyCreate(created).applyEvent(itemAdded1).addItem(productB, 2, addedAt).unwrap()
        dependencies.cartRepository.save(created).unwrap()
        dependencies.cartRepository.save(itemAdded1).unwrap()
        dependencies.cartRepository.save(itemAdded2).unwrap()

        block(dependencies)
    }

    /** The app as it starts for real, with only the seeded data */
    private fun seededServerTest(block: suspend ApplicationTestBuilder.() -> Unit) = testApplication {
        val dependencies = Dependencies()

        application {
            configureSerialization()
            configureRouting(dependencies.cartService, dependencies.checkoutService)
        }

        block()
    }

    private suspend fun Dependencies.saveProduct(id: Uuid, name: String = "Product $id", stock: Int = 100) {
        productRepository.save(Product(id, "sku-$id", name, "A product", Money.usd(1000)))
        if (stock > 0) {
            inventoryRepository.receive(id, stock, createdAt).unwrap()
        }
    }

    /** Starts a checkout of [forCart], holding [quantity] of [productId] */
    private suspend fun Dependencies.reserve(forCart: Uuid, productId: Uuid, quantity: Int) {
        val reservation = Reservation(
            Uuid.random(),
            forCart,
            2,
            listOf(ReservationLine(productId, quantity, Money.usd(1000))),
            now() + 10.minutes
        )
        val _ = inventoryRepository.reserve(reservation, now()).unwrap()
    }

    private suspend fun HttpResponse.toCheckout(): ApiCheckout =
        commerceObjectMapper.readValue(bodyAsText(), ApiCheckout::class.java)

    private suspend fun ApplicationTestBuilder.startCheckout(): ApiCheckout {
        val response = client.post("/cart/$cartId/checkout")
        assertEquals(HttpStatusCode.OK, response.status)
        return response.toCheckout()
    }

    private suspend fun HttpResponse.toProducts(): List<ApiProduct> =
        commerceObjectMapper.readValue(bodyAsText(), Array<ApiProduct>::class.java).toList()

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
    fun `the built-in cart starts empty`() = seededServerTest {
        val response = client.get("/cart/9044d7c4-7bea-4370-b9a5-cb6461b67ca2")

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals(emptyList(), response.toCart().items)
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
        val newProduct = Uuid.random()
        dependencies.saveProduct(newProduct)

        val response = postItem(body = """{"productId":"$newProduct","quantity":3}""")

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals(3, response.toCart().items.first { it.productId == newProduct }.quantity)

        val stored = dependencies.cartRepository.findCart(cartId)
        assertEquals(3, stored?.version)
        assertEquals(3, stored?.findItemByProductId(newProduct)?.quantity)
    }

    @Test
    fun `post sums quantity of existing item`() = serverTest {
        val response = postItem(body = """{"productId":"$productA","quantity":3}""")

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals(4, response.toCart().items.first { it.productId == productA }.quantity)
    }

    @Test
    fun `items stay in the order they were added when quantities change`() = serverTest { dependencies ->
        val newProduct = Uuid.random()
        dependencies.saveProduct(newProduct)
        val _ = postItem(body = """{"productId":"$newProduct","quantity":1}""")

        val response = patchQuantity(body = """{"quantity":5}""")

        assertEquals(listOf(productA, productB, newProduct), response.toCart().items.map { it.productId })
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
        val product = Uuid.random()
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
        val product = Uuid.random()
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
        val repository = InterleavingCartRepository()

        serverTest(repository) {
            repository.beforeNextSave = {
                repository.save(CartItemQuantityUpdated(cartId, 3, addedAt, productA, 3)).unwrap()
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
        assertEquals(5, response.toCart().items.first { it.productId == productA }.quantity)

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
        val product = Uuid.random()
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
        val product = Uuid.random()
        dependencies.saveProduct(product, "Limited Lamp", 5)
        val _ = postItem(body = """{"productId":"$product","quantity":4}""")
        dependencies.reserve(Uuid.random(), product, 4)

        val response = patchQuantity("/cart/$cartId/items/$product", """{"quantity":2}""")

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals(2, response.toCart().items.first { it.productId == product }.quantity)
    }

    @Test
    fun `cart changes return conflict during checkout`() = serverTest { dependencies ->
        dependencies.reserve(cartId, productA, 1)

        listOf(
            postItem(body = """{"productId":"$productB","quantity":1}"""),
            patchQuantity(body = """{"quantity":5}"""),
            client.delete("/cart/$cartId/items/$productA")
        ).forEach { response ->
            assertEquals(HttpStatusCode.Conflict, response.status)
            assertErrorBody("""{"code":"CHECKOUT_IN_PROGRESS"}""", response)
        }

        assertEquals(2, dependencies.cartRepository.findCart(cartId)?.version)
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
        val repository = InterleavingCartRepository()

        serverTest(repository) {
            repository.beforeNextSave = {
                repository.save(CartItemQuantityUpdated(cartId, 3, addedAt, productA, 3)).unwrap()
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
        assertEquals(listOf(productB), response.toCart().items.map { it.productId })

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
        val product = Product(Uuid.random(), "sku456", "Gadget", "A handy gadget", Money.usd(1000))
        dependencies.productRepository.save(product)

        val response = client.get("/products")

        assertEquals(HttpStatusCode.OK, response.status)

        val products = response.toProducts()
        val names = products.map { it.name }
        assertEquals(names.sorted(), names)
        assertEquals(
            ApiProduct(product.id, "sku456", "Gadget", "A handy gadget", ApiMoney(1000, "USD"), 0),
            products.single { it.id == product.id }
        )
    }

    @Test
    fun `get products subtracts reserved stock from what is available`() = serverTest { dependencies ->
        val product = Uuid.random()
        dependencies.saveProduct(product, "Limited Lamp", 7)
        dependencies.reserve(Uuid.random(), product, 2)

        val products = client.get("/products").toProducts()

        assertEquals(5, products.single { it.id == product }.available)
    }

    @Test
    fun `get products counts expired stock as available without releasing it`() = serverTest { dependencies ->
        val product = Uuid.random()
        dependencies.saveProduct(product, "Limited Lamp", 7)
        val reservation = Reservation(
            Uuid.random(),
            Uuid.random(),
            1,
            listOf(ReservationLine(product, 2, Money.usd(1000))),
            now() - 1.minutes
        )
        val _ = dependencies.inventoryRepository.reserve(reservation, now()).unwrap()

        val products = client.get("/products").toProducts()

        assertEquals(7, products.single { it.id == product }.available)
        assertEquals(2, dependencies.inventoryRepository.findItem(product)?.reserved)
        assertEquals(
            ReservationStatus.Active,
            dependencies.inventoryRepository.findReservation(reservation.id)?.status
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
        dependencies.productRepository.save(Product(productA, "skuA", "Product A", "The first", Money.usd(1000)))
        dependencies.productRepository.save(Product(productB, "skuB", "Product B", "The second", Money.usd(1000)))
        val newProduct = Uuid.random()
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
        val newProduct = Uuid.random()
        dependencies.saveProduct(newProduct)
        val received = mutableListOf<ServerSentEvent>()
        val sseClient = createClient { install(SSE) }

        // Seeding Dependencies saves 1 cart event and seeding this test's cart saves 3 more, which
        // all fit in the replay. Heartbeats and inventory events aren't cart events.
        sseClient.sse("/events") {
            incoming
                .filter { it.data != null && it.id?.startsWith("inventory:") == false }
                .take(5)
                .collect { event ->
                received.add(event)
                if (received.size == 4) {
                    val response = postItem(body = """{"productId":"$newProduct","quantity":3}""")
                    assertEquals(HttpStatusCode.OK, response.status)
                }
            }
        }

        val testCartEvents = received.takeLast(4)
        assertEquals(
            listOf("$cartId:0", "$cartId:1", "$cartId:2", "$cartId:3"),
            testCartEvents.map { it.id }
        )
        assertEquals("CartCreated", testCartEvents.first().event)

        val added = received.last()
        assertEquals("$cartId:3", added.id)
        assertEquals("CartItemAdded", added.event)

        val event = commerceObjectMapper.readValue(added.data, ApiEvent::class.java)
        assertEquals("CartItemAdded", event.type)
        assertEquals(cartId, event.cartId)
        assertEquals(3, event.sequenceNumber)
        assertEquals(newProduct, event.productId)
        assertEquals(3, event.quantity)
    }

    @Test
    fun `events replays recent stock changes and streams new ones`() = serverTest { dependencies ->
        val received = mutableListOf<ServerSentEvent>()
        val sseClient = createClient { install(SSE) }

        // The replay holds this test's 2 stock receipts and the last 3 seeded ones
        sseClient.sse("/events") {
            incoming
                .filter { it.id?.startsWith("inventory:") == true }
                .take(7)
                .collect { event ->
                    received.add(event)
                    if (received.size == 5) {
                        val _ = startCheckout()
                    }
                }
        }

        assertEquals(
            listOf("inventory:$productA:1", "inventory:$productB:1"),
            received.subList(3, 5).map { it.id }
        )
        assertEquals("StockReceived", received[4].event)

        val checkout = dependencies.checkoutService.findActive(cartId)
        val reserved = received.takeLast(2)
        assertEquals(
            listOf("inventory:$productA:2", "inventory:$productB:2"),
            reserved.map { it.id }
        )
        assertEquals(listOf("StockReserved", "StockReserved"), reserved.map { it.event })

        val event = commerceObjectMapper.readValue(reserved.last().data, ApiInventoryEvent::class.java)
        assertEquals("StockReserved", event.type)
        assertEquals(productB, event.productId)
        assertEquals(2, event.sequenceNumber)
        assertEquals(2, event.quantity)
        assertEquals(checkout?.id, event.reservationId)
        assertNull(event.reason)
    }

    @Test
    fun `events reports why stock was released`() = serverTest {
        val checkout = startCheckout()
        val _ = client.post("/checkout/${checkout.id}/cancel")
        val received = mutableListOf<ServerSentEvent>()

        createClient { install(SSE) }.sse("/events") {
            incoming.filter { it.event == "StockReleased" }.take(2).collect { received.add(it) }
        }

        val event = commerceObjectMapper.readValue(received.first().data, ApiInventoryEvent::class.java)
        assertEquals(productA, event.productId)
        assertEquals(1, event.quantity)
        assertEquals(checkout.id, event.reservationId)
        assertEquals("CANCELLED", event.reason)
    }

    @Test
    fun `events reports the cart being checked out`() = serverTest {
        val checkout = startCheckout()
        val _ = client.post("/checkout/${checkout.id}/complete")
        val received = mutableListOf<ServerSentEvent>()

        createClient { install(SSE) }.sse("/events") {
            incoming.filter { it.event == "CartCheckedOut" }.take(1).collect { received.add(it) }
        }

        assertEquals("$cartId:3", received.single().id)

        val event = commerceObjectMapper.readValue(received.single().data, ApiEvent::class.java)
        assertEquals("CartCheckedOut", event.type)
        assertEquals(cartId, event.cartId)
    }

    @Test
    fun `post checkout holds stock for the cart`() = serverTest { dependencies ->
        val response = client.post("/cart/$cartId/checkout")

        assertEquals(HttpStatusCode.OK, response.status)

        val checkout = response.toCheckout()
        assertEquals(cartId, checkout.cartId)
        assertEquals("ACTIVE", checkout.status)
        assertTrue(checkout.expiresAt > now())
        assertEquals(
            listOf(
                ApiCheckoutItem(productA, "sku-$productA", "Product A", 1, ApiMoney(1000, "USD"), ApiMoney(1000, "USD")),
                ApiCheckoutItem(productB, "sku-$productB", "Product B", 2, ApiMoney(1000, "USD"), ApiMoney(2000, "USD"))
            ),
            checkout.items
        )
        assertEquals(1, dependencies.inventoryRepository.findItem(productA)?.reserved)
        assertEquals(2, dependencies.inventoryRepository.findItem(productB)?.reserved)
    }

    private suspend fun Dependencies.changePrice(id: Uuid, cents: Long) {
        productRepository.save(assertNotNull(productRepository.findById(id)).copy(price = Money.usd(cents)))
    }

    @Test
    fun `get cart returns prices and totals`() = serverTest { dependencies ->
        dependencies.changePrice(productB, 250)

        val cart = client.get("/cart/$cartId").toCart()

        val item = cart.items.single { it.productId == productB }
        assertEquals(ApiMoney(250, "USD"), item.unitPrice)
        assertEquals(ApiMoney(500, "USD"), item.lineTotal)
        assertEquals(ApiMoney(1500, "USD"), cart.total)
    }

    @Test
    fun `an empty cart has no total`() = serverTest {
        val _ = client.delete("/cart/$cartId/items/$productA")
        val response = client.delete("/cart/$cartId/items/$productB")

        assertNull(response.toCart().total)
    }

    @Test
    fun `money is sent as an amount in minor units and a currency code`() = serverTest {
        val body = client.get("/cart/$cartId").bodyAsText()

        assertTrue(body.contains(""""total":{"amount":3000,"currency":"USD"}"""), body)
    }

    @Test
    fun `seeded products all have a price in dollars`() = seededServerTest {
        val prices = client.get("/products").toProducts().map { it.price }

        assertTrue(prices.all { it.amount > 0 && it.currency == "USD" })
    }

    @Test
    fun `a checkout keeps its prices when a product's price changes`() = serverTest { dependencies ->
        val checkout = startCheckout()
        assertEquals(ApiMoney(3000, "USD"), checkout.total)

        dependencies.changePrice(productA, 5000)

        // The cart shows what a new checkout would cost, and the one in progress is unaffected
        assertEquals(ApiMoney(7000, "USD"), client.get("/cart/$cartId").toCart().total)
        assertEquals(checkout, client.get("/cart/$cartId/checkout").toCheckout())

        val completed = client.post("/checkout/${checkout.id}/complete").toCheckout()
        assertEquals("COMMITTED", completed.status)
        assertEquals(checkout.items, completed.items)
        assertEquals(ApiMoney(3000, "USD"), completed.total)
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
        val emptyCart = Uuid.random()
        dependencies.cartRepository.save(Cart.create(emptyCart, createdAt)).unwrap()

        val response = client.post("/cart/$emptyCart/checkout")

        assertEquals(HttpStatusCode.Conflict, response.status)
        assertErrorBody("""{"code":"CART_EMPTY"}""", response)
    }

    @Test
    fun `post checkout returns conflict naming every short item`() = serverTest { dependencies ->
        val lamp = Uuid.random()
        val mug = Uuid.random()
        dependencies.saveProduct(lamp, "Limited Lamp", 2)
        dependencies.saveProduct(mug, "Missing Mug", 1)
        val _ = postItem(body = """{"productId":"$lamp","quantity":2}""")
        val _ = postItem(body = """{"productId":"$mug","quantity":1}""")
        dependencies.reserve(Uuid.random(), lamp, 1)
        dependencies.reserve(Uuid.random(), mug, 1)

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
    fun `get checkout returns not found when there is none`() = serverTest {
        assertEquals(HttpStatusCode.NotFound, client.get("/cart/$cartId/checkout").status)

        val _ = client.post("/checkout/${startCheckout().id}/cancel")

        assertEquals(HttpStatusCode.NotFound, client.get("/cart/$cartId/checkout").status)
        assertEquals(HttpStatusCode.NotFound, client.get("/cart/${Uuid.random()}/checkout").status)
    }

    @Test
    fun `get checkout rejects malformed cart id`() = serverTest {
        assertEquals(HttpStatusCode.BadRequest, client.get("/cart/not-a-uuid/checkout").status)
    }

    @Test
    fun `complete buys the items and empties the cart`() = serverTest { dependencies ->
        val checkout = startCheckout()

        val response = client.post("/checkout/${checkout.id}/complete")

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals("COMMITTED", response.toCheckout().status)
        assertEquals(emptyList(), client.get("/cart/$cartId").toCart().items)

        val item = assertNotNull(dependencies.inventoryRepository.findItem(productA))
        assertEquals(Cart.MAX_QUANTITY - 1, item.onHand)
        assertEquals(0, item.reserved)
    }

    @Test
    fun `complete returns the same result when repeated`() = serverTest { dependencies ->
        val checkout = startCheckout()
        val first = client.post("/checkout/${checkout.id}/complete").toCheckout()

        val response = client.post("/checkout/${checkout.id}/complete")

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals(first, response.toCheckout())
        assertEquals(Cart.MAX_QUANTITY - 1, dependencies.inventoryRepository.findItem(productA)?.onHand)
    }

    @Test
    fun `complete and cancel return not found for unknown checkout`() = serverTest {
        listOf("complete", "cancel").forEach { action ->
            assertEquals(
                HttpStatusCode.NotFound,
                client.post("/checkout/${Uuid.random()}/$action").status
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
    fun `complete returns conflict after cancelling`() = serverTest {
        val checkout = startCheckout()
        val _ = client.post("/checkout/${checkout.id}/cancel")

        val response = client.post("/checkout/${checkout.id}/complete")

        assertEquals(HttpStatusCode.Conflict, response.status)
        assertErrorBody("""{"code":"CHECKOUT_CANCELLED"}""", response)
    }

    @Test
    fun `complete returns conflict after expiry and returns the stock`() = serverTest { dependencies ->
        val reservation = Reservation(
            Uuid.random(),
            cartId,
            2,
            listOf(ReservationLine(productA, 1, Money.usd(1000))),
            now() - 1.minutes
        )
        val _ = dependencies.inventoryRepository.reserve(reservation, now()).unwrap()

        assertEquals(HttpStatusCode.NotFound, client.get("/cart/$cartId/checkout").status)

        val response = client.post("/checkout/${reservation.id}/complete")

        assertEquals(HttpStatusCode.Conflict, response.status)
        assertErrorBody("""{"code":"CHECKOUT_EXPIRED"}""", response)
        assertEquals(0, dependencies.inventoryRepository.findItem(productA)?.reserved)
        assertEquals(2, client.get("/cart/$cartId").toCart().items.size)
    }

    @Test
    fun `complete returns conflict when the cart changed and releases the stock`() {
        val repository = InterleavingCartRepository()

        serverTest(repository) { dependencies ->
            val checkout = startCheckout()
            repository.beforeNextSave = {
                repository.save(CartItemQuantityUpdated(cartId, 3, addedAt, productA, 3)).unwrap()
            }

            val response = client.post("/checkout/${checkout.id}/complete")

            assertEquals(HttpStatusCode.Conflict, response.status)
            assertErrorBody("""{"code":"CART_CHANGED"}""", response)
            assertEquals(0, dependencies.inventoryRepository.findItem(productA)?.reserved)
            assertEquals(HttpStatusCode.NotFound, client.get("/cart/$cartId/checkout").status)

            val repeated = client.post("/checkout/${checkout.id}/complete")

            assertEquals(HttpStatusCode.Conflict, repeated.status)
            assertErrorBody("""{"code":"CART_CHANGED"}""", repeated)
        }
    }

    @Test
    fun `complete and cancel return conflict while completing`() {
        val repository = InterleavingCartRepository()

        serverTest(repository) {
            val checkout = startCheckout()
            repository.beforeNextSave = {
                listOf("complete", "cancel").forEach { action ->
                    val response = client.post("/checkout/${checkout.id}/$action")

                    assertEquals(HttpStatusCode.Conflict, response.status)
                    assertErrorBody("""{"code":"CHECKOUT_IN_PROGRESS"}""", response)
                }
            }

            assertEquals(
                "COMMITTED",
                client.post("/checkout/${checkout.id}/complete").toCheckout().status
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
        val _ = client.post("/checkout/${checkout.id}/complete")

        val response = client.post("/checkout/${checkout.id}/cancel")

        assertEquals(HttpStatusCode.Conflict, response.status)
        assertErrorBody("""{"code":"CHECKOUT_COMPLETED"}""", response)
    }

    @Test
    fun `the cart can be used again after completing`() = serverTest {
        val _ = client.post("/checkout/${startCheckout().id}/complete")

        val response = postItem(body = """{"productId":"$productA","quantity":2}""")

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals(listOf(productA), response.toCart().items.map { it.productId })
        assertEquals(1, startCheckout().items.size)
    }
}
