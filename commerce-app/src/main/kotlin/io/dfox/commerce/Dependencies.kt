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
import io.dfox.commerce.domain.sales.published.SalesIntegrationEvent
import io.dfox.commerce.domain.inventory.published.InventoryIntegrationEvent
import io.dfox.commerce.domain.payments.published.PaymentsIntegrationEvent
import io.dfox.commerce.infrastructure.InMemoryOutbox
import io.dfox.commerce.infrastructure.Subscription
import io.dfox.commerce.infrastructure.Subscriptions
import io.dfox.commerce.infrastructure.payments.InMemoryRefundRepository
import java.math.BigDecimal
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.runBlocking
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Every component, wired by hand. Each context has one outbox, which its repositories write to,
 * and the subscriptions carry what one context publishes to the contexts that react to it.
 */
open class Dependencies(
    val cartRepository: CartRepository = InMemoryCartRepository(),
    val productRepository: ProductRepository = InMemoryProductRepository(),
    val salesOutbox: InMemoryOutbox<SalesIntegrationEvent> = InMemoryOutbox("sales"),
    val inventoryOutbox: InMemoryOutbox<InventoryIntegrationEvent> = InMemoryOutbox("inventory"),
    val paymentsOutbox: InMemoryOutbox<PaymentsIntegrationEvent> = InMemoryOutbox("payments"),
    val inventoryRepository: InventoryRepository = InMemoryInventoryRepository(inventoryOutbox),
    val checkoutRepository: CheckoutRepository = InMemoryCheckoutRepository(salesOutbox),
    val orderRepository: OrderRepository = InMemoryOrderRepository(salesOutbox),
    val refundRepository: RefundRepository = InMemoryRefundRepository(paymentsOutbox),
    val paymentProcessor: PaymentProcessor = FakePaymentProcessor(),
    jobInterval: Duration = 5.seconds
) {
    val cartService = CartService(
        cartRepository,
        productRepository,
        inventoryRepository,
        checkoutRepository
    )

    val checkoutService = CheckoutService(
        cartRepository,
        productRepository,
        inventoryRepository,
        checkoutRepository,
        orderRepository,
        paymentProcessor
    )

    val returnService = ReturnService(orderRepository)

    val inventoryService = InventoryService(inventoryRepository)

    val refundService = RefundService(paymentProcessor, refundRepository)

    val productSales = InMemoryProductSalesReadModel(salesOutbox)

    val revenueService = RevenueService(salesOutbox)

    /** Who reacts to what. Each runs on its own, from its own checkpoint. */
    val subscriptions = Subscriptions(
        listOf(
            Subscription("inventory-from-sales", salesOutbox) { event -> inventoryService.handle(event) },
            Subscription("payments-from-sales", salesOutbox) { event -> refundService.handle(event) },
            Subscription("sales-from-inventory", inventoryOutbox) { event -> returnService.handle(event) },
            Subscription("sales-from-payments", paymentsOutbox) { event -> returnService.handle(event) },
            productSales.subscription,
            revenueService.subscription
        )
    )

    val adminService = AdminService(
        productRepository,
        inventoryRepository,
        orderRepository,
        productSales,
        subscriptions
    )

    val cartSnapshotUpdates = PeriodicJob(jobInterval) {
        val _ = cartService.updateSnapshots()
    }

    val reservationExpiry = PeriodicJob(jobInterval) {
        val _ = checkoutService.expireReservations()
    }

    /** Every event and error in the application. Each collector gets the recent ones replayed. */
    val events: Flow<Any> = merge(
        cartRepository.events,
        inventoryRepository.events,
        checkoutRepository.events,
        productRepository.events,
        orderRepository.events,
        paymentProcessor.events,
        paymentProcessor.errors,
        salesOutbox.appended,
        inventoryOutbox.appended,
        paymentsOutbox.appended,
        subscriptions.problems,
        cartService.serviceEvents,
        checkoutService.serviceEvents,
        adminService.serviceEvents,
        cartService.errors,
        checkoutService.errors,
        adminService.errors,
        returnService.errors,
        inventoryService.errors,
        refundService.errors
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
