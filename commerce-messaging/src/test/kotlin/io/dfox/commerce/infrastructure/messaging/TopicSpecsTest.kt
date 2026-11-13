package io.dfox.commerce.infrastructure.messaging

import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.catalog.attribute.AttributeCreated
import io.dfox.commerce.domain.catalog.attribute.AttributeId
import io.dfox.commerce.domain.catalog.attribute.AttributeNames
import io.dfox.commerce.domain.catalog.product.ProductAttributes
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
import io.dfox.commerce.domain.inventory.Reservation
import io.dfox.commerce.domain.inventory.ReservationLine
import io.dfox.commerce.domain.inventory.ReservationRequest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

class TopicSpecsTest {

    private val at = Instant.parse("2026-01-01T12:00:00Z")
    private val orderId = OrderId.random()
    private val returnId = ReturnId.random()
    private val productId = ProductId.random()
    private val twenty = Money.usd(2000).unwrap()
    private val lines = listOf(SalesLine(productId, quantity = 2, lineTotal = twenty))

    private fun <E : Any> assertKey(spec: TopicSpec<E>, event: E, key: String) = assertEquals(key, spec.key(event))

    @Test
    fun testKeysSalesEventsByTheirOrderOrCheckout() {
        val events: List<SalesIntegrationEvent> = listOf(
            SaleRecorded(orderId, lines, total = twenty),
            ReturnAccepted(orderId, returnId, RestockId.random(), lines),
            RefundRequested(orderId, returnId, captureId = "cap_1", amount = twenty),
            RefundIssued(orderId, returnId, lines, amount = twenty)
        )

        events.forEach { event -> assertKey(TopicSpecs.sales, event, key = orderId.toString()) }
        val checkoutId = CheckoutId.random()
        assertKey(TopicSpecs.sales, CheckoutPaid(checkoutId, ReservationId.random()), key = checkoutId.toString())
    }

    @Test
    fun testKeysInventoryAndPaymentsEventsByTheirOwnKey() {
        val restockId = RestockId.random()

        assertKey(TopicSpecs.inventory, StockRestocked(restockId), key = restockId.toString())
        assertKey(TopicSpecs.payments, RefundSucceeded("ref_1", "re_1", Money.usd(1050).unwrap()), key = "ref_1")
        assertKey(TopicSpecs.payments, RefundRejected("ref_1"), key = "ref_1")
    }

    @Test
    fun testKeysDomainEventsByTheirAggregate() {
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
            attributes = ProductAttributes.NONE,
            price = Money.usd(1000).unwrap()
        )
        val attributeId = AttributeId.random()
        val attribute = AttributeCreated(attributeId, createdAt = at, names = AttributeNames.parse(mapOf("en" to "Color")).unwrap())

        val reservationId = ReservationId.random()
        val requested = Reservation.request(
            ReservationRequest(reservationId, holder = "cart-1", lines = listOf(ReservationLine(productId, 1)), expiresAt = at),
            at
        )

        assertKey(TopicSpecs.checkouts, started, key = checkoutId.toString())
        assertKey(TopicSpecs.products, created, key = productId.toString())
        assertKey(TopicSpecs.attributes, attribute, key = attributeId.toString())
        assertKey(TopicSpecs.reservations, requested, key = reservationId.toString())
    }

    @Test
    fun testKeysEveryWebhookByTheOneAccountWithOrWithoutAReference() {
        val failed = PaymentFailed(
            sequenceNumber = 1,
            createdAt = at,
            reference = null,
            idempotencyKey = "authorize-1",
            authorizationId = null,
            error = PaymentDeclined(DeclineReason.INSUFFICIENT_FUNDS)
        )

        assertKey(TopicSpecs.paymentWebhooks, failed, key = TopicSpecs.PAYMENT_ACCOUNT)
        assertKey(TopicSpecs.paymentWebhooks, failed.copy(reference = "ref_1"), key = TopicSpecs.PAYMENT_ACCOUNT)
    }

    @Test
    fun testKeysAnOperationByTheServiceThatReportedIt() {
        val operation = OperationRecord(type = "CartRefused", level = "WARN", source = "cart", payload = "{}", stackTrace = null)

        assertKey(TopicSpecs.operations, operation, key = "cart")
    }
}
