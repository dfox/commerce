package io.dfox.commerce.service

import io.dfox.commerce.infrastructure.catalog.search.IndexedProductSearch
import io.dfox.commerce.infrastructure.deadLetterRepository
import io.dfox.commerce.infrastructure.paymentProcessor
import io.dfox.commerce.infrastructure.orderRepository
import io.dfox.commerce.infrastructure.checkoutRepository
import io.dfox.commerce.infrastructure.cartRepository
import io.dfox.commerce.infrastructure.attributeRepository
import kotlin.test.AfterTest
import io.dfox.commerce.infrastructure.TestServers
import io.dfox.commerce.infrastructure.catalog.attribute.EventSourcedAttributeRepository
import io.dfox.commerce.infrastructure.messaging.storeIn
import io.dfox.commerce.infrastructure.catalog.search.CaughtUpProductSearch
import io.dfox.commerce.infrastructure.messaging.TopicSpecs
import io.dfox.commerce.infrastructure.messaging.Messaging
import io.dfox.commerce.domain.sales.published.CheckoutId
import io.dfox.commerce.domain.sales.checkout.CheckoutNotFound
import io.dfox.commerce.infrastructure.sales.checkout.EventSourcedCheckoutRepository
import io.dfox.commerce.domain.sales.cart.InvalidQuantity
import io.dfox.commerce.domain.sales.cart.CartNotFound
import io.dfox.commerce.domain.sales.cart.CartId
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.infrastructure.payments.succeedingCard
import io.dfox.commerce.infrastructure.payments.FakePaymentProcessor
import io.dfox.commerce.domain.catalog.product.toInput
import io.dfox.commerce.validation.PatternMismatch
import io.dfox.commerce.validation.FieldInvalid
import com.github.michaelbull.result.getError
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.catalog.product.cents
import io.dfox.commerce.domain.catalog.published.ProductTranslations
import io.dfox.commerce.domain.sales.cart.Cart
import io.dfox.commerce.domain.catalog.product.saveNew
import io.dfox.commerce.infrastructure.sales.cart.EventSourcedCartRepository
import io.dfox.commerce.infrastructure.inventory.testInventory
import io.dfox.commerce.infrastructure.sales.order.EventSourcedOrderRepository
import io.dfox.commerce.infrastructure.reporting.StoredProductSalesReport
import io.dfox.commerce.infrastructure.catalog.product.EventSourcedProductRepository
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant
import io.dfox.commerce.service.backoffice.AdminService
import io.dfox.commerce.service.backoffice.AdminServiceError
import io.dfox.commerce.service.sales.cart.CartService
import io.dfox.commerce.service.sales.cart.CartServiceError
import io.dfox.commerce.service.sales.checkout.CheckoutService
import io.dfox.commerce.service.sales.checkout.CheckoutServiceError

class ServiceErrorsTest {

    private val servers = TestServers()

    @AfterTest
    fun closeServers() = servers.close()

    private val at = Instant.parse("2026-01-01T12:00:00Z")
    private val cartId = CartId.random()
    private val productId = ProductId.random()

    private val cartRepository = servers.cartRepository()
    private val productsLog = servers.log(TopicSpecs.products)
    private val productRepository = EventSourcedProductRepository(storeIn(productsLog), servers.store)
    private val productSearch = CaughtUpProductSearch(productsLog, productRepository, servers.searchIndex(IndexedProductSearch.SORTS))
    private val inventory = servers.testInventory()
    private val checkoutRepository = servers.checkoutRepository()
    private val orderRepository = servers.orderRepository()
    private val cartLog = RecordingServiceLog()
    private val checkoutLog = RecordingServiceLog()
    private val adminLog = RecordingServiceLog()
    private val cartService = CartService(cartRepository, productRepository, servers.attributeRepository(), productSearch, inventory, checkoutRepository, cartLog)
    private val checkoutService = CheckoutService(
        cartRepository,
        productRepository,
        inventory,
        checkoutRepository,
        orderRepository,
        paymentProcessor = servers.paymentProcessor(),
        serviceLog = checkoutLog
    )
    private val adminService = AdminService(
        productRepository,
        servers.attributeRepository(),
        productSearch,
        inventory,
        orderRepository,
        productSales = StoredProductSalesReport(servers.log(TopicSpecs.sales), RecordingServiceLog(), servers.store),
        subscriptions = Messaging(subscriptions = emptyList(), deadLetters = servers.deadLetterRepository()),
        serviceLog = adminLog
    )

    private suspend fun saveCartWithItem() {
        cartRepository.save(Cart.create(cartId, at)).unwrap()
        productRepository.saveNew(productId)
        inventory.receive(productId, 5, at).unwrap()
        val _ = cartService.addItem(cartId, productId, 1).unwrap().cart
    }

    @Test
    fun testCartServiceReportsWhatItReturns() = runBlocking {
        val notFound = cartService.findCart(cartId).getError()
        val notFoundToChange = cartService.addItem(cartId, productId, 1).getError()
        cartRepository.save(Cart.create(cartId, at)).unwrap()
        productRepository.saveNew(productId)
        val invalid = cartService.addItem(cartId, productId, 0).getError()
        val notInCart = cartService.removeItem(cartId, productId).getError()
        val notInCartToChange = cartService.changeItemQuantity(cartId, productId, 1).getError()

        assertEquals(
            listOf<ServiceError?>(notFound, notFoundToChange, invalid, notInCart, notInCartToChange),
            cartLog.errors
        )
        assertEquals(CartServiceError.CartRefused(CartNotFound(cartId)), notFound)
        assertEquals(CartServiceError.CartRefused(InvalidQuantity(0)), invalid)
    }

    @Test
    fun testCheckoutServiceReportsWhatItReturns() = runBlocking {
        val unknown = CheckoutId.random()

        val cartNotFound = checkoutService.start(cartId).getError()
        val notFoundToComplete = checkoutService.complete(unknown, succeedingCard).getError()
        val notFoundToCancel = checkoutService.cancel(unknown).getError()

        assertEquals(
            listOf<ServiceError?>(cartNotFound, notFoundToComplete, notFoundToCancel),
            checkoutLog.errors
        )
        assertEquals(CheckoutServiceError.CheckoutRefused(CheckoutNotFound(unknown)), notFoundToCancel)
    }

    @Test
    fun testAdminServiceReportsWhatItReturns() = runBlocking {
        val invalid = adminService.createProduct(sku = "", texts = ProductTranslations.default("Lamp", "A description").unwrap().toInput(), attributes = emptyMap(), price = cents(1)).getError()
        val notFoundToUpdate = adminService.updateProduct(
            id = productId,
            version = 0,
            texts = ProductTranslations.default("Lamp", "A description").unwrap().toInput(),
            attributes = emptyMap(),
            price = cents(1)
        ).getError()
        val notFoundToReceive = adminService.receiveStock(productId, 1).getError()
        val notFoundToRemove = adminService.removeStock(productId, 1).getError()

        assertEquals(
            listOf<ServiceError?>(invalid, notFoundToUpdate, notFoundToReceive, notFoundToRemove),
            adminLog.errors
        )
        assertEquals(AdminServiceError.InvalidProduct(listOf(FieldInvalid("sku", PatternMismatch("\\S+", "")))), invalid)
    }

    @Test
    fun testSuccessReportsNoError() = runBlocking {
        saveCartWithItem()
        val checkout = checkoutService.start(cartId).unwrap().checkout
        val _ = checkoutService.complete(checkout.id, succeedingCard).unwrap().checkout
        val _ = checkoutService.complete(checkout.id, succeedingCard).unwrap().checkout
        val _ = adminService.createProduct(sku = "NEW", texts = ProductTranslations.default("Lamp", "A description").unwrap().toInput(), attributes = emptyMap(), price = cents(1)).unwrap()
        val _ = adminService.receiveStock(productId, 1).unwrap()

        assertEquals(emptyList(), cartLog.errors)
        assertEquals(emptyList(), checkoutLog.errors)
        assertEquals(emptyList(), adminLog.errors)
    }

    @Test
    fun testReturningTheActiveCheckoutIsNotAnError() = runBlocking {
        saveCartWithItem()
        val first = checkoutService.start(cartId).unwrap().checkout

        assertEquals(first, checkoutService.start(cartId).unwrap().checkout)
        assertEquals(emptyList(), checkoutLog.errors)
    }
}
