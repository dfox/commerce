package io.dfox.commerce.service.sales.order

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Result
import com.github.michaelbull.result.getError
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.catalog.published.ProductTranslations
import io.dfox.commerce.domain.catalog.product.sku
import io.dfox.commerce.domain.inventory.published.InventoryIntegrationEvent
import io.dfox.commerce.domain.payments.PaymentError
import io.dfox.commerce.domain.payments.PaymentMethod
import io.dfox.commerce.domain.payments.PaymentProcessor
import io.dfox.commerce.domain.payments.PaymentRefunded
import io.dfox.commerce.domain.payments.PaymentUnavailable
import io.dfox.commerce.domain.payments.Refund
import io.dfox.commerce.domain.payments.published.PaymentsIntegrationEvent
import io.dfox.commerce.domain.sales.cart.CartId
import io.dfox.commerce.domain.sales.order.Order
import io.dfox.commerce.domain.sales.order.OrderLine
import io.dfox.commerce.domain.sales.order.OrderNotFound
import io.dfox.commerce.domain.sales.order.ReturnExceedsPurchase
import io.dfox.commerce.domain.sales.order.ReturnStatus
import io.dfox.commerce.domain.sales.published.OrderId
import io.dfox.commerce.domain.sales.published.SalesIntegrationEvent
import io.dfox.commerce.infrastructure.messaging.EventCodecs
import io.dfox.commerce.infrastructure.messaging.InMemoryEventLog
import io.dfox.commerce.infrastructure.messaging.InMemoryOutbox
import io.dfox.commerce.infrastructure.messaging.Messaging
import io.dfox.commerce.infrastructure.messaging.OutboxRelay
import io.dfox.commerce.infrastructure.messaging.Subscription
import io.dfox.commerce.infrastructure.inventory.InMemoryInventoryRepository
import io.dfox.commerce.infrastructure.payments.FakePaymentProcessor
import io.dfox.commerce.infrastructure.payments.InMemoryRefundRepository
import io.dfox.commerce.infrastructure.payments.paid
import io.dfox.commerce.infrastructure.payments.refundFailingCard
import io.dfox.commerce.infrastructure.payments.sent
import io.dfox.commerce.infrastructure.payments.succeedingCard
import io.dfox.commerce.infrastructure.payments.webhooks
import io.dfox.commerce.service.RecordingServiceLog
import io.dfox.commerce.infrastructure.sales.order.InMemoryOrderRepository
import io.dfox.commerce.service.inventory.InventoryService
import io.dfox.commerce.service.payments.RefundService
import io.dfox.commerce.service.payments.RefundServiceError
import io.dfox.commerce.service.sales.order.ReturnServiceError.OrderRefused
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.time.Duration
import kotlin.time.Instant

/**
 * Returns are choreographed, so these tests wire the three contexts together as Dependencies does,
 * and decide when the relays and subscriptions run, with runUntilSettled
 */
class ReturnServiceTest {

    private val at = Instant.parse("2026-01-01T12:00:00Z")
    private val lamp = ProductId.random()
    private val webhooks = webhooks()
    private val processor = FakePaymentProcessor(webhooks) { at }
    private val serviceLog = RecordingServiceLog()
    private val unreachable = UnreachablePaymentProcessor(processor, down = false)

    private val salesOutbox = InMemoryOutbox<SalesIntegrationEvent>("sales")
    private val inventoryOutbox = InMemoryOutbox<InventoryIntegrationEvent>("inventory")
    private val paymentsOutbox = InMemoryOutbox<PaymentsIntegrationEvent>("payments")
    // A failed event can be tried again straight away, so runUntilSettled doesn't have to wait
    private val salesLog = InMemoryEventLog("sales", retryDelay = Duration.ZERO)
    private val inventoryLog = InMemoryEventLog("inventory", retryDelay = Duration.ZERO)
    private val paymentsLog = InMemoryEventLog("payments", retryDelay = Duration.ZERO)
    private val relays = listOf(
        OutboxRelay(salesOutbox, salesLog, EventCodecs.sales),
        OutboxRelay(inventoryOutbox, inventoryLog, EventCodecs.inventory),
        OutboxRelay(paymentsOutbox, paymentsLog, EventCodecs.payments)
    )
    private val orderRepository = InMemoryOrderRepository(salesOutbox)
    private val inventoryRepository = InMemoryInventoryRepository(inventoryOutbox)

    private val service = ReturnService(orderRepository, serviceLog) { at }
    private val inventoryService = InventoryService(inventoryRepository, serviceLog) { at }
    private val refundService = RefundService(unreachable, InMemoryRefundRepository(paymentsOutbox), serviceLog)

    /**
     * Every subscription that takes part in a return. A new [generation] makes new consumer groups,
     * which start from the beginning of each log.
     */
    private fun messaging(generation: String = "") =
        Messaging(
            relays,
            subscriptions = listOf(
                Subscription("inventory-from-sales$generation", salesLog, EventCodecs.sales, serviceLog) { inventoryService.handle(it) },
                Subscription("payments-from-sales$generation", salesLog, EventCodecs.sales, serviceLog) { refundService.handle(it) },
                Subscription("sales-from-inventory$generation", inventoryLog, EventCodecs.inventory, serviceLog) { service.handle(it) },
                Subscription("sales-from-payments$generation", paymentsLog, EventCodecs.payments, serviceLog) { service.handle(it) }
            )
        )

    private val running = messaging()

    /** Can't be reached while [down], as if the processor were having an outage */
    private class UnreachablePaymentProcessor(
        private val delegate: PaymentProcessor,
        var down: Boolean
    ) : PaymentProcessor by delegate {

        override suspend fun refund(
            captureId: String,
            amount: Money,
            reference: String,
            idempotencyKey: String
        ): Result<Refund, PaymentError> =
            if (down) Err(PaymentUnavailable) else delegate.refund(captureId, amount, reference, idempotencyKey)
    }

    // An order for 3 lamps at $10.00, paid with [method]
    private suspend fun placeOrder(method: PaymentMethod = succeedingCard): OrderId {
        val capture = processor.paid(Money.usd(3000).unwrap(), method)
        val id = OrderId.random()
        orderRepository.save(
            Order.place(
                id,
                cartId = CartId.random(),
                lines = listOf(
                    OrderLine(
                        productId = lamp,
                        sku = sku("LAMP"),
                        translations = ProductTranslations.default("Lamp", "A lamp").unwrap(),
                        quantity = 3,
                        unitPrice = Money.usd(1000).unwrap()
                    )
                ),
                captureId = capture.id,
                placedAt = at
            )
        ).unwrap()
        return id
    }

    private suspend fun statusOf(orderId: OrderId): ReturnStatus? =
        orderRepository.findById(orderId)?.returns?.single()?.status

    private fun refunds() = webhooks.sent().filterIsInstance<PaymentRefunded>()

    @Test
    fun testStartingAReturnOnlyRecordsItAndTheOtherContextsFinishIt() = runBlocking {
        val orderId = placeOrder()

        val order = service.startReturn(orderId, mapOf(lamp to 2)).unwrap()

        assertEquals(ReturnStatus.Started, order.returns.single().status)
        assertEquals(null, inventoryRepository.findItem(lamp))

        running.runUntilSettled()

        assertEquals(ReturnStatus.Refunded(refunds().single().refundId), statusOf(orderId))
        assertEquals(Money.usd(2000).unwrap(), refunds().single().amount)
        assertEquals(2, inventoryRepository.findItem(lamp)?.onHand)
    }

    @Test
    fun testAReturnWaitsForAnUnavailableProcessorAndFinishesWhenItIsBack() = runBlocking {
        val orderId = placeOrder()
        unreachable.down = true
        val _ = service.startReturn(orderId, mapOf(lamp to 1)).unwrap()

        running.runUntilSettled()

        assertEquals(ReturnStatus.Restocked, statusOf(orderId))
        val payments = running.findStatus().subscriptions.single { it.name == "payments-from-sales" }
        assertEquals(1, payments.backlog)
        assertEquals(RefundServiceError.PaymentRefused(PaymentUnavailable).toString(), payments.lastError)

        unreachable.down = false
        running.runUntilSettled()

        assertEquals(ReturnStatus.Refunded(refunds().single().refundId), statusOf(orderId))
        assertEquals(1, inventoryRepository.findItem(lamp)?.onHand)
    }

    @Test
    fun testEveryEventDeliveredAgainChangesNothing() = runBlocking {
        val orderId = placeOrder()
        val _ = service.startReturn(orderId, mapOf(lamp to 2)).unwrap()
        running.runUntilSettled()

        // As if every group's place were lost, so every event is handled again
        messaging(generation = "-again").runUntilSettled()

        assertEquals(1, refunds().size)
        assertEquals(2, inventoryRepository.findItem(lamp)?.onHand)
        assertEquals(ReturnStatus.Refunded(refunds().single().refundId), statusOf(orderId))
    }

    @Test
    fun testARefusedRefundEndsTheReturnForAPersonToSortOut() = runBlocking {
        val orderId = placeOrder(refundFailingCard)
        val _ = service.startReturn(orderId, mapOf(lamp to 1)).unwrap()

        running.runUntilSettled()

        assertEquals(ReturnStatus.RefundFailed, statusOf(orderId))
        assertEquals(1, inventoryRepository.findItem(lamp)?.onHand)
    }

    @Test
    fun testTheOrderRefusesMoreThanCanComeBack() = runBlocking {
        val orderId = placeOrder()
        val _ = service.startReturn(orderId, mapOf(lamp to 2)).unwrap()

        val error = OrderRefused(ReturnExceedsPurchase(lamp, returnable = 1, requested = 2))
        assertEquals(error, service.startReturn(orderId, mapOf(lamp to 2)).getError())
        assertEquals(error, serviceLog.errors.last())
        assertEquals(1, assertNotNull(orderRepository.findById(orderId)).returns.size)
    }

    @Test
    fun testAnUnknownOrderIsReported() = runBlocking {
        val orderId = OrderId.random()

        assertEquals(OrderRefused(OrderNotFound(orderId)), service.startReturn(orderId, mapOf(lamp to 1)).getError())
    }
}
