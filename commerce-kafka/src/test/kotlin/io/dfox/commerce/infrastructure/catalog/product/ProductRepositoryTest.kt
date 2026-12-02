package io.dfox.commerce.infrastructure.catalog.product

import io.dfox.commerce.infrastructure.messaging.kafka.catalog.product.StreamsProductRepository
import io.dfox.commerce.infrastructure.messaging.kafka.TestLogs
import kotlin.test.AfterTest
import io.dfox.commerce.domain.catalog.product.sku
import io.dfox.commerce.domain.*
import io.dfox.commerce.domain.catalog.product.*
import io.dfox.commerce.domain.catalog.published.*
import com.github.michaelbull.result.getError
import com.github.michaelbull.result.unwrap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Instant
import io.dfox.commerce.infrastructure.messaging.TopicSpecs
import io.dfox.commerce.infrastructure.messaging.events

class ProductRepositoryTest {

    private val logs = TestLogs()
    private val aggregates = logs.aggregates()

    @AfterTest
    fun closeLogs() = logs.close()

    private val at = Instant.parse("2026-01-01T12:00:00Z")
    private val id = ProductId.random()
    private val products = logs.log(TopicSpecs.products)
    private val repository = StreamsProductRepository(aggregates)

    private fun created(id: ProductId = this.id, sku: String = "SKU-1", name: String = "Lamp") =
        Product.create(
            id,
            sku,
            texts = ProductTranslations.default(name, "A lamp").unwrap().toInput(),
            attributes = emptyMap(),
            price = cents(1000),
            createdAt = at
        ).unwrap()

    private fun updated(sequenceNumber: Int, name: String = "Lamp") =
        ProductUpdated(
            productId = id,
            sequenceNumber,
            createdAt = at,
            translations = ProductTranslations.default(name, "A lamp").unwrap(),
            attributes = ProductAttributes.NONE,
            price = Money.usd(2000).unwrap()
        )

    @Test
    fun `find by ID returns null for unknown product`() = runBlocking {
        assertNull(repository.findById(id))
    }

    @Test
    fun `find reflects saved events`() = runBlocking {
        repository.save(created()).unwrap()
        repository.save(updated(1, "Desk Lamp")).unwrap()

        val product = assertNotNull(repository.findById(id))
        assertEquals(1, product.version)
        assertEquals("Desk Lamp", product.name)
        assertEquals(Money.usd(2000).unwrap(), product.price)
        assertEquals(product, repository.findByIds(setOf(id, ProductId.random())).getValue(id))
    }

    @Test
    fun `find events returns history from the sequence number`() = runBlocking {
        val created = created()
        val first = updated(1)
        val second = updated(2, "Desk Lamp")
        repository.save(created).unwrap()
        repository.save(first).unwrap()
        repository.save(second).unwrap()

        assertEquals(listOf(created, first, second), repository.findEvents(id, 0))
        assertEquals(listOf(second), repository.findEvents(id, 2))
        assertEquals(emptyList(), repository.findEvents(ProductId.random(), 0))
    }

    @Test
    fun `saving a product twice fails`() = runBlocking {
        repository.save(created()).unwrap()

        assertEquals(ProductAlreadyExists(id), repository.save(created(sku = "OTHER")).getError())
    }

    @Test
    fun `updating an unknown product fails`() = runBlocking {
        assertEquals(ProductNotFound(id), repository.save(updated(1)).getError())
        assertNull(repository.findById(id))
    }

    @Test
    fun `stale update fails and changes nothing`() = runBlocking {
        repository.save(created()).unwrap()
        repository.save(updated(1, "Newer")).unwrap()

        assertEquals(
            ProductVersionConflict(id, 1, 1),
            repository.save(updated(1, "Stale")).getError()
        )
        assertEquals("Newer", repository.findById(id)?.name)
        assertEquals(2, repository.findEvents(id, 0).size)
    }

    @Test
    fun `duplicate SKU fails and saves nothing`() = runBlocking {
        repository.save(created()).unwrap()
        val other = ProductId.random()

        assertEquals(DuplicateSku(sku("SKU-1")), repository.save(created(other)).getError())
        assertNull(repository.findById(other))
        assertEquals(emptyList(), repository.findEvents(other, 0))
    }

    @Test
    fun `only one of many concurrent creates gets the SKU`() = runBlocking {
        val results = (1..50).map {
            async(Dispatchers.Default) { repository.save(created(ProductId.random())) }
        }.awaitAll()

        assertEquals(1, results.count { it.isOk })
        val _ = assertNotNull(repository.findBySku(sku("SKU-1")))
    }

    @Test
    fun `only one of many concurrent updates wins`() = runBlocking {
        repository.save(created()).unwrap()

        val results = (1..50).map {
            async(Dispatchers.Default) { repository.save(updated(1)) }
        }.awaitAll()

        assertEquals(1, results.count { it.isOk })
        assertEquals(1, repository.findById(id)?.version)
    }

    @Test
    fun `puts only saved events in its outbox`() = runBlocking {
        val created = created()
        repository.save(created).unwrap()
        val _ = repository.save(created(ProductId.random())).getError()
        val _ = repository.save(updated(5)).getError()
        val first = updated(1)
        repository.save(first).unwrap()

        assertEquals(listOf<ProductEvent>(created, first), products.events())
    }

    @Test
    fun `find version rebuilds each past version`() = runBlocking {
        repository.save(created()).unwrap()
        repository.save(updated(1, "Desk Lamp")).unwrap()

        val first = assertNotNull(repository.findVersion(id, 0))
        assertEquals("Lamp", first.name)
        assertEquals(Money.usd(1000).unwrap(), first.price)
        assertEquals(repository.findById(id), repository.findVersion(id, 1))
    }

    @Test
    fun `find version returns null for a version or product that never existed`() = runBlocking {
        repository.save(created()).unwrap()

        assertNull(repository.findVersion(id, 1))
        assertNull(repository.findVersion(id, -1))
        assertNull(repository.findVersion(ProductId.random(), 0))
    }
}
