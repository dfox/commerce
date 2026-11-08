package io.dfox.commerce

import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.Cart
import io.dfox.commerce.domain.CartRepository
import io.dfox.commerce.infrastructure.InMemoryCartRepository
import io.dfox.commerce.infrastructure.InMemoryInventoryRepository
import io.dfox.commerce.infrastructure.InMemoryProductRepository
import io.dfox.commerce.domain.InventoryRepository
import io.dfox.commerce.domain.Product
import io.dfox.commerce.domain.OrderRepository
import io.dfox.commerce.domain.PaymentProcessor
import io.dfox.commerce.domain.ProductRepository
import io.dfox.commerce.service.now
import io.dfox.commerce.infrastructure.FakePaymentProcessor
import io.dfox.commerce.infrastructure.InMemoryOrderRepository
import io.dfox.commerce.infrastructure.PeriodicJob
import io.dfox.commerce.infrastructure.RevenueService
import io.dfox.commerce.service.AdminService
import io.dfox.commerce.service.CartService
import io.dfox.commerce.service.CheckoutService
import java.math.BigDecimal
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.runBlocking
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.uuid.Uuid

open class Dependencies(
    val cartRepository: CartRepository = InMemoryCartRepository(),
    val productRepository: ProductRepository = InMemoryProductRepository(),
    val inventoryRepository: InventoryRepository = InMemoryInventoryRepository(),
    val orderRepository: OrderRepository = InMemoryOrderRepository(),
    val paymentProcessor: PaymentProcessor = FakePaymentProcessor(),
    jobInterval: Duration = 5.seconds
) {
    val cartService = CartService(
        cartRepository,
        productRepository,
        inventoryRepository
    )

    val checkoutService = CheckoutService(
        cartRepository,
        productRepository,
        inventoryRepository,
        orderRepository,
        paymentProcessor
    )

    val adminService = AdminService(
        productRepository,
        inventoryRepository,
        orderRepository
    )

    val cartSnapshotUpdates = PeriodicJob(jobInterval) {
        val _ = cartService.updateSnapshots()
    }

    val reservationExpiry = PeriodicJob(jobInterval) {
        val _ = checkoutService.expireReservations()
    }

    val revenueService = RevenueService(orderRepository)

    /** Every event and error in the application. Each collector gets the recent ones replayed. */
    val events: Flow<Any> = merge(
        cartRepository.events,
        inventoryRepository.events,
        productRepository.events,
        orderRepository.events,
        paymentProcessor.events,
        paymentProcessor.errors,
        cartService.serviceEvents,
        checkoutService.serviceEvents,
        cartService.errors,
        checkoutService.errors,
        adminService.errors
    )

    init {
        val cartId = Uuid.parse("9044d7c4-7bea-4370-b9a5-cb6461b67ca2")

        runBlocking {
            Fixtures.products.forEach { product ->
                val created = Product.create(
                    product.id,
                    product.sku,
                    product.texts,
                    BigDecimal.valueOf(product.priceMinorUnits, 2),
                    now()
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
