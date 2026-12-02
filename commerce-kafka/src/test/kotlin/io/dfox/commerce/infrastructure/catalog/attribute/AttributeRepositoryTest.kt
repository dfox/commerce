package io.dfox.commerce.infrastructure.catalog.attribute

import io.dfox.commerce.infrastructure.messaging.kafka.catalog.attribute.StreamsAttributeRepository
import io.dfox.commerce.infrastructure.messaging.kafka.TestLogs
import kotlin.test.AfterTest
import com.github.michaelbull.result.getError
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.catalog.attribute.*
import io.dfox.commerce.infrastructure.messaging.TopicSpecs
import io.dfox.commerce.infrastructure.messaging.events
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

class AttributeRepositoryTest {

    private val logs = TestLogs()
    private val aggregates = logs.aggregates()

    @AfterTest
    fun closeLogs() = logs.close()

    private val at = Instant.parse("2026-01-01T12:00:00Z")
    private val attributes = logs.log(TopicSpecs.attributes)
    private val repository = StreamsAttributeRepository(aggregates)

    private fun created(id: AttributeId = AttributeId.random(), name: String = "Color", createdAt: Instant = at) =
        Attribute.create(id, mapOf("en" to name), createdAt).unwrap()

    private fun renamed(id: AttributeId, sequenceNumber: Int, name: String) =
        AttributeRenamed(
            id,
            sequenceNumber,
            createdAt = at,
            names = AttributeNames.parse(mapOf("en" to name)).unwrap()
        )

    @Test
    fun `find by ID returns null for an unknown attribute`() = runBlocking {
        assertNull(repository.findById(AttributeId.random()))
    }

    @Test
    fun `find reflects saved events which reach the topic`() = runBlocking {
        val event = created()
        repository.save(event).unwrap()
        repository.save(renamed(event.attributeId, 1, "Color")).unwrap()

        assertEquals("Color", repository.findById(event.attributeId)?.names?.defaultName())
        assertEquals(1, repository.findById(event.attributeId)?.version)
        assertEquals(2, attributes.events().size)
    }

    @Test
    fun `find by IDs leaves out an attribute that does not exist`() = runBlocking {
        val event = created()
        repository.save(event).unwrap()

        assertEquals(setOf(event.attributeId), repository.findByIds(setOf(event.attributeId, AttributeId.random())).keys)
    }

    @Test
    fun `save refuses a stale change`() = runBlocking {
        val event = created()
        repository.save(event).unwrap()
        repository.save(renamed(event.attributeId, 1, "Color")).unwrap()

        assertEquals(
            AttributeVersionConflict(event.attributeId, currentVersion = 1, sequenceNumber = 1),
            repository.save(renamed(event.attributeId, 1, "Hue")).getError()
        )
    }

    @Test
    fun `save refuses a change to an attribute that does not exist`() = runBlocking {
        val id = AttributeId.random()

        assertEquals(AttributeNotFound(id), repository.save(renamed(id, 1, "Color")).getError())
    }

    @Test
    fun `save refuses creating an attribute twice`() = runBlocking {
        val event = created()
        repository.save(event).unwrap()

        assertEquals(AttributeAlreadyExists(event.attributeId), repository.save(event).getError())
    }

    @Test
    fun `find page lists attributes oldest first from after the cursor`() = runBlocking {
        // Created a minute apart, so Color is the oldest
        val names = listOf("Color", "Material", "Size")
        names.forEachIndexed { index, name -> repository.save(created(name = name, createdAt = at + index.minutes)).unwrap() }

        val first = repository.findPage(after = null, size = 2)
        val second = repository.findPage(after = first.next, size = 2)

        assertEquals(listOf("Color", "Material"), first.items.map { it.names.defaultName() })
        assertEquals(listOf("Size"), second.items.map { it.names.defaultName() })
        assertNull(second.next)
    }
}
