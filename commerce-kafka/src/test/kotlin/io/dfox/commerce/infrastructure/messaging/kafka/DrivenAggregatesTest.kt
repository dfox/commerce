package io.dfox.commerce.infrastructure.messaging.kafka

import com.github.michaelbull.result.getError
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.inventory.InsufficientStock
import io.dfox.commerce.domain.inventory.StockChange
import io.dfox.commerce.domain.inventory.StockShortage
import io.dfox.commerce.domain.inventory.published.ReservationId
import io.dfox.commerce.domain.payments.PaymentMethod
import io.dfox.commerce.domain.sales.cart.CartId
import io.dfox.commerce.domain.sales.checkout.Checkout
import io.dfox.commerce.domain.sales.checkout.CheckoutLine
import io.dfox.commerce.domain.sales.checkout.CheckoutVersionConflict
import io.dfox.commerce.domain.sales.published.CheckoutPaid
import io.dfox.commerce.domain.sales.shopper.ShopperId
import io.dfox.commerce.infrastructure.messaging.CorrelationId
import io.dfox.commerce.infrastructure.messaging.TopicSpecs
import io.dfox.commerce.infrastructure.messaging.Via
import io.dfox.commerce.infrastructure.messaging.kafka.inventory.StreamsInventoryRepository
import io.dfox.commerce.infrastructure.messaging.kafka.payments.StreamsPaymentProcessor
import io.dfox.commerce.infrastructure.messaging.kafka.sales.checkout.StreamsCheckoutRepository
import io.dfox.commerce.infrastructure.payments.fake.FakeProcessorRules
import io.dfox.commerce.service.Actor
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

/** Aggregates saved through the topology run in-process, as other modules' tests save them, with what they write on the test's topics */
class DrivenAggregatesTest {

    private val at = Instant.parse("2026-01-01T12:00:00Z")
    private val logs = TestLogs()
    private val aggregates = logs.aggregates { at }
    private val productId = ProductId.random()

    @AfterTest
    fun close() = logs.close()

    @Test
    fun `a save is checked as on the broker and what it publishes reaches the test's topics`() = runBlocking {
        val checkouts = StreamsCheckoutRepository(aggregates)
        val cartId = CartId.random()
        val started = Checkout.create(
            checkouts.newId(cartId),
            cartId,
            cartVersion = 1,
            reservationId = ReservationId.random(),
            lines = listOf(CheckoutLine(productId, quantity = 1, unitPrice = Money.usd(1000).unwrap())),
            expiresAt = at + 10.minutes,
            at = at
        )
        checkouts.save(started).unwrap()
        val begin = Checkout.applyStarted(started).beginCompletion(at).unwrap()
        checkouts.save(begin).unwrap()

        assertEquals(CheckoutVersionConflict(started.checkoutId, 1, 1), checkouts.save(begin).getError())
        checkouts.save(checkNotNull(Checkout.applyStarted(started).applyEvent(begin).completing).complete(at)).unwrap()

        assertEquals(null, checkouts.findOpen(cartId))
        assertEquals(3, logs.log(TopicSpecs.checkouts).readAll().toList().size)
        assertEquals(listOf(CheckoutPaid(started.checkoutId, started.reservationId)), logs.log(TopicSpecs.sales).readAll().toList().map { it.event.unwrap() })
    }

    @Test
    fun `stock is changed by commands and the payment processor answers calls`() = runBlocking {
        val inventory = StreamsInventoryRepository(aggregates)
        inventory.change(productId, StockChange.Receive(quantity = 1, at)).unwrap()
        inventory.change(productId, StockChange.Hold(ReservationId.random(), 1, at + 10.minutes, at)).unwrap()

        assertEquals(
            InsufficientStock(listOf(StockShortage(productId, requested = 1, available = 0))),
            inventory.change(productId, StockChange.Hold(ReservationId.random(), 1, at + 10.minutes, at)).getError()
        )

        val processor = StreamsPaymentProcessor(aggregates)
        val authorization = processor.authorize(Money.usd(1000).unwrap(), PaymentMethod(FakeProcessorRules.SUCCEEDS), "checkout-1", "authorize").unwrap()
        val capture = processor.capture(authorization.id, "capture").unwrap()

        assertEquals(capture, processor.findCapture("checkout-1").unwrap())
        assertEquals(2, logs.log(TopicSpecs.stock).readAll().toList().size)
        assertEquals(2, logs.log(TopicSpecs.paymentWebhooks).readAll().toList().size)
    }

    @Test
    fun `what a save and a payment call write carries the correlation ID actor and via they were made with`() = runBlocking {
        val correlationId = CorrelationId.random()
        val actor = Actor.Shopper(ShopperId.random())
        val checkouts = StreamsCheckoutRepository(aggregates)
        val cartId = CartId.random()
        val started = Checkout.create(
            checkouts.newId(cartId),
            cartId,
            cartVersion = 1,
            reservationId = ReservationId.random(),
            lines = listOf(CheckoutLine(productId, quantity = 1, unitPrice = Money.usd(1000).unwrap())),
            expiresAt = at + 10.minutes,
            at = at
        )
        val begin = Checkout.applyStarted(started).beginCompletion(at).unwrap()
        val complete = checkNotNull(Checkout.applyStarted(started).applyEvent(begin).completing).complete(at)

        withContext(correlationId + actor + Via("inventory-from-sales")) {
            checkouts.save(started).unwrap()
            checkouts.save(begin).unwrap()
            checkouts.save(complete).unwrap()
            val _ = StreamsPaymentProcessor(aggregates).authorize(Money.usd(1000).unwrap(), PaymentMethod(FakeProcessorRules.SUCCEEDS), "checkout-1", "authorize").unwrap()
        }

        val written = listOf(TopicSpecs.checkouts, TopicSpecs.sales, TopicSpecs.paymentWebhooks).flatMap { spec -> logs.log(spec).readAll().toList() }
        assertEquals(5, written.size)
        written.forEach { record -> assertEquals(Triple(correlationId, actor, Via("inventory-from-sales")), Triple(record.correlationId, record.actor, record.via)) }
    }
}
