package io.dfox.commerce.infrastructure.sales.cart

import io.dfox.commerce.domain.sales.shopper.ShopperId
import io.dfox.commerce.infrastructure.messaging.kafka.sales.cart.StreamsCartRepository
import io.dfox.commerce.infrastructure.messaging.kafka.TestLogs
import kotlin.test.AfterTest
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.sales.cart.*
import io.dfox.commerce.service.now
import com.github.michaelbull.result.getError
import com.github.michaelbull.result.unwrap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant
import io.dfox.commerce.infrastructure.messaging.TopicSpecs
import io.dfox.commerce.infrastructure.messaging.events

class CartRepositoryTest {

    private val logs = TestLogs()
    private val aggregates = logs.aggregates()

    @AfterTest
    fun closeLogs() = logs.close()

    private companion object {
        // Enough saves for the readers to overlap many of them, while keeping the tests quick
        const val SAVES = 1000
    }

    @Test
    fun `find cart returns null for unknown cart`() = runBlocking {
        val repository = StreamsCartRepository(aggregates)

        assertNull(repository.findCart(CartId.random()))
    }

    @Test
    fun `find cart reflects all saved events`() = runBlocking {
        val repository = StreamsCartRepository(aggregates)
        val cartId = CartId.random()
        val productA = ProductId.random()
        val productB = ProductId.random()

        repository.save(Cart.create(cartId, ShopperId.random(), now())).unwrap()
        repository.save(
            CartItemAdded(
                id = cartId,
                sequenceNumber = 1,
                createdAt = now(),
                productId = productA,
                productVersion = 0,
                quantity = 1
            )
        ).unwrap()
        repository.save(
            CartItemAdded(
                id = cartId,
                sequenceNumber = 2,
                createdAt = now(),
                productId = productB,
                productVersion = 0,
                quantity = 2
            )
        ).unwrap()
        repository.save(
            CartItemQuantityUpdated(
                id = cartId,
                sequenceNumber = 3,
                createdAt = now(),
                productId = productA,
                quantity = 5
            )
        ).unwrap()
        repository.save(
            CartItemRemoved(
                id = cartId,
                sequenceNumber = 4,
                createdAt = now(),
                productId = productB
            )
        ).unwrap()

        val cart = assertNotNull(repository.findCart(cartId))

        assertEquals(4, cart.version)
        assertEquals(1, cart.size())
        assertEquals(5, cart.findItemByProductId(productA)?.quantity)
        assertNull(cart.findItemByProductId(productB))
    }

    @Test
    fun `rejected event is not stored`() = runBlocking {
        val repository = StreamsCartRepository(aggregates)
        val cartId = CartId.random()
        val productId = ProductId.random()
        val invalidEvent = CartItemAdded(
            id = cartId,
            sequenceNumber = 1,
            createdAt = now(),
            productId = ProductId.random(),
            productVersion = 0,
            quantity = 0
        )

        repository.save(Cart.create(cartId, ShopperId.random(), now())).unwrap()

        assertFailsWith<IllegalStateException> {
            repository.save(invalidEvent)
        }

        assertEquals(0, repository.findCart(cartId)?.version)

        // The rejected event must not have used up its sequence number
        repository.save(
            CartItemAdded(
                id = cartId,
                sequenceNumber = 1,
                createdAt = now(),
                productId,
                productVersion = 0,
                quantity = 1
            )
        ).unwrap()

        val cart = assertNotNull(repository.findCart(cartId))

        assertEquals(1, cart.version)
        assertEquals(1, cart.size())
        assertEquals(1, cart.findItemByProductId(productId)?.quantity)
    }

    @Test
    fun `save rejects cart created for existing cart`() = runBlocking {
        val repository = StreamsCartRepository(aggregates)
        val cartId = CartId.random()

        repository.save(Cart.create(cartId, ShopperId.random(), now())).unwrap()
        repository.save(
            CartItemAdded(
                id = cartId,
                sequenceNumber = 1,
                createdAt = now(),
                productId = ProductId.random(),
                productVersion = 0,
                quantity = 1
            )
        ).unwrap()

        val result = repository.save(Cart.create(cartId, ShopperId.random(), now()))

        assertEquals(CartAlreadyExists(cartId), result.getError())
        assertEquals(1, repository.findCart(cartId)?.version)
        assertEquals(1, repository.findCart(cartId)?.size())
    }

    @Test
    fun `save rejects event for unknown cart`() = runBlocking {
        val repository = StreamsCartRepository(aggregates)
        val cartId = CartId.random()

        val result = repository.save(
            CartItemAdded(
                id = cartId,
                sequenceNumber = 1,
                createdAt = now(),
                productId = ProductId.random(),
                productVersion = 0,
                quantity = 1
            )
        )

        assertEquals(CartNotFound(cartId), result.getError())
        assertNull(repository.findCart(cartId))
    }

    @Test
    fun `save rejects event with unexpected sequence number`() = runBlocking {
        val repository = StreamsCartRepository(aggregates)
        val cartId = CartId.random()

        repository.save(Cart.create(cartId, ShopperId.random(), now())).unwrap()
        repository.save(
            CartItemAdded(
                id = cartId,
                sequenceNumber = 1,
                createdAt = now(),
                productId = ProductId.random(),
                productVersion = 0,
                quantity = 1
            )
        ).unwrap()

        listOf(1, 3).forEach { sequenceNumber ->
            val result = repository.save(
                CartItemAdded(
                    id = cartId,
                    sequenceNumber,
                    createdAt = now(),
                    productId = ProductId.random(),
                    productVersion = 0,
                    quantity = 1
                )
            )

            assertEquals(CartVersionConflict(cartId, 1, sequenceNumber), result.getError())
        }

        assertEquals(1, repository.findCart(cartId)?.version)
        assertEquals(1, repository.findCart(cartId)?.size())
    }

    @Test
    fun `concurrent saves with same sequence number store only one`() = runBlocking {
        repeat(200) {
            val repository = StreamsCartRepository(aggregates)
            val cartId = CartId.random()
            repository.save(Cart.create(cartId, ShopperId.random(), now())).unwrap()

            val saved = (1..8).map {
                async(Dispatchers.Default) {
                    repository.save(
                        CartItemAdded(
                            id = cartId,
                            sequenceNumber = 1,
                            createdAt = now(),
                            productId = ProductId.random(),
                            productVersion = 0,
                            quantity = 1
                        )
                    ).isOk
                }
            }.awaitAll()

            assertEquals(1, saved.count { it })
            assertEquals(1, repository.findCart(cartId)?.version)
            assertEquals(1, repository.findCart(cartId)?.size())
        }
    }

    @Test
    fun `find cart during create returns null or new cart`() = runBlocking {
        repeat(200) {
            val repository = StreamsCartRepository(aggregates)
            val cartId = CartId.random()

            val reader = async(Dispatchers.Default) {
                var cart = repository.findCart(cartId)
                while (cart == null) {
                    cart = repository.findCart(cartId)
                }
                cart
            }

            repository.save(Cart.create(cartId, ShopperId.random(), now())).unwrap()

            assertEquals(0, reader.await().version)
        }
    }

    @Test
    fun `find cart during concurrent saves returns consistent cart`() = runBlocking {
        val repository = StreamsCartRepository(aggregates)
        val cartId = CartId.random()
        val writing = AtomicBoolean(true)
        val created = Cart.create(cartId, ShopperId.random(), now())
        repository.save(created).unwrap()

        val readers = (1..4).map {
            async(Dispatchers.Default) {
                while (writing.get()) {
                    val cart = assertNotNull(repository.findCart(cartId))
                    // Every event adds a new product, so size must always match the version
                    assertEquals(cart.version, cart.size())
                }
            }
        }

        var cart = Cart.applyCreate(created)
        try {
            repeat(SAVES) {
                val event = cart.addItem(
                    productId = ProductId.random(),
                    productVersion = 0,
                    quantity = 1,
                    updatedAt = now()
                ).unwrap()
                repository.save(event).unwrap()
                cart = cart.applyEvent(event)
            }
        } finally {
            writing.set(false)
        }

        readers.awaitAll()
        assertEquals(SAVES, repository.findCart(cartId)?.version)
    }

    @Test
    fun `find events returns events from sequence number`() = runBlocking {
        val repository = StreamsCartRepository(aggregates)
        val cartId = CartId.random()
        val created = Cart.create(cartId, ShopperId.random(), now())
        val added = CartItemAdded(
            id = cartId,
            sequenceNumber = 1,
            createdAt = now(),
            productId = ProductId.random(),
            productVersion = 0,
            quantity = 1
        )
        val updated = CartItemQuantityUpdated(
            id = cartId,
            sequenceNumber = 2,
            createdAt = now(),
            productId = added.productId,
            quantity = 5
        )

        repository.save(created).unwrap()
        repository.save(added).unwrap()
        repository.save(updated).unwrap()

        assertEquals(listOf(created, added, updated), repository.findEvents(cartId, 0))
        assertEquals(listOf(added, updated), repository.findEvents(cartId, 1))
        assertEquals(listOf<CartEvent>(updated), repository.findEvents(cartId, 2))
        assertEquals(emptyList(), repository.findEvents(cartId, 3))
    }

    @Test
    fun `find events only returns events for that cart`() = runBlocking {
        val repository = StreamsCartRepository(aggregates)
        val cartId = CartId.random()
        val created = Cart.create(cartId, ShopperId.random(), now())

        repository.save(created).unwrap()
        repository.save(Cart.create(CartId.random(), ShopperId.random(), now())).unwrap()

        assertEquals(listOf<CartEvent>(created), repository.findEvents(cartId, 0))
    }

    @Test
    fun `find events returns empty for unknown cart`() = runBlocking {
        val repository = StreamsCartRepository(aggregates)

        assertEquals(emptyList(), repository.findEvents(CartId.random(), 0))
    }

    @Test
    fun `records only saved events in its topic in order`() = runBlocking {
        val carts = logs.log(TopicSpecs.carts)
        val repository = StreamsCartRepository(aggregates)
        val cartId = CartId.random()
        val created = Cart.create(cartId, ShopperId.random(), now())
        val added = CartItemAdded(
            id = cartId,
            sequenceNumber = 1,
            createdAt = now(),
            productId = ProductId.random(),
            productVersion = 0,
            quantity = 1
        )

        repository.save(created).unwrap()
        assertEquals(
            CartVersionConflict(cartId, 0, 5),
            repository.save(added.copy(sequenceNumber = 5)).getError()
        )
        repository.save(added).unwrap()

        assertEquals(listOf(created, added), carts.events())
    }

    private val createdAt = Instant.parse("2026-01-01T12:00:00Z")

    // Version 1, holding 1 of a product added at [addedAt]
    private suspend fun CartRepository.saveCart(cartId: CartId, addedAt: Instant) {
        save(Cart.create(cartId, ShopperId.random(), createdAt)).unwrap()
        save(
            CartItemAdded(
                id = cartId,
                sequenceNumber = 1,
                createdAt = addedAt,
                productId = ProductId.random(),
                productVersion = 0,
                quantity = 1
            )
        ).unwrap()
    }

    private suspend fun CartRepository.expire(cartId: CartId, at: Instant) {
        val cart = assertNotNull(findCart(cartId))
        save(cart.expire(at).unwrap()).unwrap()
    }

    @Test
    fun `find due returns carts left long enough longest unchanged first`() = runBlocking {
        val repository = StreamsCartRepository(aggregates)
        val older = CartId.random()
        val newer = CartId.random()
        val recent = CartId.random()
        repository.saveCart(newer, addedAt = createdAt + 2.hours)
        repository.saveCart(older, addedAt = createdAt + 1.hours)
        repository.saveCart(recent, addedAt = createdAt + 3.hours)
        val at = createdAt + 2.hours + Cart.EXPIRES_AFTER

        val due = repository.findDue(at, after = null, size = 10)

        assertEquals(listOf(older, newer), due.items.map { it.id })
        assertNull(due.next)
    }

    @Test
    fun `find due pages through the due carts`() = runBlocking {
        val repository = StreamsCartRepository(aggregates)
        val ids = (1..3).map { hour -> CartId.random().also { repository.saveCart(it, addedAt = createdAt + hour.hours) } }
        val at = createdAt + 3.hours + Cart.EXPIRES_AFTER

        val first = repository.findDue(at, after = null, size = 2)
        val second = repository.findDue(at, after = first.next, size = 2)

        assertEquals(ids.take(2), first.items.map { it.id })
        assertEquals(ids.drop(2), second.items.map { it.id })
        assertNull(second.next)
    }

    @Test
    fun `an expired cart is gone and its ID cannot be used again`() = runBlocking {
        val repository = StreamsCartRepository(aggregates)
        val cartId = CartId.random()
        repository.saveCart(cartId, addedAt = createdAt)
        val at = createdAt + Cart.EXPIRES_AFTER

        repository.expire(cartId, at)

        assertNull(repository.findCart(cartId))
        assertEquals(emptyList(), repository.findEvents(cartId, 0))
        assertEquals(emptyList(), repository.findDue(at, after = null, size = 10).items)
        assertEquals(CartAlreadyExists(cartId), repository.save(Cart.create(cartId, ShopperId.random(), at)).getError())
        assertEquals(
            CartNotFound(cartId),
            repository.save(CartItemRemoved(cartId, sequenceNumber = 3, createdAt = at, ProductId.random())).getError()
        )
    }

    @Test
    fun `a merged cart is gone, and the cart it went into keeps what it was merged from`() = runBlocking {
        val repository = StreamsCartRepository(aggregates)
        val owner = ShopperId.random()
        val (intoId, fromId) = CartId.random() to CartId.random()
        repository.save(Cart.create(intoId, owner, createdAt)).unwrap()
        repository.save(Cart.create(fromId, owner, createdAt)).unwrap()
        val into = checkNotNull(repository.findCart(intoId))
        val from = checkNotNull(repository.findCart(fromId))

        repository.save(into.merge(from, createdAt).unwrap()).unwrap()
        repository.save(from.mergeInto(intoId, createdAt).unwrap()).unwrap()

        assertNull(repository.findCart(fromId))
        assertEquals(emptyList(), repository.findEvents(fromId, 0))
        assertEquals(setOf(fromId), repository.findCart(intoId)?.mergedFrom)
    }
}
