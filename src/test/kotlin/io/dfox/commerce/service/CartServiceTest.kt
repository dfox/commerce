package io.dfox.commerce.service

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Result
import com.github.michaelbull.result.getError
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.Cart
import io.dfox.commerce.domain.CartEvent
import io.dfox.commerce.domain.CartItemAdded
import io.dfox.commerce.domain.CartRepository
import io.dfox.commerce.domain.CartRepositoryError
import io.dfox.commerce.domain.CartVersionConflict
import io.dfox.commerce.domain.InMemoryCartRepository
import io.dfox.commerce.domain.InMemoryProductRepository
import io.dfox.commerce.domain.now
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.uuid.Uuid

class CartServiceTest {

    private val cartId = Uuid.random()
    private val productA = Uuid.random()
    private val productB = Uuid.random()
    private val cartRepository = InMemoryCartRepository()
    private val productRepository = InMemoryProductRepository()
    private val service = CartService(cartRepository, productRepository)

    /** Rejects every save, as if another writer always got in after the service's read */
    private class ConflictingCartRepository(
        private val delegate: CartRepository
    ) : CartRepository by delegate {

        override suspend fun save(event: CartEvent): Result<Unit, CartRepositoryError> =
            Err(CartVersionConflict(event.id, event.sequenceNumber, event.sequenceNumber))
    }

    // Version 1, holding 1 of productA
    private suspend fun saveCart() {
        cartRepository.save(Cart.create(cartId, now())).unwrap()
        cartRepository.save(CartItemAdded(cartId, 1, now(), productA, 1)).unwrap()
    }

    @Test
    fun testFindCartReturnsCart() = runBlocking {
        saveCart()

        val cart = service.findCart(cartId).unwrap()

        assertEquals(cartId, cart.id)
        assertEquals(1, cart.version)
    }

    @Test
    fun testFindCartReportsUnknownCart() = runBlocking {
        assertEquals(
            CartNotFound(cartId),
            service.findCart(cartId).getError()
        )
    }

    @Test
    fun testAddItemStoresNewItem() = runBlocking {
        saveCart()

        val cart = service.addItem(cartId, productB, 3).unwrap()

        assertEquals(2, cart.version)
        assertEquals(3, cart.findItemByProductId(productB)?.quantity)
        assertEquals(3, cartRepository.findCart(cartId)?.findItemByProductId(productB)?.quantity)
    }

    @Test
    fun testAddItemSumsQuantityOfExistingItem() = runBlocking {
        saveCart()

        val cart = service.addItem(cartId, productA, 3).unwrap()

        assertEquals(4, cart.findItemByProductId(productA)?.quantity)
        assertEquals(4, cartRepository.findCart(cartId)?.findItemByProductId(productA)?.quantity)
    }

    @Test
    fun testAddItemReportsUnknownCart() = runBlocking {
        assertEquals(
            CartNotFound(cartId),
            service.addItem(cartId, productA, 1).getError()
        )
    }

    @Test
    fun testAddItemReportsInvalidQuantityWithoutStoring() = runBlocking {
        saveCart()

        assertEquals(
            InvalidQuantity(0),
            service.addItem(cartId, productB, 0).getError()
        )
        assertEquals(1, cartRepository.findCart(cartId)?.version)
    }

    @Test
    fun testAddItemReportsQuantityLimitExceeded() = runBlocking {
        saveCart()

        assertEquals(
            QuantityLimitExceeded(cartId, productA, 1, Cart.MAX_QUANTITY),
            service.addItem(cartId, productA, Cart.MAX_QUANTITY).getError()
        )
        assertEquals(1, cartRepository.findCart(cartId)?.version)
    }

    @Test
    fun testChangeItemQuantityStoresQuantity() = runBlocking {
        saveCart()

        val cart = service.changeItemQuantity(cartId, productA, 5).unwrap()

        assertEquals(2, cart.version)
        assertEquals(5, cart.findItemByProductId(productA)?.quantity)
        assertEquals(5, cartRepository.findCart(cartId)?.findItemByProductId(productA)?.quantity)
    }

    @Test
    fun testChangeItemQuantityReportsUnknownCart() = runBlocking {
        assertEquals(
            CartNotFound(cartId),
            service.changeItemQuantity(cartId, productA, 5).getError()
        )
    }

    @Test
    fun testChangeItemQuantityReportsMissingItem() = runBlocking {
        saveCart()

        assertEquals(
            ItemNotInCart(cartId, productB),
            service.changeItemQuantity(cartId, productB, 5).getError()
        )
    }

    @Test
    fun testChangeItemQuantityReportsInvalidQuantityWithoutStoring() = runBlocking {
        saveCart()

        assertEquals(
            InvalidQuantity(0),
            service.changeItemQuantity(cartId, productA, 0).getError()
        )
        assertEquals(1, cartRepository.findCart(cartId)?.findItemByProductId(productA)?.quantity)
    }

    @Test
    fun testChangeItemQuantityReportsMissingItemBeforeInvalidQuantity() = runBlocking {
        saveCart()

        assertEquals(
            ItemNotInCart(cartId, productB),
            service.changeItemQuantity(cartId, productB, 0).getError()
        )
    }

    @Test
    fun testRemoveItemStoresRemoval() = runBlocking {
        saveCart()

        val cart = service.removeItem(cartId, productA).unwrap()

        assertEquals(2, cart.version)
        assertNull(cart.findItemByProductId(productA))
        assertNull(cartRepository.findCart(cartId)?.findItemByProductId(productA))
    }

    @Test
    fun testRemoveItemReportsUnknownCart() = runBlocking {
        assertEquals(
            CartNotFound(cartId),
            service.removeItem(cartId, productA).getError()
        )
    }

    @Test
    fun testRemoveItemReportsMissingItem() = runBlocking {
        saveCart()

        assertEquals(
            ItemNotInCart(cartId, productB),
            service.removeItem(cartId, productB).getError()
        )
    }

    @Test
    fun testChangesReportCartChangedWhenSaveConflicts() = runBlocking {
        saveCart()
        val conflicted = CartService(ConflictingCartRepository(cartRepository), productRepository)
        val expected = CartChanged(cartId)

        assertEquals(expected, conflicted.addItem(cartId, productB, 1).getError())
        assertEquals(expected, conflicted.changeItemQuantity(cartId, productA, 5).getError())
        assertEquals(expected, conflicted.removeItem(cartId, productA).getError())
    }

    @Test
    fun testEventsPublishesSavedEvents() = runBlocking {
        saveCart()

        val missingProduct = Uuid.random()

        assertEquals(2, service.addItem(cartId, productB, 2).unwrap().version)
        assertEquals(
            ItemNotInCart(cartId, missingProduct),
            service.removeItem(cartId, missingProduct).getError()
        )

        val events = service.events.take(3).toList().map { it as CartEvent }
        assertEquals(listOf(0, 1, 2), events.map { it.sequenceNumber })
        assertEquals(3, service.events.replayCache.size)
    }

    @Test
    fun testEventsKeepsOnlyRecentEventsForNewSubscribers() = runBlocking {
        val created = Cart.create(cartId, now())
        cartRepository.save(created).unwrap()
        (1..CartRepository.EVENT_REPLAY_SIZE).forEach { sequenceNumber ->
            cartRepository.save(CartItemAdded(cartId, sequenceNumber, now(), Uuid.random(), 1)).unwrap()
        }

        val replayed = service.events.replayCache.map { it as CartEvent }

        assertEquals(CartRepository.EVENT_REPLAY_SIZE, replayed.size)
        assertEquals(1, replayed.first().sequenceNumber)
        assertEquals(CartRepository.EVENT_REPLAY_SIZE, replayed.last().sequenceNumber)
    }
}
