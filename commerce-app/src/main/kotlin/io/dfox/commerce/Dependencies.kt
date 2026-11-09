package io.dfox.commerce

import io.dfox.commerce.domain.cart.CartId
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.cart.Cart
import io.dfox.commerce.domain.cart.CartRepository
import io.dfox.commerce.infrastructure.cart.InMemoryCartRepository
import io.dfox.commerce.infrastructure.inventory.InMemoryInventoryRepository
import io.dfox.commerce.infrastructure.product.InMemoryProductRepository
import io.dfox.commerce.domain.inventory.InventoryRepository
import io.dfox.commerce.domain.product.Product
import io.dfox.commerce.domain.checkout.CheckoutRepository
import io.dfox.commerce.domain.order.OrderRepository
import io.dfox.commerce.domain.payment.PaymentProcessor
import io.dfox.commerce.domain.product.ProductRepository
import io.dfox.commerce.service.now
import io.dfox.commerce.infrastructure.payment.FakePaymentProcessor
import io.dfox.commerce.infrastructure.checkout.InMemoryCheckoutRepository
import io.dfox.commerce.infrastructure.order.InMemoryOrderRepository
import io.dfox.commerce.infrastructure.PeriodicJob
import io.dfox.commerce.infrastructure.revenue.RevenueService
import io.dfox.commerce.infrastructure.sales.InMemoryProductSalesReadModel
import io.dfox.commerce.service.admin.AdminService
import io.dfox.commerce.service.cart.CartService
import io.dfox.commerce.service.checkout.CheckoutService
import io.dfox.commerce.service.order.ReturnService
import java.math.BigDecimal
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.runBlocking
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

open class Dependencies(
    val cartRepository: CartRepository = InMemoryCartRepository(),
    val productRepository: ProductRepository = InMemoryProductRepository(),
    val inventoryRepository: InventoryRepository = InMemoryInventoryRepository(),
    val checkoutRepository: CheckoutRepository = InMemoryCheckoutRepository(),
    val orderRepository: OrderRepository = InMemoryOrderRepository(),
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

    val productSales = InMemoryProductSalesReadModel(orderRepository)

    val adminService = AdminService(
        productRepository,
        inventoryRepository,
        orderRepository,
        productSales
    )

    val returnService = ReturnService(
        orderRepository,
        inventoryRepository,
        paymentProcessor
    )

    val cartSnapshotUpdates = PeriodicJob(jobInterval) {
        val _ = cartService.updateSnapshots()
    }

    val reservationExpiry = PeriodicJob(jobInterval) {
        val _ = checkoutService.expireReservations()
    }

    /** Finishes returns that stopped part way, such as when the processor was unavailable */
    val returnResumption = PeriodicJob(jobInterval) {
        val _ = returnService.resumeReturns()
    }

    val revenueService = RevenueService(orderRepository)

    /** Every event and error in the application. Each collector gets the recent ones replayed. */
    val events: Flow<Any> = merge(
        cartRepository.events,
        inventoryRepository.events,
        checkoutRepository.events,
        productRepository.events,
        orderRepository.events,
        paymentProcessor.events,
        paymentProcessor.errors,
        cartService.serviceEvents,
        checkoutService.serviceEvents,
        adminService.serviceEvents,
        returnService.serviceEvents,
        cartService.errors,
        checkoutService.errors,
        adminService.errors,
        returnService.errors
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
