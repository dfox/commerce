package io.dfox.commerce.infrastructure.messaging.kafka

import com.github.michaelbull.result.Result
import com.github.michaelbull.result.getError
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.catalog.product.DuplicateSku
import io.dfox.commerce.domain.catalog.product.Product
import io.dfox.commerce.domain.catalog.product.ProductCreated
import io.dfox.commerce.domain.catalog.product.ProductRepository
import io.dfox.commerce.domain.catalog.product.ProductRepositoryError
import io.dfox.commerce.domain.catalog.product.ProductVersionConflict
import io.dfox.commerce.domain.catalog.product.changePrice
import io.dfox.commerce.domain.catalog.product.saveNew
import io.dfox.commerce.domain.catalog.product.sku
import io.dfox.commerce.domain.catalog.published.ProductTranslations
import io.dfox.commerce.domain.catalog.product.toInput
import io.dfox.commerce.infrastructure.messaging.TopicSpecs
import io.dfox.commerce.infrastructure.messaging.kafka.catalog.product.StreamsProductRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import java.math.BigDecimal
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

/** Products saved as commands through Kafka Streams, on a real broker, as each node runs them */
class StreamsProductRepositoryTest {

    private val logs = TestLogs()
    // The products' topic is still where they're saved, so it's made first, as KafkaTopics makes it
    private val productsLog = logs.log(TopicSpecs.products)
    private val nodes = mutableListOf<StreamsAggregates>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @AfterTest
    fun close() {
        scope.cancel()
        nodes.forEach { it.close() }
        logs.close()
    }

    /** A node's products, started, with stores of its own */
    private suspend fun node(): ProductRepository =
        StreamsAggregates(logs.config, createTempDirectory("aggregates-test"), waitLimit = 1.minutes)
            .also { aggregates ->
                nodes.add(aggregates)
                aggregates.start(scope)
            }
            .let(::StreamsProductRepository)

    /** A new product with [skuValue], with an ID in its SKU's partition, as the catalog makes one */
    private fun created(products: ProductRepository, skuValue: String): ProductCreated =
        Product.create(
            products.newId(sku(skuValue)),
            skuValue,
            texts = ProductTranslations.default("Lamp", "A lamp").unwrap().toInput(),
            attributes = emptyMap(),
            price = BigDecimal("10.00"),
            createdAt = Instant.parse("2026-01-01T12:00:00Z")
        ).unwrap()

    @Test
    fun testKeepsEveryVersionAndEventAndFindsAProductByItsSku() = runBlocking {
        val products = node()
        val created = created(products, "KIT-1")
        products.save(created).unwrap()
        products.changePrice(created.productId, 1200)
        products.changePrice(created.productId, 1500)

        assertEquals(created.productId, products.findBySku(sku("KIT-1"))?.id)
        assertEquals(Money.usd(1200).unwrap(), products.findVersion(created.productId, 1)?.price)
        assertEquals(listOf(1, 2), products.findEvents(created.productId, 1).map { it.sequenceNumber })
        assertEquals(listOf(0, 1), products.findEvents(created.productId, 0, 1).map { it.sequenceNumber })
        assertEquals(null, products.findVersion(created.productId, 3))
        // The test's topics are its own, so these are the only events in them
        assertEquals(products.findEvents(created.productId, 0), productsLog.readAll().toList().map { it.event.unwrap() })
    }

    @Test
    fun testASecondProductWithTheSameSkuIsRefused() = runBlocking {
        val products = node()
        products.save(created(products, "KIT-1")).unwrap()

        assertEquals(DuplicateSku(sku("KIT-1")), products.save(created(products, "KIT-1")).getError())
    }

    @Test
    fun testAChangeThatDoesntFollowOnIsAConflict() = runBlocking {
        val products = node()
        val created = created(products, "KIT-1")
        products.save(created).unwrap()
        products.changePrice(created.productId, 1200)

        val stale = Product.applyCreate(created).update(
            translations = created.translations.toInput(),
            attributes = emptyMap(),
            price = BigDecimal("13.00"),
            updatedAt = Instant.parse("2026-01-01T12:00:00Z")
        ).unwrap()

        assertEquals(ProductVersionConflict(created.productId, 1, 1), products.save(checkNotNull(stale)).getError())
    }

    @Test
    fun testTwoNodesCreatingTheSameSkuAtOnceCreateOne() = runBlocking {
        val first = node()
        val second = node()

        val saves: List<Result<Unit, ProductRepositoryError>> = listOf(first, second)
            .map { products -> async(Dispatchers.Default) { products.save(created(products, "KIT-1")) } }
            .map { it.await() }

        assertEquals(1, saves.count { it.isOk })
        assertEquals(listOf(DuplicateSku(sku("KIT-1"))), saves.mapNotNull { it.getError() })
        val _ = assertNotNull(first.findBySku(sku("KIT-1")) ?: second.findBySku(sku("KIT-1")))
    }

    @Test
    fun testSavesNewProductsWithTheTestHelperToo() = runBlocking {
        val products = node()
        val id = products.newId(sku("sku-helper"))

        products.saveNew(id, sku = "sku-helper")

        assertEquals(id, products.findById(id)?.id)
    }
}
