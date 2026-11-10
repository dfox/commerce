package io.dfox.commerce.infrastructure.messaging

import com.github.michaelbull.result.getError
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.catalog.product.ProductCreated
import io.dfox.commerce.domain.catalog.product.sku
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.catalog.published.ProductTranslations
import io.dfox.commerce.domain.inventory.published.ReservationId
import io.dfox.commerce.domain.inventory.published.RestockId
import io.dfox.commerce.domain.inventory.published.StockRestocked
import io.dfox.commerce.domain.payments.PaymentDeclined
import io.dfox.commerce.domain.payments.DeclineReason
import io.dfox.commerce.domain.payments.PaymentFailed
import io.dfox.commerce.domain.payments.published.RefundRejected
import io.dfox.commerce.domain.payments.published.RefundSucceeded
import io.dfox.commerce.domain.sales.checkout.CheckoutLine
import io.dfox.commerce.domain.sales.checkout.CheckoutStarted
import io.dfox.commerce.domain.sales.published.CheckoutId
import io.dfox.commerce.domain.sales.published.CheckoutPaid
import io.dfox.commerce.domain.sales.published.OrderId
import io.dfox.commerce.domain.sales.published.RefundIssued
import io.dfox.commerce.domain.sales.published.RefundRequested
import io.dfox.commerce.domain.sales.published.ReturnAccepted
import io.dfox.commerce.domain.sales.published.ReturnId
import io.dfox.commerce.domain.sales.published.SaleRecorded
import io.dfox.commerce.domain.sales.published.SalesIntegrationEvent
import io.dfox.commerce.domain.sales.published.SalesLine
import io.dfox.commerce.domain.sales.cart.CartId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

class EventCodecTest {

    private val at = Instant.parse("2026-01-01T12:00:00Z")
    private val orderId = OrderId.random()
    private val returnId = ReturnId.random()
    private val productId = ProductId.random()
    private val twenty = Money.usd(2000).unwrap()
    private val lines = listOf(SalesLine(productId, quantity = 2, lineTotal = twenty))

    /** Writes [event] and reads it back, checking the key it's kept in order by */
    private fun <E : Any> roundTrip(codec: EventCodec<E>, event: E, key: String) {
        assertEquals(key, codec.keyOf(event))
        assertEquals(event, codec.decode(codec.encode(event)).unwrap())
    }

    @Test
    fun testReadsBackEverySalesEventAsItWasWritten() {
        val events: List<SalesIntegrationEvent> = listOf(
            SaleRecorded(orderId, lines, total = twenty),
            ReturnAccepted(orderId, returnId, RestockId.random(), lines),
            RefundRequested(orderId, returnId, captureId = "cap_1", amount = twenty),
            RefundIssued(orderId, returnId, lines, amount = twenty)
        )

        events.forEach { event -> roundTrip(EventCodecs.sales, event, key = orderId.toString()) }
        val checkoutId = CheckoutId.random()
        roundTrip(EventCodecs.sales, CheckoutPaid(checkoutId, ReservationId.random()), key = checkoutId.toString())
    }

    @Test
    fun testReadsBackInventoryAndPaymentsEvents() {
        val restockId = RestockId.random()

        roundTrip(EventCodecs.inventory, StockRestocked(restockId), key = restockId.toString())
        roundTrip(EventCodecs.payments, RefundSucceeded("ref_1", "re_1", Money.usd(1050).unwrap()), key = "ref_1")
        roundTrip(EventCodecs.payments, RefundRejected("ref_1"), key = "ref_1")
    }

    @Test
    fun testReadsBackDomainEventsWithPrivateConstructorsAndExactMoney() {
        val checkoutId = CheckoutId.random()
        val started = CheckoutStarted(
            checkoutId,
            createdAt = at,
            cartId = CartId.random(),
            cartVersion = 2,
            reservationId = ReservationId.random(),
            lines = listOf(CheckoutLine(productId, 2, Money.usd(1000).unwrap())),
            expiresAt = at
        )
        val created = ProductCreated(
            productId,
            createdAt = at,
            sku = sku("SKU-1"),
            translations = ProductTranslations.default("Lamp", "A lamp").unwrap(),
            price = Money.usd(1000).unwrap()
        )

        roundTrip(EventCodecs.checkouts, started, key = checkoutId.toString())
        roundTrip(EventCodecs.products, created, key = productId.toString())
    }

    @Test
    fun testReadsBackANestedErrorAndKeysAWebhookWithNoReferenceTogether() {
        val failed = PaymentFailed(
            sequenceNumber = 1,
            createdAt = at,
            reference = null,
            authorizationId = null,
            error = PaymentDeclined(DeclineReason.INSUFFICIENT_FUNDS)
        )

        roundTrip(EventCodecs.paymentWebhooks, failed, key = "unreferenced")
    }

    @Test
    fun testRefusesATypeThatIsntInTheFamily() {
        val json = EventCodecs.inventory.encode(StockRestocked(RestockId.random()))

        assertEquals(EventDecodeFailed("Unknown event StockRestocked"), EventCodecs.sales.decode(json).getError())
    }

    @Test
    fun testRefusesSomethingThatIsntJson() {
        assertEquals(true, EventCodecs.sales.decode("not json").getError()?.reason?.startsWith("Can't be read"))
    }
}
