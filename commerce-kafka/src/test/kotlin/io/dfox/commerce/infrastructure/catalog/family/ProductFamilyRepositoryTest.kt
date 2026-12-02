package io.dfox.commerce.infrastructure.catalog.family

import com.github.michaelbull.result.getError
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.catalog.attribute.AttributeId
import io.dfox.commerce.domain.catalog.family.FamilyProduct
import io.dfox.commerce.domain.catalog.family.ProductFamily
import io.dfox.commerce.domain.catalog.family.ProductFamilyAlreadyExists
import io.dfox.commerce.domain.catalog.family.ProductFamilyCreated
import io.dfox.commerce.domain.catalog.family.ProductFamilyId
import io.dfox.commerce.domain.catalog.family.ProductFamilyNotFound
import io.dfox.commerce.domain.catalog.family.ProductFamilyProductAdded
import io.dfox.commerce.domain.catalog.family.ProductFamilyVersionConflict
import io.dfox.commerce.domain.catalog.family.VariantValues
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.catalog.published.ProductTextInput
import io.dfox.commerce.infrastructure.messaging.TopicSpecs
import io.dfox.commerce.infrastructure.messaging.events
import io.dfox.commerce.infrastructure.messaging.kafka.TestLogs
import io.dfox.commerce.infrastructure.messaging.kafka.catalog.family.StreamsProductFamilyRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Instant

class ProductFamilyRepositoryTest {

    private val logs = TestLogs()
    private val aggregates = logs.aggregates()

    @AfterTest
    fun closeLogs() = logs.close()

    private val at = Instant.parse("2026-01-01T12:00:00Z")
    private val color = AttributeId.random()
    private val black = VariantValues.parse(mapOf(color to "Black")).unwrap()
    private val families = logs.log(TopicSpecs.productFamilies)
    private val repository = StreamsProductFamilyRepository(aggregates)

    private fun created(): ProductFamilyCreated =
        ProductFamily.create(ProductFamilyId.random(), mapOf("en" to ProductTextInput("Dog Lead", "A lead")), listOf(color), at).unwrap()

    private fun added(id: ProductFamilyId, productId: ProductId = ProductId.random()) =
        ProductFamilyProductAdded(
            familyId = id,
            sequenceNumber = 1,
            createdAt = at,
            productId,
            values = black
        )

    @Test
    fun `find returns null for an unknown family`() = runBlocking {
        assertNull(repository.findById(ProductFamilyId.random()))
    }

    @Test
    fun `find reflects saved events which reach the topic`() = runBlocking {
        val productId = ProductId.random()
        val created = created()
        val added = added(created.familyId, productId)
        repository.save(created).unwrap()
        repository.save(added).unwrap()

        val family = assertNotNull(repository.findById(created.familyId))
        assertEquals(1, family.version)
        assertEquals(listOf(FamilyProduct(productId, black)), family.products)
        assertEquals(listOf(created, added), families.events())
    }

    @Test
    fun `find by IDs leaves out a family that does not exist`() = runBlocking {
        val created = created()
        repository.save(created).unwrap()

        assertEquals(setOf(created.familyId), repository.findByIds(setOf(created.familyId, ProductFamilyId.random())).keys)
    }

    @Test
    fun `only one of many concurrent products gets the same values`() = runBlocking {
        val created = created()
        repository.save(created).unwrap()

        val results = (1..20).map {
            async(Dispatchers.Default) { repository.save(added(created.familyId)) }
        }.awaitAll()

        assertEquals(1, results.count { it.isOk })
        assertEquals(
            setOf(ProductFamilyVersionConflict(created.familyId, currentVersion = 1, sequenceNumber = 1)),
            results.mapNotNull { it.getError() }.toSet<Any>()
        )
    }

    @Test
    fun `save refuses a change to a family that does not exist`() = runBlocking {
        val id = ProductFamilyId.random()

        assertEquals(ProductFamilyNotFound(id), repository.save(added(id)).getError())
    }

    @Test
    fun `save refuses creating a family twice`() = runBlocking {
        val created = created()
        repository.save(created).unwrap()

        assertEquals(ProductFamilyAlreadyExists(created.familyId), repository.save(created).getError())
    }
}
