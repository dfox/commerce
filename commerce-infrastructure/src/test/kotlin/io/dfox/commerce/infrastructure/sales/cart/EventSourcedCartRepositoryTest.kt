package io.dfox.commerce.infrastructure.sales.cart

import io.dfox.commerce.infrastructure.store.ValueSpec
import java.util.concurrent.atomic.AtomicInteger
import io.dfox.commerce.infrastructure.cartRepository
import kotlin.test.AfterTest
import io.dfox.commerce.infrastructure.TestServers
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.sales.cart.*
import io.dfox.commerce.service.now
import com.github.michaelbull.result.getError
import com.github.michaelbull.result.unwrap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant
import io.dfox.commerce.infrastructure.messaging.TopicSpecs
import io.dfox.commerce.infrastructure.messaging.events
import io.dfox.commerce.infrastructure.messaging.storeIn
import io.dfox.commerce.infrastructure.store.Store
import io.dfox.commerce.infrastructure.store.StoreChanges

class EventSourcedCartRepositoryTest {

    private val servers = TestServers()

    /** The carts on the test's store, which is what this tests, rather than the ones the other tests save through */
    private fun storedCarts() = EventSourcedCartRepository(servers.aggregateLog(TopicSpecs.carts), servers.store)

    @AfterTest
    fun closeServers() = servers.close()

    private companion object {
        // Enough saves for the readers to overlap many of them, while keeping the tests quick
        const val SAVES = 1000
    }

    @Test
    fun testFindCartReturnsNullForUnknownCart() = runBlocking {
        val repository = storedCarts()

        assertNull(repository.findCart(CartId.random()))
    }

    @Test
    fun testFindCartReflectsAllSavedEvents() = runBlocking {
        val repository = storedCarts()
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
        val repository = storedCarts()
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
        val repository = storedCarts()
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
        val repository = storedCarts()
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
        val repository = storedCarts()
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
            val repository = storedCarts()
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
            val repository = storedCarts()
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
        val repository = storedCarts()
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
        val repository = storedCarts()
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
        val repository = storedCarts()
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

    /** Projects [event] just before the next snapshot is written, as the node that owns its cart could */
    private class ProjectingBeforeSnapshotStore(
        private val event: CartEvent,
        private val delegate: Store
    ) : Store by delegate {
        private var projected = false

        override suspend fun write(changes: StoreChanges) {
            val snapshot = changes.changes.any { it is StoreChanges.Change.Put<*> && it.spec == EventSourcedCartRepository.SNAPSHOTS }
            if (snapshot && !projected) {
                projected = true
                val key = event.id.toString()
                delegate.write(
                    StoreChanges()
                        .put(EventSourcedCartRepository.EVENTS, "$key/${event.sequenceNumber}", event)
                        .put(EventSourcedCartRepository.VERSIONS, key, event.sequenceNumber)
                        .index(EventSourcedCartRepository.BEHIND_SNAPSHOT, key)
                )
            }
            delegate.write(changes)
        }
    }

    @Test
    fun testASaveProjectedWhileASnapshotIsWrittenLeavesTheCartBehindItsSnapshot() = runBlocking {
        val cartId = CartId.random()
        val added = CartItemAdded(
            id = cartId,
            sequenceNumber = 1,
            createdAt = now(),
            productId = ProductId.random(),
            productVersion = 0,
            quantity = 1
        )
        val repository = EventSourcedCartRepository(servers.aggregateLog(TopicSpecs.carts), ProjectingBeforeSnapshotStore(added, servers.store))
        repository.save(Cart.create(cartId, now())).unwrap()

        assertEquals(1, repository.updateSnapshots().updated)

        // The snapshot is of version 0, and the save of version 1 still needs one
        assertEquals(1, repository.updateSnapshots().updated)
        assertEquals(1, repository.findCart(cartId)?.version)
    }

    @Test
    fun testUpdateSnapshotsReportsFailedCartAndUpdatesTheOthers() = runBlocking {
        val repository = storedCarts()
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
        val repository = storedCarts()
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
        val repository = storedCarts()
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
        val store = EventCountingStore(servers.store)
        val repository = EventSourcedCartRepository(servers.aggregateLog(TopicSpecs.carts), store)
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
        store.eventsRead.set(0)

        // Read from the snapshot alone
        assertEquals(1, assertNotNull(repository.findCart(cartId)).version)
        assertEquals(0, store.eventsRead.get())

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
        store.eventsRead.set(0)

        // The snapshot, and the one event after it
        assertEquals(2, assertNotNull(repository.findCart(cartId)).version)
        assertEquals(1, store.eventsRead.get())
    }

    /** Counts the cart events read from [delegate], to show when a cart is read from its snapshot alone */
    private class EventCountingStore(private val delegate: Store) : Store by delegate {
        val eventsRead = AtomicInteger()

        override suspend fun <V : Any> find(spec: ValueSpec<V>, key: String): V? {
            if (spec == EventSourcedCartRepository.EVENTS) {
                val _ = eventsRead.incrementAndGet()
            }
            return delegate.find(spec, key)
        }

        override suspend fun <V : Any> findAll(spec: ValueSpec<V>, keys: Collection<String>): Map<String, V> {
            if (spec == EventSourcedCartRepository.EVENTS) {
                val _ = eventsRead.addAndGet(keys.size)
            }
            return delegate.findAll(spec, keys)
        }
    }

    @Test
    fun testFindEventsReturnsEventsFromSequenceNumber() = runBlocking {
        val repository = storedCarts()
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
        val repository = storedCarts()
        val cartId = CartId.random()
        val created = Cart.create(cartId, now())

        repository.save(created).unwrap()
        repository.save(Cart.create(CartId.random(), now())).unwrap()

        assertEquals(listOf<CartEvent>(created), repository.findEvents(cartId, 0))
    }

    @Test
    fun testFindEventsReturnsEmptyForUnknownCart() = runBlocking {
        val repository = storedCarts()

        assertEquals(emptyList(), repository.findEvents(CartId.random(), 0))
    }

    @Test
    fun testRecordsOnlySavedEventsInItsTopicInOrder() = runBlocking {
        val carts = servers.log(TopicSpecs.carts)
        val repository = EventSourcedCartRepository(storeIn(carts), servers.store)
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
    private suspend fun EventSourcedCartRepository.saveCart(cartId: CartId, addedAt: Instant) {
        save(Cart.create(cartId, createdAt)).unwrap()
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

    private suspend fun EventSourcedCartRepository.expire(cartId: CartId, at: Instant) {
        val cart = assertNotNull(findCart(cartId))
        save(cart.expire(at).unwrap()).unwrap()
    }

    @Test
    fun testFindDueReturnsCartsLeftLongEnoughLongestUnchangedFirst() = runBlocking {
        val repository = storedCarts()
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
    fun testFindDuePagesThroughTheDueCarts() = runBlocking {
        val repository = storedCarts()
        val ids = (1..3).map { hour -> CartId.random().also { repository.saveCart(it, addedAt = createdAt + hour.hours) } }
        val at = createdAt + 3.hours + Cart.EXPIRES_AFTER

        val first = repository.findDue(at, after = null, size = 2)
        val second = repository.findDue(at, after = first.next, size = 2)

        assertEquals(ids.take(2), first.items.map { it.id })
        assertEquals(ids.drop(2), second.items.map { it.id })
        assertNull(second.next)
    }

    @Test
    fun testAnExpiredCartIsGoneAndItsIdCannotBeUsedAgain() = runBlocking {
        val repository = storedCarts()
        val cartId = CartId.random()
        repository.saveCart(cartId, addedAt = createdAt)
        val at = createdAt + Cart.EXPIRES_AFTER

        repository.expire(cartId, at)

        assertNull(repository.findCart(cartId))
        assertEquals(emptyList(), repository.findEvents(cartId, 0))
        assertEquals(emptyList(), repository.findDue(at, after = null, size = 10).items)
        assertEquals(CartAlreadyExists(cartId), repository.save(Cart.create(cartId, at)).getError())
        assertEquals(
            CartNotFound(cartId),
            repository.save(CartItemRemoved(cartId, sequenceNumber = 3, createdAt = at, ProductId.random())).getError()
        )
    }

    @Test
    fun testAnExpiredCartLeavesOnlyTheVersionItExpiredAtInTheStore() = runBlocking {
        val store = servers.store
        val repository = EventSourcedCartRepository(servers.aggregateLog(TopicSpecs.carts), store)
        val cartId = CartId.random()
        val key = cartId.toString()
        repository.saveCart(cartId, addedAt = createdAt)
        assertEquals(1, repository.updateSnapshots().updated)

        repository.expire(cartId, createdAt + Cart.EXPIRES_AFTER)

        assertNull(store.find(EventSourcedCartRepository.VERSIONS, key))
        assertNull(store.find(EventSourcedCartRepository.SNAPSHOTS, key))
        assertEquals(emptyMap(), store.findAll(EventSourcedCartRepository.EVENTS, listOf("$key/0", "$key/1")))
        assertEquals(emptyList(), store.findMembers(EventSourcedCartRepository.BEHIND_SNAPSHOT, null, 10))
        assertEquals(emptyList(), store.findMembers(EventSourcedCartRepository.BY_LAST_CHANGE, null, 10))
        assertEquals(2, store.find(EventSourcedCartRepository.EXPIRED, key))
    }

    /** Projects the cart's expiry just before the next snapshot is written, as the node that owns it could */
    private class ExpiringBeforeSnapshotStore(
        private val cartId: CartId,
        private val delegate: Store
    ) : Store by delegate {
        private var expired = false

        override suspend fun write(changes: StoreChanges) {
            val snapshot = changes.changes.any { it is StoreChanges.Change.Put<*> && it.spec == EventSourcedCartRepository.SNAPSHOTS }
            if (snapshot && !expired) {
                expired = true
                val key = cartId.toString()
                delegate.write(
                    StoreChanges()
                        .delete(EventSourcedCartRepository.EVENTS, "$key/0")
                        .delete(EventSourcedCartRepository.VERSIONS, key)
                        .delete(EventSourcedCartRepository.SNAPSHOTS, key)
                        .put(EventSourcedCartRepository.EXPIRED, key, 1)
                )
            }
            delegate.write(changes)
        }
    }

    @Test
    fun testAnExpiryProjectedWhileASnapshotIsWrittenLeavesNoSnapshot() = runBlocking {
        val cartId = CartId.random()
        val store = ExpiringBeforeSnapshotStore(cartId, servers.store)
        val repository = EventSourcedCartRepository(servers.aggregateLog(TopicSpecs.carts), store)
        repository.save(Cart.create(cartId, createdAt)).unwrap()

        val _ = repository.updateSnapshots()

        assertNull(store.find(EventSourcedCartRepository.SNAPSHOTS, cartId.toString()))
    }
}
