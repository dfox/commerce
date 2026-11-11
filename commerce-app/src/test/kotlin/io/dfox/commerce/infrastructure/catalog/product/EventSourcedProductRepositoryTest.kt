package io.dfox.commerce.infrastructure.catalog.product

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
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Instant
import io.dfox.commerce.infrastructure.messaging.InMemoryEventLog
import io.dfox.commerce.infrastructure.messaging.TopicSpecs
import io.dfox.commerce.infrastructure.messaging.events
import io.dfox.commerce.infrastructure.messaging.FailingLog
import io.dfox.commerce.infrastructure.messaging.storeIn

class EventSourcedProductRepositoryTest {

    private val at = Instant.parse("2026-01-01T12:00:00Z")
    private val id = ProductId.random()
    private val products = InMemoryEventLog(TopicSpecs.products)
    private val repository = EventSourcedProductRepository(storeIn(products))

    private fun created(id: ProductId = this.id, sku: String = "SKU-1", name: String = "Lamp") =
        Product.create(
            id,
            sku,
            texts = ProductTranslations.default(name, "A lamp").unwrap().toInput(),
            price = cents(1000),
            createdAt = at
        ).unwrap()

    private fun updated(sequenceNumber: Int, name: String = "Lamp") =
        ProductUpdated(
            productId = id,
            sequenceNumber,
            createdAt = at,
            translations = ProductTranslations.default(name, "A lamp").unwrap(),
            price = Money.usd(2000).unwrap()
        )

    @Test
    fun testFindByIdReturnsNullForUnknownProduct() = runBlocking {
        assertNull(repository.findById(id))
    }

    @Test
    fun testFindReflectsSavedEvents() = runBlocking {
        repository.save(created()).unwrap()
        repository.save(updated(1, "Desk Lamp")).unwrap()

        val product = assertNotNull(repository.findById(id))
        assertEquals(1, product.version)
        assertEquals("Desk Lamp", product.name)
        assertEquals(Money.usd(2000).unwrap(), product.price)
        assertEquals(product, repository.findByIds(setOf(id, ProductId.random())).getValue(id))
    }

    @Test
    fun testAPageIsInSkuOrderWhateverTheNames() = runBlocking {
        repository.save(created(ProductId.random(), "B", "Anvil")).unwrap()
        repository.save(created(ProductId.random(), "A", "Bottle")).unwrap()

        val page = repository.findPage(after = null, size = 10)

        assertEquals(listOf("Bottle", "Anvil"), page.items.map { it.name })
        assertNull(page.next)
    }

    @Test
    fun testEachPageStartsAfterTheLastSkuOfTheOneBefore() = runBlocking {
        listOf("C", "A", "E", "B", "D").forEach { sku -> repository.save(created(ProductId.random(), sku)).unwrap() }

        val first = repository.findPage(after = null, size = 2)
        val second = repository.findPage(first.next, size = 2)
        val last = repository.findPage(second.next, size = 2)

        assertEquals(listOf("A", "B"), first.items.map { it.sku.value })
        assertEquals(sku("B"), first.next)
        assertEquals(listOf("C", "D"), second.items.map { it.sku.value })
        assertEquals(listOf("E"), last.items.map { it.sku.value })
        assertNull(last.next)
    }

    @Test
    fun testAProductCreatedBeforeAPageStartsIsntOnIt() = runBlocking {
        listOf("B", "D").forEach { sku -> repository.save(created(ProductId.random(), sku)).unwrap() }
        val first = repository.findPage(after = null, size = 1)

        repository.save(created(ProductId.random(), "A")).unwrap()
        repository.save(created(ProductId.random(), "C")).unwrap()

        assertEquals(listOf("C", "D"), repository.findPage(first.next, size = 10).items.map { it.sku.value })
    }

    @Test
    fun testFindEventsReturnsHistoryFromTheSequenceNumber() = runBlocking {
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
    fun testSavingAProductTwiceFails() = runBlocking {
        repository.save(created()).unwrap()

        assertEquals(ProductAlreadyExists(id), repository.save(created(sku = "OTHER")).getError())
    }

    @Test
    fun testUpdatingAnUnknownProductFails() = runBlocking {
        assertEquals(ProductNotFound(id), repository.save(updated(1)).getError())
        assertEquals(emptyList(), repository.findPage(after = null, size = 10).items)
    }

    @Test
    fun testStaleUpdateFailsAndChangesNothing() = runBlocking {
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
    fun testDuplicateSkuFailsAndSavesNothing() = runBlocking {
        repository.save(created()).unwrap()
        val other = ProductId.random()

        assertEquals(DuplicateSku(sku("SKU-1")), repository.save(created(other)).getError())
        assertNull(repository.findById(other))
        assertEquals(emptyList(), repository.findEvents(other, 0))
    }

    @Test
    fun testOnlyOneOfManyConcurrentCreatesGetsTheSku() = runBlocking {
        val results = (1..50).map {
            async(Dispatchers.Default) { repository.save(created(ProductId.random())) }
        }.awaitAll()

        assertEquals(1, results.count { it.isOk })
        assertEquals(1, repository.findPage(after = null, size = 10).items.size)
    }

    @Test
    fun testOnlyOneOfManyConcurrentUpdatesWins() = runBlocking {
        repository.save(created()).unwrap()

        val results = (1..50).map {
            async(Dispatchers.Default) { repository.save(updated(1)) }
        }.awaitAll()

        assertEquals(1, results.count { it.isOk })
        assertEquals(1, repository.findById(id)?.version)
    }

    @Test
    fun testPutsOnlySavedEventsInItsOutbox() = runBlocking {
        val created = created()
        repository.save(created).unwrap()
        val _ = repository.save(created(ProductId.random())).getError()
        val _ = repository.save(updated(5)).getError()
        val first = updated(1)
        repository.save(first).unwrap()

        assertEquals(listOf<ProductEvent>(created, first), products.events())
    }

    @Test
    fun testFindVersionRebuildsEachPastVersion() = runBlocking {
        repository.save(created()).unwrap()
        repository.save(updated(1, "Desk Lamp")).unwrap()

        val first = assertNotNull(repository.findVersion(id, 0))
        assertEquals("Lamp", first.name)
        assertEquals(Money.usd(1000).unwrap(), first.price)
        assertEquals(repository.findById(id), repository.findVersion(id, 1))
    }

    @Test
    fun testFindVersionReturnsNullForAVersionOrProductThatNeverExisted() = runBlocking {
        repository.save(created()).unwrap()

        assertNull(repository.findVersion(id, 1))
        assertNull(repository.findVersion(id, -1))
        assertNull(repository.findVersion(ProductId.random(), 0))
    }

    @Test
    fun testAnotherCopyOfTheRepositoryRebuildsEveryProductFromTheTopic() = runBlocking {
        repository.save(created()).unwrap()
        repository.save(updated(1, "Desk Lamp")).unwrap()

        val rebuilt = EventSourcedProductRepository(storeIn(products))

        assertEquals(repository.findById(id), rebuilt.findById(id))
        assertEquals("Lamp", rebuilt.findVersion(id, 0)?.name)
        assertEquals(listOf(id), rebuilt.findPage(after = null, size = 10).items.map { it.id })
        assertEquals(DuplicateSku(sku("SKU-1")), rebuilt.save(created(ProductId.random())).getError())
    }

    @Test
    fun testAProductThatWasntRecordedGivesItsSkuBack() = runBlocking {
        val refusing = EventSourcedProductRepository(storeIn(FailingLog(products, lands = false)))

        val _ = assertFailsWith<IllegalStateException> { refusing.save(created()) }

        assertNull(refusing.findById(id))
        refusing.save(created(ProductId.random())).unwrap()
    }
}
