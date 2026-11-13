package io.dfox.commerce.infrastructure

import com.github.michaelbull.result.unwrap
import io.dfox.commerce.Dependencies
import io.dfox.commerce.seeded
import io.dfox.commerce.seededProductId
import io.dfox.commerce.domain.Page
import io.dfox.commerce.domain.payments.PaymentMethod
import io.dfox.commerce.domain.sales.cart.Cart
import io.dfox.commerce.domain.sales.cart.CartId
import io.dfox.commerce.domain.sales.order.ReturnStatus
import io.dfox.commerce.infrastructure.payments.FakePaymentProcessor
import io.dfox.commerce.infrastructure.store.InMemoryStore
import io.dfox.commerce.infrastructure.store.Store
import io.dfox.commerce.infrastructure.store.StoreChanges
import io.dfox.commerce.infrastructure.store.StoreCodec
import io.dfox.commerce.service.now
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.uuid.Uuid
import kotlin.test.assertEquals
import kotlin.test.assertIs

class StoreCodecsTest {

    /**
     * Simulates a store that keeps bytes, as Redis does: every value is written with its codec and
     * read back before it's kept, so a value without a codec, or one its codec can't read back,
     * fails the write
     */
    private class EncodingStore(private val delegate: Store = InMemoryStore()) : Store by delegate {
        private val codecs = StoreCodecs.all.associateBy { it.spec.name }

        override suspend fun write(changes: StoreChanges) {
            val encoded = StoreChanges()
            changes.changes.forEach { change ->
                when (change) {
                    is StoreChanges.Change.Put<*> -> roundTrip(change, encoded)
                    is StoreChanges.Change.Delete -> encoded.delete(change.spec, change.key)
                    is StoreChanges.Change.Index -> encoded.index(change.index, change.member)
                    is StoreChanges.Change.Unindex -> encoded.unindex(change.index, change.member)
                    is StoreChanges.Change.Position -> encoded.position(change.log, change.stream, change.position)
                    is StoreChanges.Change.Fence -> encoded.fence(change.log, change.stream, change.epoch)
                }
            }
            delegate.write(encoded)
        }

        @Suppress("UNCHECKED_CAST")
        private fun <V : Any> roundTrip(change: StoreChanges.Change.Put<V>, encoded: StoreChanges) {
            val codec = codecs[change.spec.name] as StoreCodec<V>?
                ?: throw IllegalStateException("No codec for ${change.spec.name}")
            encoded.put(change.spec, change.key, codec.decode(codec.encode(change.value)))
        }
    }

    @Test
    fun testEveryValueAPurchaseAReturnAndARefundStoreIsReadBackThroughItsCodec() = runBlocking {
        val dependencies = Dependencies(store = EncodingStore()).seeded()
        val cartId = CartId.random()
        val lamp = dependencies.seededProductId("KIT-1001")
        dependencies.cartRepository.save(Cart.create(cartId, now())).unwrap()
        val _ = dependencies.cartService.addItem(cartId, lamp, 2).unwrap()
        val _ = dependencies.cartService.updateSnapshots()
        val checkout = dependencies.checkoutService.start(cartId).unwrap().checkout
        val _ = dependencies.checkoutService.complete(checkout.id, PaymentMethod(FakePaymentProcessor.SUCCEEDS)).unwrap()
        dependencies.messaging.runUntilSettled()
        val order = dependencies.orderRepository.findPage(after = null, Page.SIZE).items.single()

        val _ = dependencies.returnService.startReturn(order.id, Uuid.random(), mapOf(lamp to 1)).unwrap()
        dependencies.messaging.runUntilSettled()

        val returned = dependencies.orderRepository.findById(order.id)?.returns?.single()
        assertIs<ReturnStatus.Refunded>(returned?.status)
        assertEquals(1, dependencies.adminService.findSales().products.single().unitsSold)
    }

    @Test
    fun testADeadLetterAndItsSubscriptionsCountAreReadBackThroughTheirCodecs() = runBlocking {
        val dependencies = Dependencies(store = EncodingStore()).seeded()
        val deadLetter = dependencies.deadLetterService.record(
            subscription = "inventory-from-sales",
            source = "sales",
            position = "0@0",
            key = "order-1",
            eventType = null,
            reason = "Can't be read",
            attempts = 10
        ).unwrap()

        val dismissed = dependencies.deadLetterService.dismiss(deadLetter.id, "Written by a newer version").unwrap()

        assertEquals(dismissed, dependencies.deadLetterRepository.findDeadLetter(deadLetter.id))
        assertEquals(emptyMap(), dependencies.deadLetterRepository.countWaiting())
    }
}
