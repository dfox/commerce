package io.dfox.commerce

import io.dfox.commerce.infrastructure.messaging.topics
import io.dfox.commerce.infrastructure.TestServers
import io.dfox.commerce.infrastructure.catalog.search.IndexedProductSearch
import io.dfox.commerce.service.catalog.search.SortLanguage
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.Page
import io.dfox.commerce.domain.payments.PaymentMethod
import io.dfox.commerce.infrastructure.messaging.EventLog
import io.dfox.commerce.infrastructure.messaging.LogPosition
import io.dfox.commerce.infrastructure.messaging.LogRecord
import io.dfox.commerce.infrastructure.messaging.Topics
import io.dfox.commerce.infrastructure.payments.FakePaymentProcessor
import io.dfox.commerce.infrastructure.store.redis.RedisConfig
import io.dfox.commerce.infrastructure.store.redis.RedisStore
import io.dfox.commerce.infrastructure.store.redis.RedisTestServer
import io.dfox.commerce.infrastructure.StoreCodecs
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.runBlocking
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.uuid.Uuid

/**
 * The repositories' store on a real Redis, which outlives the application, as it does in the
 * container, so a second set of components over the same topics and Redis stands in for the
 * application starting again
 */
class RedisRestartTest {

    private val servers = TestServers()

    private val topics = servers.topics()
    private val config = RedisConfig(RedisTestServer.url, prefix = "test-${Uuid.random()}:")
    private val stores = mutableListOf<RedisStore>()

    /** Counts the records read from [delegate] to build a copy of it */
    private class CountingLog<E : Any>(private val delegate: EventLog<E>) : EventLog<E> by delegate {
        val read = AtomicInteger()

        override fun readAll(after: Collection<LogPosition>, streams: (String) -> Boolean): Flow<LogRecord<E>> =
            delegate.readAll(after, streams).onEach { val _ = read.incrementAndGet() }
    }

    private fun store() = RedisStore(config, StoreCodecs.all).also { stores.add(it) }

    @AfterTest
    fun close() {
        stores.forEach { it.close() }
        servers.close()
    }

    @Test
    fun testStartingAgainFindsWhatWasSavedWithoutReadingItFromTheTopics() = runBlocking {
        // Kept across the restart, as OpenSearch would be
        val searchIndex = servers.searchIndex(IndexedProductSearch.SORTS)
        val first = Dependencies(topics, store(), searchIndex = searchIndex).seeded()
        val lamp = first.seededProductId("KIT-1001")
        val cartId = first.cartService.createCart().unwrap().cart.id
        val _ = first.cartService.addItem(cartId, lamp, 2).unwrap()
        val checkout = first.checkoutService.start(cartId).unwrap().checkout
        val _ = first.checkoutService.complete(checkout.id, PaymentMethod(FakePaymentProcessor.SUCCEEDS)).unwrap()
        first.messaging.runUntilSettled()

        val products = CountingLog(topics.products)
        val sales = CountingLog(topics.sales)
        val again = Dependencies(
            Topics(
                sales = sales,
                inventory = topics.inventory,
                payments = topics.payments,
                carts = topics.carts,
                checkouts = topics.checkouts,
                orders = topics.orders,
                products = products,
                attributes = topics.attributes,
                stock = topics.stock,
                reservations = topics.reservations,
                paymentWebhooks = topics.paymentWebhooks,
                deadLetters = topics.deadLetters,
                operations = topics.operations
            ),
            store(),
            searchIndex = searchIndex
        ).seeded()

        assertEquals(Fixtures.products.size, again.adminService.findProducts(SortLanguage.ENGLISH).items.size)
        assertEquals(checkout.id.value, again.orderRepository.findPage(after = null, Page.SIZE).items.single().id.value)
        assertEquals(null, assertNotNull(again.cartRepository.findCart(cartId)).checkoutId)
        assertEquals(1, again.adminService.findSalesSummary().orders)
        // Redis had them all, so nothing was read again to build them
        assertEquals(0, products.read.get())
        assertEquals(0, sales.read.get())
        // And it carries on where the first left off
        val _ = again.cartService.addItem(cartId, lamp, 1).unwrap()
        assertEquals(1, again.cartRepository.findCart(cartId)?.findItemByProductId(lamp)?.quantity)
    }
}
