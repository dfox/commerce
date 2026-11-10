package io.dfox.commerce

import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.Page
import io.dfox.commerce.domain.payments.PaymentMethod
import io.dfox.commerce.domain.sales.cart.CartId
import io.dfox.commerce.infrastructure.messaging.Topics
import io.dfox.commerce.infrastructure.payments.FakePaymentProcessor
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/**
 * The topics are where everything is saved, so a second set of components over the same topics
 * stands in for the application starting again, as it would on a broker that kept its data
 */
class RestartTest {

    private val topics = Topics()
    private val cartId = CartId.of("9044d7c4-7bea-4370-b9a5-cb6461b67ca2").unwrap()
    private val lamp = Fixtures.products.first { it.sku == "KIT-1001" }

    @Test
    fun testStartingAgainFindsWhatWasSavedAndSeedsNothingTwice() = runBlocking {
        val first = Dependencies(topics)
        val _ = first.cartService.addItem(cartId, lamp.id, 2).unwrap()
        val checkout = first.checkoutService.start(cartId).unwrap().checkout
        val _ = first.checkoutService.complete(checkout.id, PaymentMethod(FakePaymentProcessor.SUCCEEDS)).unwrap()
        first.messaging.runUntilSettled()

        val again = Dependencies(topics)

        val products = again.adminService.findProducts().items
        assertEquals(Fixtures.products.size, products.size)
        // Seeded once, less the two sold
        assertEquals(Fixtures.stockBySku.getValue("KIT-1001") - 2, products.single { it.product.id == lamp.id }.stock.onHand)
        assertEquals(checkout.id.value, again.orderRepository.findPage(after = null, Page.SIZE).items.single().id.value)
        assertEquals(null, assertNotNull(again.cartRepository.findCart(cartId)).checkoutId)
        // The sales are only held in memory, so they're built again
        assertEquals(1, again.adminService.findSales().orders)
        // And it carries on where the first left off
        val _ = again.cartService.addItem(cartId, lamp.id, 1).unwrap()
        assertEquals(1, again.cartRepository.findCart(cartId)?.findItemByProductId(lamp.id)?.quantity)
    }
}
