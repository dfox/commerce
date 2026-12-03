package io.dfox.commerce.infrastructure.messaging.kafka

import io.dfox.commerce.domain.sales.shopper.ShopperId
import com.github.michaelbull.result.getError
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.sales.cart.Cart
import io.dfox.commerce.domain.sales.cart.CartAlreadyExists
import io.dfox.commerce.domain.sales.cart.CartId
import io.dfox.commerce.domain.sales.cart.CartItemAdded
import io.dfox.commerce.domain.sales.cart.CartNotFound
import io.dfox.commerce.domain.sales.cart.CartRepository
import io.dfox.commerce.domain.sales.cart.CartVersionConflict
import io.dfox.commerce.infrastructure.messaging.TopicSpecs
import io.dfox.commerce.infrastructure.messaging.kafka.sales.cart.StreamsCartRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

/** Carts saved as commands through Kafka Streams, on a real broker */
class StreamsCartRepositoryTest {

    private val logs = TestLogs()
    // The carts' topic is still where they're saved, so it's made first, as KafkaTopics makes it
    private val cartsLog = logs.log(TopicSpecs.carts)
    private val nodes = mutableListOf<StreamsAggregates>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val at = Instant.parse("2026-01-01T12:00:00Z")
    private val productA = ProductId.random()
    private val productB = ProductId.random()

    @AfterTest
    fun close() {
        scope.cancel()
        nodes.forEach { it.close() }
        logs.close()
    }

    private suspend fun node(): CartRepository =
        StreamsAggregates(logs.config, createTempDirectory("aggregates-test"), waitLimit = 1.minutes)
            .also { aggregates ->
                nodes.add(aggregates)
                aggregates.start(scope)
            }
            .let(::StreamsCartRepository)

    /** Saves a new cart, last changed [createdAt], holding 1 of productA, so it's at version 1 */
    private suspend fun CartRepository.saveCart(id: CartId = CartId.random(), createdAt: Instant = at): Cart {
        val created = Cart.create(id, ShopperId.random(), createdAt)
        save(created).unwrap()
        val added = Cart.applyCreate(created).addItem(productA, productVersion = 0, quantity = 1, createdAt).unwrap()
        save(added).unwrap()
        return Cart.applyCreate(created).applyEvent(added)
    }

    @Test
    fun `a cart is read as it is with its events`() = runBlocking {
        val carts = node()
        val cart = carts.saveCart()
        carts.save(cart.addItem(productB, productVersion = 0, quantity = 2, at).unwrap()).unwrap()

        val read = assertNotNull(carts.findCart(cart.id))
        assertEquals(2, read.version)
        assertEquals(listOf(1, 2), read.items.map { it.quantity })
        assertEquals(listOf(1, 2), carts.findEvents(cart.id, 1).map { it.sequenceNumber })
    }

    @Test
    fun `a stale change is a conflict`() = runBlocking {
        val carts = node()
        val cart = carts.saveCart()
        carts.save(cart.addItem(productB, productVersion = 0, quantity = 2, at).unwrap()).unwrap()

        val stale = cart.updateQuantity(productA, quantity = 3, at).unwrap()

        assertEquals(CartVersionConflict(cart.id, 2, 2), carts.save(stale).getError())
    }

    @Test
    fun `carts come due longest unchanged first and an expired one is gone for good`() = runBlocking {
        val carts = node()
        val older = carts.saveCart(createdAt = at)
        val newer = carts.saveCart(createdAt = at + 1.days)
        val due = at + 40.days

        assertEquals(listOf(older.id, newer.id), carts.findDue(due, after = null, size = 10).items.map { it.id })

        carts.save(older.expire(due).unwrap()).unwrap()

        assertNull(carts.findCart(older.id))
        assertEquals(emptyList(), carts.findEvents(older.id, 0))
        assertEquals(listOf(newer.id), carts.findDue(due, after = null, size = 10).items.map { it.id })
        assertEquals(CartAlreadyExists(older.id), carts.save(Cart.create(older.id, ShopperId.random(), due)).getError())
        assertEquals(CartNotFound(older.id), carts.save(older.updateQuantity(productA, 2, due).unwrap()).getError())
    }

    @Test
    fun `an event the cart refuses fails its save and the next save is still made`() = runBlocking {
        val carts = node()
        val cart = carts.saveCart()
        // A bug's event: productA again, which the cart already holds, at the right version
        val twice = CartItemAdded(cart.id, sequenceNumber = 2, createdAt = at, productA, productVersion = 0, quantity = 1)

        val _ = assertFailsWith<IllegalStateException> { carts.save(twice) }
        carts.save(cart.addItem(productB, productVersion = 0, quantity = 2, at).unwrap()).unwrap()

        assertEquals(2, carts.findCart(cart.id)?.version)
    }
}
