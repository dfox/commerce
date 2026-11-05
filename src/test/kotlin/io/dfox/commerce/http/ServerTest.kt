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
import io.dfox.commerce.domain.Product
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
import kotlin.time.Instant
import kotlin.uuid.Uuid
import io.dfox.commerce.api.Cart as ApiCart
import io.dfox.commerce.api.Event as ApiEvent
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
            configureRouting(dependencies.cartService)
        }

        // Version 2, holding 1 of productA and 2 of productB
        val created = Cart.create(cartId, createdAt)
        val itemAdded1 = Cart.applyCreate(created).addItem(productA, 1, addedAt).unwrap()
        val itemAdded2 = Cart.applyCreate(created).applyEvent(itemAdded1).addItem(productB, 2, addedAt).unwrap()
        dependencies.cartRepository.save(created).unwrap()
        dependencies.cartRepository.save(itemAdded1).unwrap()
        dependencies.cartRepository.save(itemAdded2).unwrap()

        block(dependencies)
    }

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

    @Test
    fun `test root endpoint`() = testApplication {
        val dependencies = Dependencies()

        application {
            configureSerialization()
            configureRouting(dependencies.cartService)
        }

        val response = client.get("/cart/9044d7c4-7bea-4370-b9a5-cb6461b67ca2")

        assertEquals(2, response.toCart().items.size)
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
    fun `items stay in the order they were added when quantities change`() = serverTest {
        val newProduct = Uuid.random()
        val _ = postItem(body = """{"productId":"$newProduct","quantity":1}""")

        val response = patchQuantity(body = """{"quantity":5}""")

        assertEquals(listOf(productA, productB, newProduct), response.toCart().items.map { it.productId })
    }

    @Test
    fun `post rejects invalid quantities without storing them`() = serverTest { dependencies ->
        listOf(0, -1).forEach { quantity ->
            val response = postItem(body = """{"productId":"$productA","quantity":$quantity}""")

            assertEquals(HttpStatusCode.BadRequest, response.status)
            assertEquals("Invalid quantity: $quantity", response.bodyAsText())
        }

        assertEquals(2, dependencies.cartRepository.findCart(cartId)?.version)
    }

    @Test
    fun `post rejects quantity above the limit`() = serverTest { dependencies ->
        val response = postItem(
            body = """{"productId":"$productA","quantity":${Cart.MAX_QUANTITY}}"""
        )

        assertEquals(HttpStatusCode.BadRequest, response.status)
        assertEquals("Quantity too large: 1 + ${Cart.MAX_QUANTITY}", response.bodyAsText())
        assertEquals(2, dependencies.cartRepository.findCart(cartId)?.version)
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
    fun `patch rejects invalid quantities without storing them`() = serverTest { dependencies ->
        listOf(0, -1, Cart.MAX_QUANTITY + 1).forEach { quantity ->
            val response = patchQuantity(body = """{"quantity":$quantity}""")

            assertEquals(HttpStatusCode.BadRequest, response.status)
            assertEquals("Invalid quantity: $quantity", response.bodyAsText())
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
        val product = Product(Uuid.random(), "sku456", "Gadget", "A handy gadget")
        dependencies.productRepository.save(product)

        val response = client.get("/products")

        assertEquals(HttpStatusCode.OK, response.status)

        val products = commerceObjectMapper.readValue(response.bodyAsText(), Array<ApiProduct>::class.java)
        val names = products.map { it.name }
        assertEquals(names.sorted(), names)
        assertEquals(
            ApiProduct(product.id, "sku456", "Gadget", "A handy gadget"),
            products.single { it.id == product.id }
        )
    }

    @Test
    fun `seeded products have unique skus`() = serverTest {
        val response = client.get("/products")

        val products = commerceObjectMapper.readValue(response.bodyAsText(), Array<ApiProduct>::class.java)
        assertEquals(12, products.size)
        assertEquals(12, products.map { it.sku }.toSet().size)
    }

    @Test
    fun `cart changes return product details for every item`() = serverTest { dependencies ->
        dependencies.productRepository.save(Product(productA, "skuA", "Product A", "The first"))
        dependencies.productRepository.save(Product(productB, "skuB", "Product B", "The second"))
        val newProduct = Uuid.random()
        dependencies.productRepository.save(Product(newProduct, "skuC", "Product C", "The third"))

        val added = postItem(body = """{"productId":"$newProduct","quantity":1}""").toCart()
        assertEquals(setOf("Product A", "Product B", "Product C"), added.items.map { it.name }.toSet())

        val patched = patchQuantity(body = """{"quantity":5}""").toCart()
        assertEquals(setOf("Product A", "Product B", "Product C"), patched.items.map { it.name }.toSet())

        val removed = client.delete("/cart/$cartId/items/$newProduct").toCart()
        assertEquals(setOf("Product A", "Product B"), removed.items.map { it.name }.toSet())
    }

    @Test
    fun `events replays recent events and streams new ones`() = serverTest {
        val newProduct = Uuid.random()
        val received = mutableListOf<ServerSentEvent>()
        val sseClient = createClient { install(SSE) }

        // Seeding Dependencies saves 3 events and seeding this test's cart saves 3 more, so the
        // oldest has already been dropped from the replay. Heartbeats aren't events.
        sseClient.sse("/events") {
            incoming.filter { it.data != null }.take(CartRepository.EVENT_REPLAY_SIZE + 1).collect { event ->
                received.add(event)
                if (received.size == CartRepository.EVENT_REPLAY_SIZE) {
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
}
