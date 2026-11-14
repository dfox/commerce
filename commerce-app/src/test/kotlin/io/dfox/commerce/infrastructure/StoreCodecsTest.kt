package io.dfox.commerce.infrastructure

import com.github.michaelbull.result.unwrap
import io.dfox.commerce.dependencies
import io.dfox.commerce.seeded
import io.dfox.commerce.seededProductId
import io.dfox.commerce.domain.Page
import io.dfox.commerce.domain.payments.PaymentMethod
import io.dfox.commerce.domain.sales.cart.Cart
import io.dfox.commerce.domain.sales.cart.CartId
import io.dfox.commerce.domain.sales.order.ReturnStatus
import io.dfox.commerce.infrastructure.payments.FakePaymentProcessor
import io.dfox.commerce.service.now
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.uuid.Uuid
import kotlin.test.assertEquals
import kotlin.test.assertIs

/**
 * Every value a purchase, a return and a refund keep, written to Redis with its codec and read back
 * through it, so a value without a codec, or one its codec can't read back, fails
 */
class StoreCodecsTest {

    private val servers = TestServers()

    @AfterTest
    fun closeServers() = servers.close()

    @Test
    fun testEveryValueAPurchaseAReturnAndARefundStoreIsReadBackThroughItsCodec() = runBlocking {
        val dependencies = servers.dependencies().seeded()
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
        assertEquals(1, dependencies.adminService.findSales().items.single().unitsSold)
    }

    @Test
    fun testADeadLetterAndItsSubscriptionsCountAreReadBackThroughTheirCodecs() = runBlocking {
        val dependencies = servers.dependencies().seeded()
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
