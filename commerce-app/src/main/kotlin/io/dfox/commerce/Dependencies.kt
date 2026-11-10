package io.dfox.commerce

import io.dfox.commerce.domain.sales.cart.CartId
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.sales.cart.Cart
import io.dfox.commerce.domain.sales.cart.CartRepository
import io.dfox.commerce.infrastructure.sales.cart.InMemoryCartRepository
import io.dfox.commerce.infrastructure.inventory.InMemoryInventoryRepository
import io.dfox.commerce.infrastructure.catalog.product.InMemoryProductRepository
import io.dfox.commerce.domain.inventory.InventoryRepository
import io.dfox.commerce.domain.catalog.product.Product
import io.dfox.commerce.domain.sales.checkout.CheckoutRepository
import io.dfox.commerce.domain.sales.order.OrderRepository
import io.dfox.commerce.domain.payments.PaymentProcessor
import io.dfox.commerce.domain.catalog.product.ProductRepository
import io.dfox.commerce.service.now
import io.dfox.commerce.infrastructure.payments.FakePaymentProcessor
import io.dfox.commerce.infrastructure.sales.checkout.InMemoryCheckoutRepository
import io.dfox.commerce.infrastructure.sales.order.InMemoryOrderRepository
import io.dfox.commerce.infrastructure.PeriodicJob
import io.dfox.commerce.infrastructure.reporting.RevenueService
import io.dfox.commerce.infrastructure.reporting.InMemoryProductSalesReadModel
import io.dfox.commerce.service.backoffice.AdminService
import io.dfox.commerce.service.sales.cart.CartService
import io.dfox.commerce.service.sales.checkout.CheckoutService
import io.dfox.commerce.service.sales.order.ReturnService
import io.dfox.commerce.service.inventory.InventoryService
import io.dfox.commerce.service.payments.RefundService
import io.dfox.commerce.domain.payments.RefundRepository
import io.dfox.commerce.infrastructure.messaging.EventCodecs
import io.dfox.commerce.infrastructure.messaging.EventCodec
import io.dfox.commerce.infrastructure.messaging.EventLog
import io.dfox.commerce.infrastructure.messaging.Messaging
import io.dfox.commerce.infrastructure.messaging.Outboxes
import io.dfox.commerce.infrastructure.messaging.Subscription
import io.dfox.commerce.infrastructure.messaging.TopicDomainEventFeed
import io.dfox.commerce.infrastructure.messaging.TopicServiceLog
import io.dfox.commerce.infrastructure.messaging.Topics
import io.dfox.commerce.domain.IntegrationEvent
import io.dfox.commerce.service.ServiceError
import io.dfox.commerce.service.ServiceLog
import com.github.michaelbull.result.Result
import io.dfox.commerce.infrastructure.payments.InMemoryRefundRepository
import java.math.BigDecimal
import kotlinx.coroutines.runBlocking
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Every component, wired by hand. Every change goes to an outbox with the change, and a relay
 * sends it from there to its topic. Subscriptions carry what's in one context's topic to the
 * contexts that react to it, services report to the operations topic, and the logger and the
 * event log in the UI read the topics. See [Topics].
 */
open class Dependencies(
    val topics: Topics = Topics(),
    val outboxes: Outboxes = Outboxes(),
    val cartRepository: CartRepository = InMemoryCartRepository(outboxes.carts),
    val productRepository: ProductRepository = InMemoryProductRepository(outboxes.products),
    val inventoryRepository: InventoryRepository = InMemoryInventoryRepository(outboxes.inventory, outboxes.stock),
    val checkoutRepository: CheckoutRepository = InMemoryCheckoutRepository(outboxes.sales, outboxes.checkouts),
    val orderRepository: OrderRepository = InMemoryOrderRepository(outboxes.sales, outboxes.orders),
    val refundRepository: RefundRepository = InMemoryRefundRepository(outboxes.payments),
    val paymentProcessor: PaymentProcessor = FakePaymentProcessor(outboxes.paymentWebhooks),
    jobInterval: Duration = 5.seconds
) {
    val cartService = CartService(
        cartRepository,
        productRepository,
        inventoryRepository,
        checkoutRepository,
        serviceLog = serviceLog("cart")
    )

    val checkoutService = CheckoutService(
        cartRepository,
        productRepository,
        inventoryRepository,
        checkoutRepository,
        orderRepository,
        paymentProcessor,
        serviceLog = serviceLog("checkout")
    )

    val returnService = ReturnService(orderRepository, serviceLog("return"))

    val inventoryService = InventoryService(inventoryRepository, serviceLog("inventory"))

    val refundService = RefundService(paymentProcessor, refundRepository, serviceLog("refund"))

    val productSales = InMemoryProductSalesReadModel(topics.sales, serviceLog("product-sales"))

    val revenueService = RevenueService(topics.sales, serviceLog("revenue"))

    /** Who reacts to what. Each subscription is its own consumer group, so each keeps its own place. */
    val messaging = Messaging(
        relays = outboxes.relaysTo(topics),
        subscriptions = listOf(
            subscription("inventory-from-sales", topics.sales, EventCodecs.sales) { event -> inventoryService.handle(event) },
            subscription("payments-from-sales", topics.sales, EventCodecs.sales) { event -> refundService.handle(event) },
            subscription("sales-from-inventory", topics.inventory, EventCodecs.inventory) { event ->
                returnService.handle(event)
            },
            subscription("sales-from-payments", topics.payments, EventCodecs.payments) { event ->
                returnService.handle(event)
            },
            productSales.subscription,
            revenueService.subscription
        )
    )

    val adminService = AdminService(
        productRepository,
        inventoryRepository,
        orderRepository,
        productSales,
        messaging,
        serviceLog = serviceLog("admin")
    )

    /** The domain's events as they happen, for the event log in the UI */
    val eventFeed = TopicDomainEventFeed(
        carts = topics.carts,
        checkouts = topics.checkouts,
        orders = topics.orders,
        products = topics.products,
        stock = topics.stock,
        payments = topics.paymentWebhooks,
        serviceLog = serviceLog("events")
    )

    val eventLogger = EventLogger(topics.all)

    val cartSnapshotUpdates = PeriodicJob(jobInterval) {
        val _ = cartService.updateSnapshots()
    }

    val reservationExpiry = PeriodicJob(jobInterval) {
        val _ = checkoutService.expireReservations()
    }

    /** Where [source], such as a service, reports to, keyed by its name */
    private fun serviceLog(source: String): ServiceLog = TopicServiceLog(source, topics.operations)

    private fun <E : IntegrationEvent> subscription(
        name: String,
        log: EventLog,
        codec: EventCodec<E>,
        handle: suspend (E) -> Result<Unit, ServiceError>
    ) = Subscription(
        name,
        log,
        codec,
        serviceLog = serviceLog(name),
        handle = handle
    )

    init {
        val cartId = CartId.of("9044d7c4-7bea-4370-b9a5-cb6461b67ca2").unwrap()

        runBlocking {
            Fixtures.products.forEach { product ->
                val created = Product.create(
                    id = product.id,
                    sku = product.sku,
                    texts = product.texts,
                    price = BigDecimal.valueOf(product.priceMinorUnits, 2),
                    createdAt = now()
                ).unwrap()
                productRepository.save(created).unwrap()
                Fixtures.stockBySku[product.sku]?.let { quantity ->
                    inventoryRepository.receive(product.id, quantity, now()).unwrap()
                }
            }

            cartRepository.save(Cart.create(cartId, now())).unwrap()
        }
    }
}
