package io.dfox.commerce.infrastructure.sales.cart

import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.sales.cart.*
import io.dfox.commerce.service.EVENT_BUFFER_SIZE
import io.dfox.commerce.service.EVENT_REPLAY_SIZE
import io.dfox.commerce.service.now
import com.github.michaelbull.result.getError
import com.github.michaelbull.result.unwrap
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame

class InMemoryCartRepositoryTest {

    private companion object {
        // Enough saves for the readers to overlap many of them, while keeping the tests quick
        const val SAVES = 1000
    }

    @Test
    fun testFindCartReturnsNullForUnknownCart() = runBlocking {
        val repository = InMemoryCartRepository()

        assertNull(repository.findCart(CartId.random()))
    }

    @Test
    fun testFindCartReflectsAllSavedEvents() = runBlocking {
        val repository = InMemoryCartRepository()
        val cartId = CartId.random()
        val productA = ProductId.random()
        val productB = ProductId.random()

        repository.save(Cart.create(cartId, now())).unwrap()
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
    fun testRejectedEventIsNotStored() = runBlocking {
        val repository = InMemoryCartRepository()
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

        repository.save(Cart.create(cartId, now())).unwrap()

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
    fun testSaveRejectsCartCreatedForExistingCart() = runBlocking {
        val repository = InMemoryCartRepository()
        val cartId = CartId.random()

        repository.save(Cart.create(cartId, now())).unwrap()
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

        val result = repository.save(Cart.create(cartId, now()))

        assertEquals(CartAlreadyExists(cartId), result.getError())
        assertEquals(1, repository.findCart(cartId)?.version)
        assertEquals(1, repository.findCart(cartId)?.size())
    }

    @Test
    fun testSaveRejectsEventForUnknownCart() = runBlocking {
        val repository = InMemoryCartRepository()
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
    fun testSaveRejectsEventWithUnexpectedSequenceNumber() = runBlocking {
        val repository = InMemoryCartRepository()
        val cartId = CartId.random()

        repository.save(Cart.create(cartId, now())).unwrap()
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
    fun testConcurrentSavesWithSameSequenceNumberStoreOnlyOne() = runBlocking {
        repeat(200) {
            val repository = InMemoryCartRepository()
            val cartId = CartId.random()
            repository.save(Cart.create(cartId, now())).unwrap()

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
    fun testFindCartDuringCreateReturnsNullOrNewCart() = runBlocking {
        repeat(200) {
            val repository = InMemoryCartRepository()
            val cartId = CartId.random()

            val reader = async(Dispatchers.Default) {
                var cart = repository.findCart(cartId)
                while (cart == null) {
                    cart = repository.findCart(cartId)
                }
                cart
            }

            repository.save(Cart.create(cartId, now())).unwrap()

            assertEquals(0, reader.await().version)
        }
    }

    @Test
    fun testFindCartDuringConcurrentSavesReturnsConsistentCart() = runBlocking {
        val repository = InMemoryCartRepository()
        val cartId = CartId.random()
        val writing = AtomicBoolean(true)
        val created = Cart.create(cartId, now())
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
    fun testFindCartDuringSavesAndSnapshotUpdatesReturnsConsistentCart() = runBlocking {
        val repository = InMemoryCartRepository()
        val cartId = CartId.random()
        val writing = AtomicBoolean(true)
        val created = Cart.create(cartId, now())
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
        val updater = async(Dispatchers.Default) {
            while (writing.get()) {
                val _ = repository.updateSnapshots()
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
        updater.await()
        assertEquals(SAVES, repository.findCart(cartId)?.version)
    }

    @Test
    fun testUpdateSnapshotsOnlyUpdatesCartsThatAreBehind() = runBlocking {
        val repository = InMemoryCartRepository()
        val cartA = CartId.random()
        val cartB = CartId.random()

        assertEquals(0, repository.updateSnapshots().updated)

        repository.save(Cart.create(cartA, now())).unwrap()
        repository.save(Cart.create(cartB, now())).unwrap()
        assertEquals(2, repository.updateSnapshots().updated)
        assertEquals(0, repository.updateSnapshots().updated)

        repository.save(
            CartItemAdded(
                id = cartA,
                sequenceNumber = 1,
                createdAt = now(),
                productId = ProductId.random(),
                productVersion = 0,
                quantity = 1
            )
        ).unwrap()
        assertEquals(1, repository.updateSnapshots().updated)
        assertEquals(0, repository.updateSnapshots().updated)
    }

    @Test
    fun testUpdateSnapshotsReportsFailedCartAndUpdatesTheOthers() = runBlocking {
        val repository = InMemoryCartRepository()
        val goodCart = CartId.random()
        val badCart = CartId.random()

        repository.save(Cart.create(goodCart, now())).unwrap()
        repository.save(Cart.create(badCart, now())).unwrap()
        // Saving doesn't check the item exists, so this only fails when replayed
        repository.save(
            CartItemRemoved(
                id = badCart,
                sequenceNumber = 1,
                createdAt = now(),
                productId = ProductId.random()
            )
        ).unwrap()

        val first = repository.updateSnapshots()
        assertEquals(1, first.updated)
        assertEquals(setOf(badCart), first.failures.keys)
        assertIs<IllegalStateException>(first.failures[badCart])

        val second = repository.updateSnapshots()
        assertEquals(0, second.updated)
        assertEquals(setOf(badCart), second.failures.keys)
    }

    @Test
    fun testFindCartReflectsEventsSavedAfterSnapshotUpdate() = runBlocking {
        val repository = InMemoryCartRepository()
        val cartId = CartId.random()
        val productA = ProductId.random()
        val productB = ProductId.random()

        repository.save(Cart.create(cartId, now())).unwrap()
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
        val _ = repository.updateSnapshots()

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

        val behind = assertNotNull(repository.findCart(cartId))
        assertEquals(3, behind.version)
        assertEquals(5, behind.findItemByProductId(productA)?.quantity)
        assertEquals(2, behind.findItemByProductId(productB)?.quantity)

        val _ = repository.updateSnapshots()

        val updated = assertNotNull(repository.findCart(cartId))
        assertEquals(3, updated.version)
        assertEquals(5, updated.findItemByProductId(productA)?.quantity)
        assertEquals(2, updated.findItemByProductId(productB)?.quantity)
    }

    @Test
    fun testSaveDetectsConflictWhenSnapshotIsBehind() = runBlocking {
        val repository = InMemoryCartRepository()
        val cartId = CartId.random()

        repository.save(Cart.create(cartId, now())).unwrap()
        val _ = repository.updateSnapshots()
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

        assertEquals(CartVersionConflict(cartId, 1, 1), result.getError())
    }

    @Test
    fun testFindCartReturnsSnapshotWhenUpToDate() = runBlocking {
        val repository = InMemoryCartRepository()
        val cartId = CartId.random()

        repository.save(Cart.create(cartId, now())).unwrap()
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
        val _ = repository.updateSnapshots()

        val snapshot = assertNotNull(repository.findCart(cartId))

        assertEquals(1, snapshot.version)
        assertSame(snapshot, repository.findCart(cartId))

        repository.save(
            CartItemAdded(
                id = cartId,
                sequenceNumber = 2,
                createdAt = now(),
                productId = ProductId.random(),
                productVersion = 0,
                quantity = 1
            )
        ).unwrap()

        val behind = assertNotNull(repository.findCart(cartId))

        assertEquals(2, behind.version)
        assertNotSame(snapshot, behind)
    }

    @Test
    fun testFindEventsReturnsEventsFromSequenceNumber() = runBlocking {
        val repository = InMemoryCartRepository()
        val cartId = CartId.random()
        val created = Cart.create(cartId, now())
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
    fun testFindEventsOnlyReturnsEventsForThatCart() = runBlocking {
        val repository = InMemoryCartRepository()
        val cartId = CartId.random()
        val created = Cart.create(cartId, now())

        repository.save(created).unwrap()
        repository.save(Cart.create(CartId.random(), now())).unwrap()

        assertEquals(listOf<CartEvent>(created), repository.findEvents(cartId, 0))
    }

    @Test
    fun testFindEventsReturnsEmptyForUnknownCart() = runBlocking {
        val repository = InMemoryCartRepository()

        assertEquals(emptyList(), repository.findEvents(CartId.random(), 0))
    }

    @Test
    fun testEventsPublishesOnlySavedEvents() = runBlocking {
        val repository = InMemoryCartRepository()
        val cartId = CartId.random()
        val created = Cart.create(cartId, now())
        val conflicting = CartItemAdded(
            id = cartId,
            sequenceNumber = 5,
            createdAt = now(),
            productId = ProductId.random(),
            productVersion = 0,
            quantity = 1
        )

        repository.save(created).unwrap()
        assertEquals(
            CartVersionConflict(cartId, 0, 5),
            repository.save(conflicting).getError()
        )

        assertEquals(listOf<CartEvent>(created), repository.events.replayCache)
    }

    @Test
    fun testEventsDeliversNewEventsToSubscribers() = runBlocking {
        val repository = InMemoryCartRepository()
        val cartId = CartId.random()
        val created = Cart.create(cartId, now())
        val added = CartItemAdded(
            id = cartId,
            sequenceNumber = 1,
            createdAt = now(),
            productId = ProductId.random(),
            productVersion = 0,
            quantity = 1
        )

        val received = async(start = CoroutineStart.UNDISPATCHED) {
            repository.events.take(2).toList()
        }

        repository.save(created).unwrap()
        repository.save(added).unwrap()

        assertEquals(listOf(created, added), received.await())
    }

    @Test
    fun testFailingSubscriberDoesNotFailSaveOrOtherSubscribers() = runBlocking {
        val repository = InMemoryCartRepository()
        val created = Cart.create(CartId.random(), now())

        val failing = async(start = CoroutineStart.UNDISPATCHED) {
            runCatching {
                repository.events.collect { throw IllegalStateException("Subscriber failed") }
            }
        }
        val other = async(start = CoroutineStart.UNDISPATCHED) { repository.events.first() }

        repository.save(created).unwrap()

        assertEquals(created, other.await())
        assertEquals("Subscriber failed", failing.await().exceptionOrNull()?.message)
        assertNotNull(repository.findCart(created.id))
        Unit
    }

    @Test
    fun testSlowSubscriberDoesNotHoldUpSaves() = runBlocking {
        val repository = InMemoryCartRepository()
        val cartId = CartId.random()
        val saves = (EVENT_REPLAY_SIZE + EVENT_BUFFER_SIZE) * 2

        val slow = launch(start = CoroutineStart.UNDISPATCHED) {
            repository.events.collect { awaitCancellation() }
        }

        repository.save(Cart.create(cartId, now())).unwrap()
        (1..saves).forEach { sequenceNumber ->
            repository.save(
                CartItemAdded(
                    id = cartId,
                    sequenceNumber,
                    createdAt = now(),
                    productId = ProductId.random(),
                    productVersion = 0,
                    quantity = 1
                )
            ).unwrap()
        }
        slow.cancel()

        assertEquals(saves, repository.findCart(cartId)?.version)
        assertEquals(saves, repository.events.replayCache.last().sequenceNumber)
    }
}
